package ru.acamera.watch;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;

/**
 * Hardware H.264/H.265 MediaCodec decoder backed by a persistent VideoPipeline.
 * Never stops or waits for a new keyframe when switching between fullscreen, Workout, and mini-viewfinder.
 */
public final class VideoDecoder {
    private static final String TAG = "ACam.Video";
    private static final String MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final String MIME_HEVC = MediaFormat.MIMETYPE_VIDEO_HEVC;

    private final Object lock = new Object();
    private final Object surfaceLock = new Object();
    private final VideoPipeline pipeline = new VideoPipeline();
    private MediaCodec codec;
    private volatile Surface displaySurface;
    private int width = 0;
    private int height = 0;
    private boolean currentH265 = false;
    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    private volatile int fps = 0;
    private volatile long lastFrameAtMs = 0L;
    private int framesInSec = 0;
    private long lastFpsTick = 0L;

    public int getFps() {
        if (System.currentTimeMillis() - lastFrameAtMs > 2000L) return 0;
        return fps;
    }
    public int getWidth() { return width; }
    public int getHeight() { return height; }

    public void setResolution(int w, int h) {
        synchronized (lock) {
            if (w <= 0 || h <= 0) return;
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
            stopCodecLocked();
            pipeline.resetFrameState();
            fps = 0;
            framesInSec = 0;
        }
    }

    public void feedFrame(byte[] data, long ntpTimeNs, boolean isH265) {
        if (data == null || data.length < 5) return;
        synchronized (lock) {
            if (width <= 0 || height <= 0) return;

            if (codec == null || currentH265 != isH265) {
                if (!isKeyframe(data, isH265)) {
                    if (codec != null) stopCodecLocked();
                    return;
                }
                stopCodecLocked();
                if (!startCodecLocked(isH265)) return;
            }

            try {
                queueAndDrainLocked(data, ntpTimeNs);
                updateFps();
            } catch (Throwable t) {
                Log.w(TAG, "Decoder error, resetting: " + t.getMessage());
                stopCodecLocked();
            }
        }
    }

    private void queueAndDrainLocked(byte[] data, long ntpTimeNs) {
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
                    codec.queueInputBuffer(inIdx, 0, data.length, ntpTimeNs / 1000L, 0);
                }
                drainOutputLocked();
                return;
            }
            drainOutputLocked();
        }
    }

    private void drainOutputLocked() {
        if (codec == null) return;
        while (true) {
            int outIdx = codec.dequeueOutputBuffer(bufferInfo, 0L);
            if (outIdx >= 0) {
                codec.releaseOutputBuffer(outIdx, true);
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                Log.i(TAG, "Output format: " + codec.getOutputFormat());
            } else {
                break;
            }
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
            fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(width * height, 1024 * 1024));
            if (Build.VERSION.SDK_INT >= 29) {
                fmt.setInteger("allow-frame-drop", 1);
            }
            c.configure(fmt, target, null, 0);
            c.start();
            codec = c;
            currentH265 = isH265;
            return true;
        } catch (Throwable t) {
            try { c.release(); } catch (Throwable ignored) {}
            return false;
        }
    }

    private void stopCodecLocked() {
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

    private static boolean isKeyframe(byte[] data, boolean isH265) {
        for (int i = 0; i <= data.length - 4; i++) {
            if (data[i] != 0 || data[i + 1] != 0) continue;
            int nalOff = -1;
            if (i <= data.length - 5 && data[i + 2] == 0 && data[i + 3] == 1) {
                nalOff = i + 4;
            } else if (data[i + 2] == 1) {
                nalOff = i + 3;
            }
            if (nalOff >= 0 && nalOff < data.length) {
                if (isH265) {
                    int type = (data[nalOff] >> 1) & 0x3F;
                    if (type == 19 || type == 20 || type == 21 || type == 32 || type == 33) return true;
                } else {
                    int type = data[nalOff] & 0x1F;
                    if (type == 5 || type == 7) return true;
                }
            }
        }
        return false;
    }

    private void updateFps() {
        long now = System.currentTimeMillis();
        lastFrameAtMs = now;
        if (lastFpsTick == 0L) lastFpsTick = now;
        framesInSec++;
        if (now - lastFpsTick >= 1000L) {
            fps = framesInSec;
            framesInSec = 0;
            lastFpsTick = now;
        }
    }

    public void releaseAsync() {
        synchronized (surfaceLock) {
            displaySurface = null;
        }
        pipeline.setDisplaySurface(null);
        new Thread(this::release, "ACamVideoRelease").start();
    }

    public void release() {
        synchronized (lock) {
            stopCodecLocked();
            displaySurface = null;
        }
        pipeline.release();
    }
}
