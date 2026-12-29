package ru.acamera.watch;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import io.github.jqssun.airplay.bridge.LogListener;
import io.github.jqssun.airplay.bridge.NativeBridge;
import io.github.jqssun.airplay.bridge.RaopCallbackHandler;

import java.io.File;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * AirPlay Mirroring receiver controller (powered by GPLv3 UxPlay / libairplay_native.so).
 * - Video-only: intentionally never starts local audio playback so Bluetooth headphones keep playing music.
 * - Auto-re-registers mDNS when the watch switches Wi-Fi (Home Wi-Fi <-> iPhone Personal Hotspot).
 */
public final class AirPlayController implements RaopCallbackHandler, LogListener {
    private static final String TAG = "ACam.AirPlay";
    private static final String PREFS = "acamera_airplay";
    private static final String KEY_HW_ADDR = "hw_addr_hex";
    public static final String SERVER_NAME = "A-Camera";
    private static final int DEFAULT_PORT = 7000;
    private static final int TARGET_W = 384;
    private static final int TARGET_H = 682;
    private static final int TARGET_FPS = 15;
    private static final long WAKELOCK_TIMEOUT_MS = 10L * 60L * 1000L;
    private static final long WAKELOCK_REFRESH_INTERVAL_MS = 4L * 60L * 1000L;
    private static final long IDLE_WAKELOCK_RELEASE_MS = 35_000L;

    public interface Listener {
        void onAirPlayStateChanged();
        void onVideoSizeChanged(int width, int height);
    }

    private final Context ctx;
    private final VideoDecoder decoder;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object wakeLockSync = new Object();

    private long nativeHandle = 0L;
    private int boundPort = 0;
    private NsdManager nsdManager;
    private WifiManager.MulticastLock multicastLock;
    private WifiManager.WifiLock wifiLock;
    private PowerManager.WakeLock wakeLock;
    private final List<NsdManager.RegistrationListener> nsdListeners = new ArrayList<>();
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;

    private volatile boolean running = false;
    private volatile boolean mirroringActive = false;
    private volatile int videoWidth = 0;
    private volatile int videoHeight = 0;
    private volatile int sessionGen = 0;
    private volatile long lastFrameAtUptimeMs = 0L;
    private volatile long lastWakeRefreshUptimeMs = 0L;
    private long lastUnregisterUptimeMs = 0L;

    private final Runnable wakeLockIdleRelease = () -> {
        synchronized (AirPlayController.this) {
            if (!running) return;
            long now = android.os.SystemClock.uptimeMillis();
            if (!mirroringActive || (lastFrameAtUptimeMs > 0L && now - lastFrameAtUptimeMs >= IDLE_WAKELOCK_RELEASE_MS)) {
                setWakeLockHeld(false);
            } else {
                // Re-arm watchdog while mirroring stays active
                main.postDelayed(this.wakeLockIdleRelease, IDLE_WAKELOCK_RELEASE_MS);
            }
        }
    };

    private final Runnable reregisterTask = () -> {
        final int p;
        synchronized (AirPlayController.this) {
            if (!running || nativeHandle == 0L || boundPort <= 0) return;
            p = boundPort;
            Log.i(TAG, "Wi-Fi changed -> re-registering AirPlay mDNS on port " + p);
            unregisterNsd();
        }
        // Wait 350ms for Android 10 NsdManager async unregister so name stays 'A-Camera' (not 'A-Camera (2)')
        main.postDelayed(() -> {
            synchronized (AirPlayController.this) {
                if (running && nativeHandle != 0L && boundPort == p) {
                    registerNsd(p);
                }
            }
        }, 350L);
    };

    public AirPlayController(Context ctx, VideoDecoder decoder, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.decoder = decoder;
        this.listener = listener;
    }

    public synchronized boolean start() {
        if (running) return true;
        try {
            nsdManager = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
            WifiManager wifi = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                multicastLock = wifi.createMulticastLock("acamera_mdns");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
                wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "acamera:wifi");
                wifiLock.setReferenceCounted(false);
            }
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "acamera:airplay");
                wakeLock.setReferenceCounted(false);
            }

            byte[] hwAddr = getOrCreateHwAddr();
            String keyFile = new File(ctx.getFilesDir(), "airplay.pem").getAbsolutePath();

            nativeHandle = NativeBridge.nativeInit(this, hwAddr, SERVER_NAME, keyFile, true, false);
            if (nativeHandle == 0L) {
                Log.e(TAG, "nativeInit returned 0");
                cleanupResources();
                return false;
            }

            // H.264 is ultra-fast & rock-solid on Huawei Watch 3 OMX.hisi.video.decoder.avc
            NativeBridge.nativeSetH265Enabled(nativeHandle, false);
            NativeBridge.nativeSetHlsEnabled(nativeHandle, false);
            NativeBridge.nativeSetFeature(nativeHandle, NativeBridge.FT_MIRROR, true);
            // Keep RAOP advertised for iOS 18 mirroring handshake compatibility, but never start audio output
            NativeBridge.nativeSetFeature(nativeHandle, NativeBridge.FT_AUDIO, true);
            NativeBridge.nativeSetPlist(nativeHandle, "maxFPS", TARGET_FPS);
            NativeBridge.nativeSetPlist(nativeHandle, "overscanned", 0);
            NativeBridge.nativeSetDisplaySize(nativeHandle, TARGET_W, TARGET_H, TARGET_FPS);

            decoder.setResolution(TARGET_W, TARGET_H);

            int port = NativeBridge.nativeStart(nativeHandle, DEFAULT_PORT);
            if (port <= 0) {
                Log.e(TAG, "nativeStart failed: " + port);
                stop();
                return false;
            }
            boundPort = port;
            running = true;
            sessionGen++;
            final int gen = sessionGen;
            long sinceUnreg = android.os.SystemClock.uptimeMillis() - lastUnregisterUptimeMs;
            if (lastUnregisterUptimeMs > 0L && sinceUnreg < 380L) {
                main.postDelayed(() -> {
                    synchronized (AirPlayController.this) {
                        if (running && sessionGen == gen && nativeHandle != 0L && boundPort == port) {
                            registerNsd(port);
                        }
                    }
                }, 380L - sinceUnreg);
            } else {
                registerNsd(port);
            }
            watchWifiChanges();
            Log.i(TAG, "AirPlay server started: '" + SERVER_NAME + "' port=" + port);
            notifyState();
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "AirPlay start failed", t);
            stop();
            return false;
        }
    }

    public synchronized void stop() {
        running = false;
        sessionGen++;
        mirroringActive = false;
        videoWidth = 0;
        videoHeight = 0;
        boundPort = 0;
        lastFrameAtUptimeMs = 0L;
        lastWakeRefreshUptimeMs = 0L;
        main.removeCallbacksAndMessages(null);
        unwatchWifiChanges();
        unregisterNsd();
        if (nativeHandle != 0L) {
            try { NativeBridge.nativeStop(nativeHandle); } catch (Throwable ignored) {}
            try { NativeBridge.nativeDestroy(nativeHandle); } catch (Throwable ignored) {}
            nativeHandle = 0L;
        }
        decoder.resetSession();
        cleanupResources();
        notifyState();
    }

    public boolean isRunning() {
        return running;
    }

    public boolean isMirroringActive() {
        return mirroringActive;
    }

    public int getVideoWidth() {
        return videoWidth;
    }

    public int getVideoHeight() {
        return videoHeight;
    }

    private void registerNsd(int port) {
        if (nsdManager == null || nativeHandle == 0L) return;
        Map<String, String> raopTxt = NativeBridge.nativeGetRaopTxtRecords(nativeHandle);
        Map<String, String> airplayTxt = NativeBridge.nativeGetAirplayTxtRecords(nativeHandle);
        String raopName = NativeBridge.nativeGetRaopServiceName(nativeHandle);
        String apName = NativeBridge.nativeGetServerName(nativeHandle);
        if (raopName == null || raopName.isEmpty()) raopName = "A-Camera";
        if (apName == null || apName.isEmpty()) apName = SERVER_NAME;

        if (raopTxt != null) registerOne(raopName, "_raop._tcp", port, raopTxt);
        if (airplayTxt != null) registerOne(apName, "_airplay._tcp", port, airplayTxt);
    }

    private void registerOne(String name, String type, int port, Map<String, String> txt) {
        try {
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName(name);
            info.setServiceType(type);
            info.setPort(port);
            for (Map.Entry<String, String> e : txt.entrySet()) {
                info.setAttribute(e.getKey(), e.getValue());
            }
            NsdManager.RegistrationListener l = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo si) {
                    Log.i(TAG, "mDNS registered: " + type + " -> " + si.getServiceName());
                }
                @Override public void onRegistrationFailed(NsdServiceInfo si, int code) {
                    Log.w(TAG, "mDNS reg failed " + type + " code=" + code);
                }
                @Override public void onServiceUnregistered(NsdServiceInfo si) {}
                @Override public void onUnregistrationFailed(NsdServiceInfo si, int code) {}
            };
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, l);
            nsdListeners.add(l);
        } catch (Throwable t) {
            Log.w(TAG, "registerOne failed for " + type, t);
        }
    }

    private void unregisterNsd() {
        if (nsdManager != null) {
            for (NsdManager.RegistrationListener l : nsdListeners) {
                try { nsdManager.unregisterService(l); } catch (Throwable ignored) {}
            }
        }
        nsdListeners.clear();
        lastUnregisterUptimeMs = android.os.SystemClock.uptimeMillis();
    }

    private void watchWifiChanges() {
        try {
            connectivityManager = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (connectivityManager == null) return;
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build();
            final boolean wifiConnectedAtStart = isWifiConnectedNow(connectivityManager);
            networkCallback = new ConnectivityManager.NetworkCallback() {
                private boolean skippedInitial = !wifiConnectedAtStart;

                @Override
                public void onAvailable(Network network) {
                    if (!skippedInitial) {
                        skippedInitial = true;
                        return;
                    }
                    main.removeCallbacks(reregisterTask);
                    main.postDelayed(reregisterTask, 1200L);
                }
            };
            connectivityManager.registerNetworkCallback(req, networkCallback);
        } catch (Throwable t) {
            Log.w(TAG, "watchWifiChanges failed", t);
        }
    }

    private void unwatchWifiChanges() {
        if (connectivityManager != null && networkCallback != null) {
            try { connectivityManager.unregisterNetworkCallback(networkCallback); } catch (Throwable ignored) {}
        }
        networkCallback = null;
    }

    private static boolean isWifiConnectedNow(ConnectivityManager cm) {
        try {
            Network active = cm.getActiveNetwork();
            if (active == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        } catch (Throwable t) {
            return false;
        }
    }

    private void setWakeLockHeld(boolean hold) {
        synchronized (wakeLockSync) {
            if (wakeLock != null) {
                try {
                    if (hold && running) {
                        wakeLock.acquire(WAKELOCK_TIMEOUT_MS);
                    } else if (wakeLock.isHeld()) {
                        wakeLock.release();
                    }
                } catch (Throwable ignored) {}
            }
            if (wifiLock != null) {
                try {
                    if (hold && running) {
                        if (!wifiLock.isHeld()) wifiLock.acquire();
                    } else if (wifiLock.isHeld()) {
                        wifiLock.release();
                    }
                } catch (Throwable ignored) {}
            }
        }
    }

    private void cleanupResources() {
        if (multicastLock != null) {
            try { if (multicastLock.isHeld()) multicastLock.release(); } catch (Throwable ignored) {}
            multicastLock = null;
        }
        synchronized (wakeLockSync) {
            if (wifiLock != null) {
                try { if (wifiLock.isHeld()) wifiLock.release(); } catch (Throwable ignored) {}
                wifiLock = null;
            }
            if (wakeLock != null) {
                try { if (wakeLock.isHeld()) wakeLock.release(); } catch (Throwable ignored) {}
                wakeLock = null;
            }
        }
    }

    /** Persists a random locally-administered MAC in app storage instead of exposing real wlan0 hardware MAC. */
    private byte[] getOrCreateHwAddr() {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String saved = sp.getString(KEY_HW_ADDR, "");
        if (saved != null && saved.length() == 12) {
            try {
                byte[] out = new byte[6];
                for (int i = 0; i < 6; i++) {
                    out[i] = (byte) Integer.parseInt(saved.substring(i * 2, i * 2 + 2), 16);
                }
                return out;
            } catch (Throwable ignored) {}
        }
        byte[] rnd = new byte[6];
        new SecureRandom().nextBytes(rnd);
        rnd[0] = (byte) ((rnd[0] & 0xFE) | 0x02);
        StringBuilder sb = new StringBuilder(12);
        for (byte b : rnd) sb.append(String.format("%02x", b & 0xff));
        sp.edit().putString(KEY_HW_ADDR, sb.toString()).apply();
        return rnd;
    }

    private void notifyState() {
        if (listener != null) main.post(listener::onAirPlayStateChanged);
    }

    // --- RaopCallbackHandler (called from native threads) ---

    @Override
    public void onVideoData(byte[] data, long ntpTimeNs, boolean isH265) {
        if (!running) return;
        long now = android.os.SystemClock.uptimeMillis();
        lastFrameAtUptimeMs = now;
        if (!mirroringActive) {
            mirroringActive = true;
            lastWakeRefreshUptimeMs = now;
            setWakeLockHeld(true);
            main.removeCallbacks(wakeLockIdleRelease);
            main.postDelayed(wakeLockIdleRelease, IDLE_WAKELOCK_RELEASE_MS);
            notifyState();
        } else if (now - lastWakeRefreshUptimeMs >= WAKELOCK_REFRESH_INTERVAL_MS) {
            lastWakeRefreshUptimeMs = now;
            setWakeLockHeld(true);
        }
        decoder.feedFrame(data, ntpTimeNs, isH265);
    }

    @Override
    public void onVideoSize(float srcW, float srcH, float w, float h) {
        if (!running) return;
        int iw = Math.round(w);
        int ih = Math.round(h);
        if (iw > 0 && ih > 0 && iw <= 1920 && ih <= 1920) {
            videoWidth = iw;
            videoHeight = ih;
            decoder.setResolution(iw, ih);
            mirroringActive = true;
            setWakeLockHeld(true);
            Log.i(TAG, "AirPlay video size: " + iw + "x" + ih);
            if (listener != null) {
                main.post(() -> {
                    listener.onVideoSizeChanged(iw, ih);
                    listener.onAirPlayStateChanged();
                });
            }
        }
    }

    @Override
    public void onMirrorRunning(boolean isRunning) {
        Log.i(TAG, "onMirrorRunning=" + isRunning);
        mirroringActive = isRunning && running;
        setWakeLockHeld(mirroringActive);
        if (!mirroringActive) {
            decoder.resetSession();
        }
        notifyState();
    }

    @Override
    public void onConnectionInit() {
        synchronized (this) {
            if (!running) return;
            Log.i(TAG, "AirPlay client connected");
            lastWakeRefreshUptimeMs = android.os.SystemClock.uptimeMillis();
            setWakeLockHeld(true);
            main.removeCallbacks(wakeLockIdleRelease);
            main.postDelayed(wakeLockIdleRelease, IDLE_WAKELOCK_RELEASE_MS);
        }
        notifyState();
    }

    @Override
    public void onConnectionDestroy() {
        Log.i(TAG, "AirPlay client disconnected");
        mirroringActive = false;
        videoWidth = 0;
        videoHeight = 0;
        setWakeLockHeld(false);
        decoder.resetSession();
        notifyState();
    }

    @Override
    public void onConnectionReset(int reason) {
        Log.i(TAG, "AirPlay connection reset reason=" + reason);
        mirroringActive = false;
        videoWidth = 0;
        videoHeight = 0;
        setWakeLockHeld(false);
        decoder.resetSession();
        notifyState();
    }

    // Audio intentionally muted / ignored so watch headphones keep playing music
    @Override public void onAudioFormat(int ct, int spf, boolean usingScreen) {}
    @Override public void onClientVolume(float db) {}
    @Override public float onClientVolumeQuery() { return 0.0f; }
    @Override public void onAudioTeardown() {}
    @Override public void onDisplayPin(String pin) {}
    @Override public void onMetadata(byte[] data) {}
    @Override public void onCoverArt(byte[] data) {}
    @Override public void onProgress(long start, long curr, long end) {}
    @Override public void onDacpId(String dacpId, String activeRemote) {}
    @Override public void onVideoPlay(String location, float startPositionSeconds) {}
    @Override public void onVideoScrub(float positionSeconds) {}
    @Override public void onVideoRate(float rate) {}
    @Override public void onVideoStop() {}
    @Override public void onVideoSessionPoll() {}

    @Override
    public void onLog(String msg) {
        Log.d(TAG, msg);
    }
}
