package ru.acamera.watch;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Hardware H.264/H.265 MediaCodec decoder backed by a persistent VideoPipeline.
 * - Never stops or waits for a new keyframe when switching between fullscreen, Workout, and mini-viewfinder.
 * - Caches SPS/PPS codec config so re-starting decoder on an IDR frame never stalls.
 * - Schedules a delayed output drain so even a single static frame (e.g. closing iPhone Control Center
 *   immediately onto a static Home Screen) is always rendered instead of staying black.
 */
public final class VideoDecoder {
    private static final String TAG = "ACam.Video";
    private static final String MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final String MIME_HEVC = MediaFormat.MIMETYPE_VIDEO_HEVC;
    private static final int MAX_VIDEO_DIM = 1920;
    private static final int MAX_FRAME_BYTES = 2 * 1024 * 1024;
    private static final int MAX_CODEC_INPUT_BYTES = 4 * 1024 * 1024;

    private final Object lock = new Object();
    private final Object surfaceLock = new Object();
    private final VideoPipeline pipeline = new VideoPipeline();
    private final ScheduledExecutorService drainExec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ACamDrain");
        t.setDaemon(true);
        return t;
    });

    private MediaCodec codec;
    private volatile Surface displaySurface;
    private int width = 0;
    private int height = 0;
    private boolean currentH265 = false;
    private byte[] cachedCsd = null;
    private boolean cachedCsdH265 = false;
    private boolean gotFirstFrame = false;
    private volatile boolean released = false;
    private ScheduledFuture<?> pendingDrain;
    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    private volatile int fps = 0;
    private volatile long lastFrameAtMs = 0L;
    private int framesInSec = 0;
    private long lastFpsTick = 0L;

    public int getFps() {
        if (SystemClock.elapsedRealtime() - lastFrameAtMs > 2000L) return 0;
        return fps;
    }
    public int getWidth() { return width; }
    public int getHeight() { return height; }

    public void setResolution(int w, int h) {
        synchronized (lock) {
            if (released || w <= 0 || h <= 0 || w > MAX_VIDEO_DIM || h > MAX_VIDEO_DIM) return;
            if (w == width && h == height) return;
            width = w;
            height = h;
            pipeline.setVideoSize(w, h);
            Log.i(TAG, "Video resolution: " + w + "x" + h);
            stopCodecLocked();
        }
    }

    /** Re-points display output without touching MediaCodec lock — zero UI stutter, zero keyframe wait! */
    public void setSurface(Surface s) {
        synchronized (surfaceLock) {
            displaySurface = s;
            pipeline.setDisplaySurface(s);
        }
    }

    public void clearSurface(Surface s) {
        synchronized (surfaceLock) {
            if (displaySurface != s) return;
            displaySurface = null;
            pipeline.setDisplaySurface(null);
        }
    }

    public void resetSession() {
        synchronized (lock) {
            cancelPendingDrainLocked();
            stopCodecLocked();
            cachedCsd = null;
            pipeline.resetFrameState();
            fps = 0;
            framesInSec = 0;
        }
    }

    public void feedFrame(byte[] data, long ntpTimeNs, boolean isH265) {
        if (released || data == null || data.length < 5 || data.length > MAX_FRAME_BYTES) return;
        synchronized (lock) {
            if (released || width <= 0 || height <= 0) return;

            boolean hasCsd = hasCodecConfig(data, isH265);
            boolean hasIdr = hasIdrSlice(data, isH265);

            // Cache standalone SPS/PPS config packets so a subsequent IDR can always boot the decoder cleanly
            if (hasCsd && !hasIdr) {
                cachedCsd = data.clone();
                cachedCsdH265 = isH265;
            }

            if (codec == null || currentH265 != isH265) {
                if (!hasCsd && !hasIdr) {
                    if (codec != null) stopCodecLocked();
                    return;
                }
                stopCodecLocked();
                if (!startCodecLocked(isH265)) return;
                // If we booted directly on an IDR packet without embedded SPS/PPS, feed cached SPS/PPS first
                if (hasIdr && !hasCsd && cachedCsd != null && cachedCsdH265 == isH265) {
                    try {
                        queuePacketLocked(cachedCsd, 0L, MediaCodec.BUFFER_FLAG_CODEC_CONFIG);
                    } catch (Throwable t) {
                        Log.w(TAG, "Failed feeding cached CSD: " + t.getMessage());
                    }
                }
            }

            try {
                int flags = (hasCsd && !hasIdr) ? MediaCodec.BUFFER_FLAG_CODEC_CONFIG : 0;
                queuePacketLocked(data, ntpTimeNs, flags);
                boolean rendered = drainOutputLocked(gotFirstFrame ? 0L : 25_000L);
                if (!rendered) {
                    scheduleDelayedDrainLocked(gotFirstFrame ? 50L : 80L);
                }
                if (flags == 0) updateFps();
            } catch (Throwable t) {
                Log.w(TAG, "Decoder error, resetting: " + t.getMessage());
                stopCodecLocked();
            }
        }
    }

    private void queuePacketLocked(byte[] data, long ntpTimeNs, int flags) {
        if (codec == null) return;
        for (int attempt = 0; attempt < 8; attempt++) {
            int inIdx = codec.dequeueInputBuffer(8000L);
            if (inIdx >= 0) {
                ByteBuffer buf = codec.getInputBuffer(inIdx);
                if (buf != null) {
                    buf.clear();
                    if (buf.capacity() < data.length) {
                        Log.w(TAG, "Frame larger than codec input buffer: " + data.length + " > " + buf.capacity());
                        return;
                    }
                    buf.put(data);
                    codec.queueInputBuffer(inIdx, 0, data.length, ntpTimeNs / 1000L, flags);
                }
                return;
            }
            drainOutputLocked(0L);
        }
    }

    private boolean drainOutputLocked(long firstTimeoutUs) {
        if (codec == null) return false;
        boolean renderedAny = false;
        long timeoutUs = firstTimeoutUs;
        while (true) {
            int outIdx = codec.dequeueOutputBuffer(bufferInfo, timeoutUs);
            timeoutUs = 0L;
            if (outIdx >= 0) {
                codec.releaseOutputBuffer(outIdx, true);
                gotFirstFrame = true;
                renderedAny = true;
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                Log.i(TAG, "Output format: " + codec.getOutputFormat());
                // After format change on Huawei OMX decoder, poll briefly for the first decoded frame
                timeoutUs = 25_000L;
            } else {
                break;
            }
        }
        return renderedAny;
    }

    private void scheduleDelayedDrainLocked(long delayMs) {
        if (released || drainExec.isShutdown()) return;
        cancelPendingDrainLocked();
        try {
            pendingDrain = drainExec.schedule(() -> {
                synchronized (lock) {
                    if (released || codec == null) return;
                    try {
                        boolean rendered = drainOutputLocked(40_000L);
                        if (!rendered && !gotFirstFrame && !released && !drainExec.isShutdown()) {
                            // One more delayed sweep for slow initial HW decoder warm-up on static screens
                            pendingDrain = drainExec.schedule(() -> {
                                synchronized (lock) {
                                    if (released || codec == null) return;
                                    try { drainOutputLocked(60_000L); } catch (Throwable ignored) {}
                                }
                            }, 180L, TimeUnit.MILLISECONDS);
                        }
                    } catch (Throwable ignored) {}
                }
            }, delayMs, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {}
    }

    private void cancelPendingDrainLocked() {
        if (pendingDrain != null) {
            pendingDrain.cancel(false);
            pendingDrain = null;
        }
    }

    private boolean startCodecLocked(boolean isH265) {
        pipeline.start();
        pipeline.setVideoSize(width, height);
        Surface input = pipeline.getInputSurface();
        if (input == null || !input.isValid()) return false;

        String mime = isH265 ? MIME_HEVC : MIME_AVC;
        String hwName = findDecoderName(mime, false);
        String swName = findDecoderName(mime, true);

        if (hwName != null && tryConfigureLocked(hwName, mime, input, isH265)) {
            Log.i(TAG, "Started HW decoder: " + hwName + " " + width + "x" + height);
            return true;
        }
        if (swName != null && tryConfigureLocked(swName, mime, input, isH265)) {
            Log.i(TAG, "Started SW decoder: " + swName + " " + width + "x" + height);
            return true;
        }
        try {
            MediaCodec c = MediaCodec.createDecoderByType(mime);
            if (configureInstanceLocked(c, mime, input, isH265)) {
                Log.i(TAG, "Started default decoder: " + c.getName());
                return true;
            }
        } catch (Throwable t) {
            Log.e(TAG, "Default decoder failed", t);
        }
        return false;
    }

    private boolean tryConfigureLocked(String name, String mime, Surface target, boolean isH265) {
        MediaCodec c = null;
        try {
            c = MediaCodec.createByCodecName(name);
            return configureInstanceLocked(c, mime, target, isH265);
        } catch (Throwable t) {
            Log.w(TAG, "Decoder " + name + " configure failed: " + t.getMessage());
            if (c != null) {
                try { c.release(); } catch (Throwable ignored) {}
            }
            return false;
        }
    }

    private boolean configureInstanceLocked(MediaCodec c, String mime, Surface target, boolean isH265) {
        try {
            MediaFormat fmt = MediaFormat.createVideoFormat(mime, width, height);
            fmt.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            int maxInput = (int) Math.min(MAX_CODEC_INPUT_BYTES, Math.max((long) width * (long) height, 1024L * 1024L));
            fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInput);
            if (Build.VERSION.SDK_INT >= 29) {
                fmt.setInteger("allow-frame-drop", 1);
            }
            c.configure(fmt, target, null, 0);
            c.start();
            codec = c;
            currentH265 = isH265;
            gotFirstFrame = false;
            return true;
        } catch (Throwable t) {
            try { c.release(); } catch (Throwable ignored) {}
            return false;
        }
    }

    private void stopCodecLocked() {
        cancelPendingDrainLocked();
        gotFirstFrame = false;
        if (codec != null) {
            try { codec.stop(); } catch (Throwable ignored) {}
            try { codec.release(); } catch (Throwable ignored) {}
            codec = null;
        }
    }

    private static String findDecoderName(String mime, boolean softwareOnly) {
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder()) continue;
                String name = info.getName();
                boolean isSw = name.startsWith("OMX.google.") || name.startsWith("c2.android.");
                if (softwareOnly != isSw) continue;
                for (String t : info.getSupportedTypes()) {
                    if (t.equalsIgnoreCase(mime)) return name;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean hasCodecConfig(byte[] data, boolean isH265) {
        for (int i = 0; i <= data.length - 4; i++) {
            int nalOff = nalOffsetAt(data, i);
            if (nalOff >= 0 && nalOff < data.length) {
                if (isH265) {
                    int type = (data[nalOff] >> 1) & 0x3F;
                    if (type == 32 || type == 33 || type == 34) return true;
                } else {
                    int type = data[nalOff] & 0x1F;
                    if (type == 7 || type == 8) return true;
                }
            }
        }
        return false;
    }

    private static boolean hasIdrSlice(byte[] data, boolean isH265) {
        for (int i = 0; i <= data.length - 4; i++) {
            int nalOff = nalOffsetAt(data, i);
            if (nalOff >= 0 && nalOff < data.length) {
                if (isH265) {
                    int type = (data[nalOff] >> 1) & 0x3F;
                    if (type == 19 || type == 20 || type == 21) return true;
                } else {
                    int type = data[nalOff] & 0x1F;
                    if (type == 5) return true;
                }
            }
        }
        return false;
    }

    private static int nalOffsetAt(byte[] data, int i) {
        if (data[i] != 0 || data[i + 1] != 0) return -1;
        if (i <= data.length - 5 && data[i + 2] == 0 && data[i + 3] == 1) return i + 4;
        if (data[i + 2] == 1) return i + 3;
        return -1;
    }

    private void updateFps() {
        long now = SystemClock.elapsedRealtime();
        lastFrameAtMs = now;
        if (lastFpsTick == 0L) lastFpsTick = now;
        framesInSec++;
        if (now - lastFpsTick >= 1000L) {
            fps = framesInSec;
            framesInSec = 0;
            lastFpsTick = now;
        }
    }

    public void release() {
        synchronized (lock) {
            released = true;
            cancelPendingDrainLocked();
            stopCodecLocked();
            drainExec.shutdownNow();
        }
        pipeline.release();
    }

    /** Non-blocking release safe to call from main thread during shutdown/onDestroy. */
    public void releaseAsync() {
        Thread t = new Thread(this::release, "ACamVideoRel");
        t.setDaemon(true);
        t.start();
    }
}
