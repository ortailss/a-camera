package ru.acamera.watch;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.SurfaceTexture;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Core foreground service for A-Camera:
 * - Hosts BLE HID shutter (always ready, 0 iOS apps required)
 * - Hosts AirPlay Mirroring receiver + hardware H.264 decoder
 * - Runs countdown timer / intervalometer
 * - Renders draggable floating workout button + expandable live mini-viewfinder over Workout screen
 */
public final class CameraService extends Service {
    private static final String TAG = "ACam.Service";
    private static final String CHANNEL_ID = "acamera_svc";
    private static final int NOTIF_ID = 201;

    private static final String PREFS = "acamera_prefs";
    private static final String KEY_OVERLAY_ENABLED = "overlay_enabled";
    private static final String KEY_AIRPLAY_ENABLED = "airplay_enabled";
    private static final String KEY_TRACKPAD_ENABLED = "trackpad_enabled";
    private static final String KEY_MAX_BRIGHTNESS = "max_brightness";
    private static final String KEY_TIMER_MODE = "timer_mode";
    private static final String KEY_AUTO_OFF_MIN = "auto_off_min";
    private static final String KEY_OV_X = "ov_x";
    private static final String KEY_OV_Y = "ov_y";

    public static final float DEFAULT_ZOOM = 0.90f;
    public static final float MAX_ZOOM = 1.16f;
    private static final float BASE_FILL_BOOST = 1.12f;

    // Timer modes: 0=instant, 3=3s, 5=5s, 10=10s, -5=interval every 5s
    public static final int[] TIMER_MODES = new int[] { 0, 3, 5, 10, -5 };
    // Idle auto-shutdown modes in minutes: 0=off, 15, 30 (default), 60
    public static final int[] AUTO_OFF_MODES = new int[] { 0, 15, 30, 60 };
    private static final long IDLE_CHECK_INTERVAL_MS = 60_000L;

    public interface UiListener {
        void onStateChanged();
        void onShutterFlash();
        void onVideoSizeChanged(int w, int h);
        void onServiceShutdown();
    }

    public final class LocalBinder extends Binder {
        public CameraService getService() {
            return CameraService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());

    private SharedPreferences prefs;
    private Vibrator vibrator;
    private WindowManager windowManager;

    private BleHidController bleHid;
    private VideoDecoder videoDecoder;
    private AirPlayController airPlay;

    private UiListener uiListener;
    private Surface activitySurface;
    private boolean activityVisible = false;
    private volatile boolean shuttingDown = false;

    private boolean overlayEnabled = true;
    private boolean airPlayEnabled = false;
    private boolean trackpadEnabled = false;
    private boolean maxBrightnessEnabled = false;
    private int timerMode = 0;
    private int autoOffMinutes = 30;
    private int previewRotationDeg = 0; // 0, 90, 180, 270
    private long lastActivityMs = 0L;

    // Active timer / intervalometer state
    private int countdownRemaining = 0;
    private int countdownTotalSec = 0;
    private long countdownEndUptimeMs = 0L;
    private boolean intervalRunning = false;
    private int shotCount = 0;

    // Floating workout overlay state
    private View bubbleView;
    private BubbleDrawableView bubbleInner;
    private WindowManager.LayoutParams bubbleLp;

    private View miniOverlayRoot;
    private TextureView miniTextureView;
    private TextView miniTimerBtn;
    private CameraUi.ShutterButtonView miniShutterBtn;
    private TextView miniCountdownLabel;
    private TextView miniHintLabel;
    private Surface miniSurface;
    private boolean miniBurstActive = false;
    private final Runnable miniBurstTask = () -> {
        if (timerMode == 0 && miniOverlayRoot != null) {
            miniBurstActive = true;
            if (miniShutterBtn != null) {
                miniShutterBtn.setPressedVisual(true, true);
            }
            startBurst();
        }
    };

    private final Runnable idleCheckTask = new Runnable() {
        @Override
        public void run() {
            if (isMirroringActive() || countdownRemaining > 0 || intervalRunning || miniBurstActive) {
                lastActivityMs = SystemClock.elapsedRealtime();
            } else if (autoOffMinutes > 0) {
                long idleMs = SystemClock.elapsedRealtime() - lastActivityMs;
                if (idleMs >= autoOffMinutes * 60_000L) {
                    Log.i(TAG, "Idle auto-off triggered after " + autoOffMinutes + " min");
                    shutdownCompletely();
                    return;
                }
            }
            main.postDelayed(this, IDLE_CHECK_INTERVAL_MS);
        }
    };

    private final Runnable countdownTick = new Runnable() {
        @Override
        public void run() {
            if (countdownRemaining > 1) {
                countdownRemaining--;
                vibrateTick();
                updateOverlayVisuals();
                notifyUi();
                main.postDelayed(this, 1000L);
            } else {
                countdownRemaining = 0;
                countdownTotalSec = 0;
                countdownEndUptimeMs = 0L;
                fireShutterNow();
                if (intervalRunning && timerMode < 0) {
                    int sec = Math.abs(timerMode);
                    countdownRemaining = sec;
                    countdownTotalSec = sec;
                    countdownEndUptimeMs = SystemClock.uptimeMillis() + sec * 1000L;
                    updateOverlayVisuals();
                    notifyUi();
                    main.postDelayed(this, 1000L);
                } else {
                    updateOverlayVisuals();
                    notifyUi();
                }
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        L10n.init(this);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);

        overlayEnabled = prefs.getBoolean(KEY_OVERLAY_ENABLED, true);
        airPlayEnabled = prefs.getBoolean(KEY_AIRPLAY_ENABLED, false);
        trackpadEnabled = prefs.getBoolean(KEY_TRACKPAD_ENABLED, false);
        maxBrightnessEnabled = prefs.getBoolean(KEY_MAX_BRIGHTNESS, false);
        timerMode = prefs.getInt(KEY_TIMER_MODE, 0);
        autoOffMinutes = prefs.getInt(KEY_AUTO_OFF_MIN, 30);
        lastActivityMs = SystemClock.elapsedRealtime();

        createNotificationChannel();
        enterForeground(L10n.t("notif_ready"));

        videoDecoder = new VideoDecoder();
        bleHid = new BleHidController(this, () -> {
            updateOverlayVisuals();
            notifyUi();
        });
        airPlay = new AirPlayController(this, videoDecoder, new AirPlayController.Listener() {
            @Override
            public void onAirPlayStateChanged() {
                touchActivity();
                updateForegroundStatus();
                updateOverlayVisuals();
                notifyUi();
            }

            @Override
            public void onVideoSizeChanged(int width, int height) {
                touchActivity();
                applyMiniTextureTransform();
                if (uiListener != null) uiListener.onVideoSizeChanged(width, height);
            }
        });

        startSubsystems();
    }

    private void startSubsystems() {
        shuttingDown = false;
        lastActivityMs = SystemClock.elapsedRealtime();
        enterForeground(L10n.t("notif_ready"));
        if (videoDecoder == null) videoDecoder = new VideoDecoder();
        if (bleHid != null) bleHid.start();
        if (airPlayEnabled && airPlay != null) {
            airPlay.start();
        }
        updateForegroundStatus();
        // Don't flash floating bubble during cold activity launch; MainActivity.onPause() triggers it on minimize.
        if (activityVisible) {
            syncOverlayVisibility();
        }
        main.removeCallbacks(idleCheckTask);
        main.postDelayed(idleCheckTask, IDLE_CHECK_INTERVAL_MS);
    }

    private void reviveIfNeeded() {
        if (!shuttingDown) return;
        // Re-opened quickly before Android destroyed the bound Service instance — revive cleanly!
        videoDecoder = new VideoDecoder();
        if (miniSurface == null && activitySurface != null) {
            videoDecoder.setSurface(activitySurface);
        }
        airPlay = new AirPlayController(this, videoDecoder, new AirPlayController.Listener() {
            @Override
            public void onAirPlayStateChanged() {
                touchActivity();
                updateForegroundStatus();
                updateOverlayVisuals();
                notifyUi();
            }

            @Override
            public void onVideoSizeChanged(int width, int height) {
                touchActivity();
                applyMiniTextureTransform();
                if (uiListener != null) uiListener.onVideoSizeChanged(width, height);
            }
        });
        startSubsystems();
        notifyUi();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        reviveIfNeeded();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    public void setUiListener(UiListener l) {
        this.uiListener = l;
    }

    public void clearUiListener(UiListener l) {
        if (this.uiListener == l) {
            this.uiListener = null;
        }
    }

    public void setActivityVisible(boolean visible) {
        if (visible && shuttingDown) {
            reviveIfNeeded();
        }
        if (shuttingDown) return;
        activityVisible = visible;
        if (visible) {
            touchActivity();
            // Remove overlay synchronously on main thread to avoid race with setActivitySurface()
            if (Looper.myLooper() == Looper.getMainLooper()) {
                removeMiniOverlay();
                removeBubble();
            } else {
                syncOverlayVisibility();
            }
            if (miniSurface == null && activitySurface != null) {
                videoDecoder.setSurface(activitySurface);
            }
        } else {
            syncOverlayVisibility();
        }
    }

    public void setActivitySurface(Surface s) {
        activitySurface = s;
        if (miniSurface == null) {
            videoDecoder.setSurface(s);
        }
    }

    public void clearActivitySurface(Surface s) {
        if (activitySurface == s) {
            activitySurface = null;
            if (miniSurface == null) {
                videoDecoder.clearSurface(s);
            }
        }
    }

    // --- State getters & toggles ---

    public boolean isBleReady() { return bleHid != null && bleHid.isReady(); }
    public boolean isBleHidActive() { return bleHid != null && bleHid.isHidActive(); }
    public boolean isBleMouseSubscribed() { return bleHid != null && bleHid.isMouseSubscribed(); }
    public boolean isBleRefreshing() { return bleHid != null && bleHid.isRefreshingBt(); }
    public boolean isBleConnected() { return bleHid != null && bleHid.isConnected(); }
    public String getBleDeviceName() { return bleHid != null ? bleHid.getConnectedName() : ""; }
    public void refreshWatchBluetooth() { if (bleHid != null) bleHid.refreshBluetoothOnWatch(); }

    public void sendMouseMove(int dx, int dy, boolean buttonDown) {
        touchActivity();
        if (bleHid != null) bleHid.sendMouseMove(dx, dy, buttonDown);
    }

    public void sendMouseClick() {
        touchActivity();
        vibrateTick();
        if (bleHid != null) bleHid.sendMouseClick();
    }

    public void releaseMouseButton() {
        if (bleHid != null) bleHid.releaseMouseButton();
    }

    public boolean isAirPlayEnabled() { return airPlayEnabled; }
    public boolean isTrackpadEnabled() { return trackpadEnabled; }
    public boolean isMaxBrightnessEnabled() { return maxBrightnessEnabled; }
    public boolean isAirPlayRunning() { return airPlay != null && airPlay.isRunning(); }
    public boolean isMirroringActive() { return airPlay != null && airPlay.isMirroringActive(); }
    public int getVideoWidth() { return airPlay != null ? airPlay.getVideoWidth() : 0; }
    public int getVideoHeight() { return airPlay != null ? airPlay.getVideoHeight() : 0; }
    public int getVideoFps() { return videoDecoder != null ? videoDecoder.getFps() : 0; }

    public int getTimerMode() { return timerMode; }
    public int getAutoOffMinutes() { return autoOffMinutes; }
    public int getPreviewRotation() { return previewRotationDeg; }
    public int getCountdownRemaining() { return countdownRemaining; }
    public int getCountdownTotalSec() { return countdownTotalSec; }
    public long getCountdownEndUptimeMs() { return countdownEndUptimeMs; }
    public boolean isIntervalRunning() { return intervalRunning; }
    public int getShotCount() { return shotCount; }

    public void cyclePreviewRotation() {
        touchActivity();
        previewRotationDeg = (previewRotationDeg + 90) % 360;
        vibrateTick();
        applyMiniTextureTransform();
        notifyUi();
    }

    public void touchActivity() {
        lastActivityMs = SystemClock.elapsedRealtime();
    }

    public void cycleAutoOffMinutes() {
        touchActivity();
        int idx = 0;
        for (int i = 0; i < AUTO_OFF_MODES.length; i++) {
            if (AUTO_OFF_MODES[i] == autoOffMinutes) {
                idx = (i + 1) % AUTO_OFF_MODES.length;
                break;
            }
        }
        autoOffMinutes = AUTO_OFF_MODES[idx];
        prefs.edit().putInt(KEY_AUTO_OFF_MIN, autoOffMinutes).apply();
        vibrateTick();
        notifyUi();
    }

    public static String formatAutoOffLabel(int minutes) {
        if (minutes <= 0) return L10n.t("off");
        return L10n.t("min_fmt", minutes);
    }

    public void cycleTimerMode() {
        touchActivity();
        cancelTimer();
        int idx = 0;
        for (int i = 0; i < TIMER_MODES.length; i++) {
            if (TIMER_MODES[i] == timerMode) {
                idx = (i + 1) % TIMER_MODES.length;
                break;
            }
        }
        timerMode = TIMER_MODES[idx];
        prefs.edit().putInt(KEY_TIMER_MODE, timerMode).apply();
        vibrateTick();
        updateOverlayVisuals();
        notifyUi();
    }

    public static String formatTimerLabel(int mode) {
        String u = L10n.t("sec_unit");
        if (mode == 0) return "0" + u;
        if (mode > 0) return mode + u;
        return "∞" + Math.abs(mode) + u;
    }

    public void onLanguageChanged() {
        updateForegroundStatus();
        updateOverlayVisuals();
        notifyUi();
    }

    public boolean isOverlayEnabled() { return overlayEnabled; }
    public boolean canDrawOverlay() { return Settings.canDrawOverlays(this); }

    public boolean setOverlayEnabled(boolean enabled) {
        if (enabled && !canDrawOverlay()) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW not granted");
            return false;
        }
        overlayEnabled = enabled;
        prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, enabled).apply();
        syncOverlayVisibility();
        notifyUi();
        return true;
    }

    public void setTrackpadEnabled(boolean enabled) {
        touchActivity();
        trackpadEnabled = enabled;
        prefs.edit().putBoolean(KEY_TRACKPAD_ENABLED, enabled).apply();
        notifyUi();
    }

    public void setMaxBrightnessEnabled(boolean enabled) {
        touchActivity();
        maxBrightnessEnabled = enabled;
        prefs.edit().putBoolean(KEY_MAX_BRIGHTNESS, enabled).apply();
        vibrateTick();
        notifyUi();
    }

    public void setAirPlayEnabled(boolean enabled) {
        airPlayEnabled = enabled;
        prefs.edit().putBoolean(KEY_AIRPLAY_ENABLED, enabled).apply();
        if (enabled) {
            if (airPlay != null && !airPlay.isRunning()) airPlay.start();
        } else {
            if (airPlay != null && airPlay.isRunning()) airPlay.stop();
        }
        updateForegroundStatus();
        notifyUi();
    }

    // --- Shutter / Timer / Burst ---

    public void onShutterPressed() {
        touchActivity();
        // If countdown or interval is active, tapping cancels it
        if (countdownRemaining > 0 || intervalRunning) {
            cancelTimer();
            vibrateTick();
            return;
        }
        if (timerMode == 0) {
            fireShutterNow();
        } else if (timerMode > 0) {
            countdownRemaining = timerMode;
            countdownTotalSec = timerMode;
            countdownEndUptimeMs = SystemClock.uptimeMillis() + timerMode * 1000L;
            vibrateTick();
            updateOverlayVisuals();
            notifyUi();
            main.postDelayed(countdownTick, 1000L);
        } else {
            // Intervalometer: snap immediately, then every |timerMode| seconds
            intervalRunning = true;
            fireShutterNow();
            int sec = Math.abs(timerMode);
            countdownRemaining = sec;
            countdownTotalSec = sec;
            countdownEndUptimeMs = SystemClock.uptimeMillis() + sec * 1000L;
            updateOverlayVisuals();
            notifyUi();
            main.postDelayed(countdownTick, 1000L);
        }
    }

    public void cancelTimer() {
        main.removeCallbacks(countdownTick);
        countdownRemaining = 0;
        countdownTotalSec = 0;
        countdownEndUptimeMs = 0L;
        intervalRunning = false;
        updateOverlayVisuals();
        notifyUi();
    }

    public void startBurst() {
        touchActivity();
        cancelTimer();
        if (bleHid != null && bleHid.startBurst()) {
            vibrateCapture();
            if (uiListener != null) uiListener.onShutterFlash();
        }
    }

    public void stopBurst() {
        if (bleHid != null) {
            bleHid.stopBurst();
            shotCount++;
            notifyUi();
        }
    }

    private void fireShutterNow() {
        boolean ok = bleHid != null && bleHid.triggerShutter();
        if (ok) {
            shotCount++;
            vibrateCapture();
            if (bubbleInner != null) bubbleInner.flash();
            if (uiListener != null) uiListener.onShutterFlash();
            notifyUi();
        } else {
            vibrateError();
        }
    }

    public void shutdownCompletely() {
        if (shuttingDown) return;
        shuttingDown = true;
        cancelTimer();
        main.removeCallbacksAndMessages(null);
        removeMiniOverlay();
        removeBubble();
        if (airPlay != null) airPlay.stop();
        if (bleHid != null) bleHid.stop();
        if (videoDecoder != null) videoDecoder.releaseAsync();
        UiListener l = uiListener;
        if (l != null) main.post(l::onServiceShutdown);
        stopForeground(true);
        stopSelf();
    }

    // --- Workout Floating Overlay (Draggable Bubble + Expandable Mini-Viewfinder) ---

    private int[] clampBubblePosition(int x, int y, int size) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int sw = (dm != null && dm.widthPixels > 0) ? dm.widthPixels : 466;
        int sh = (dm != null && dm.heightPixels > 0) ? dm.heightPixels : 466;
        float cx = sw * 0.5f;
        float cy = sh * 0.5f;
        float bx = x + size * 0.5f;
        float by = y + size * 0.5f;
        float dx = bx - cx;
        float dy = by - cy;
        float maxR = Math.max(0f, Math.min(cx, cy) - size * 0.5f - 8f);
        float dist = (float) Math.hypot(dx, dy);
        if (dist > maxR && dist > 0.001f) {
            float scale = maxR / dist;
            bx = cx + dx * scale;
            by = cy + dy * scale;
        }
        int clampedX = Math.max(8, Math.min(sw - size - 8, Math.round(bx - size * 0.5f)));
        int clampedY = Math.max(8, Math.min(sh - size - 8, Math.round(by - size * 0.5f)));
        return new int[] { clampedX, clampedY };
    }

    private void syncOverlayVisibility() {
        main.post(() -> {
            if (shuttingDown || !overlayEnabled || !canDrawOverlay() || activityVisible) {
                removeMiniOverlay();
                removeBubble();
            } else {
                if (miniOverlayRoot == null && bubbleView == null) {
                    showBubble();
                }
            }
        });
    }

    private void showBubble() {
        if (shuttingDown || windowManager == null || bubbleView != null || !canDrawOverlay()) return;
        final int size = 84;
        bubbleInner = new BubbleDrawableView(this);

        bubbleLp = new WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        bubbleLp.gravity = Gravity.TOP | Gravity.START;
        int[] initPos = clampBubblePosition(prefs.getInt(KEY_OV_X, 360), prefs.getInt(KEY_OV_Y, 175), size);
        bubbleLp.x = initPos[0];
        bubbleLp.y = initPos[1];

        bubbleInner.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX, downRawY;
            private int startX, startY;
            private boolean dragged;
            private boolean longPressFired;
            private final Runnable longPressTask = () -> {
                if (!dragged) {
                    longPressFired = true;
                    vibrateTick();
                    openMiniViewfinder();
                }
            };

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        startX = bubbleLp.x;
                        startY = bubbleLp.y;
                        dragged = false;
                        longPressFired = false;
                        main.postDelayed(longPressTask, 450L);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downRawX;
                        float dy = e.getRawY() - downRawY;
                        if (Math.hypot(dx, dy) > 14f) {
                            dragged = true;
                            main.removeCallbacks(longPressTask);
                        }
                        if (dragged) {
                            int[] clamped = clampBubblePosition(startX + (int) dx, startY + (int) dy, size);
                            bubbleLp.x = clamped[0];
                            bubbleLp.y = clamped[1];
                            try { windowManager.updateViewLayout(bubbleInner, bubbleLp); } catch (Throwable ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        main.removeCallbacks(longPressTask);
                        if (dragged) {
                            prefs.edit().putInt(KEY_OV_X, bubbleLp.x).putInt(KEY_OV_Y, bubbleLp.y).apply();
                        } else if (!longPressFired) {
                            onShutterPressed();
                        }
                        return true;
                }
                return false;
            }
        });

        try {
            windowManager.addView(bubbleInner, bubbleLp);
            bubbleView = bubbleInner;
            updateOverlayVisuals();
            Log.i(TAG, "Workout overlay bubble shown");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to show workout bubble", t);
            bubbleView = null;
            bubbleInner = null;
        }
    }

    private void removeBubble() {
        if (bubbleView != null && windowManager != null) {
            try { windowManager.removeView(bubbleView); } catch (Throwable ignored) {}
        }
        bubbleView = null;
        bubbleInner = null;
    }

    private void openMiniViewfinder() {
        if (windowManager == null || miniOverlayRoot != null || !canDrawOverlay()) return;
        removeBubble();

        int boxW = 308;
        int boxH = 346;
        int barH = 74;

        FrameLayout card = new FrameLayout(this);
        card.setBackground(CameraUi.roundBg(0xEB080C12, 0x38FFFFFF, 2, 38f));
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 38f);
            }
        });

        miniTextureView = new TextureView(this);
        FrameLayout.LayoutParams tvLp = new FrameLayout.LayoutParams(boxW, boxH - barH);
        tvLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        card.addView(miniTextureView, tvLp);

        miniTextureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                miniSurface = new Surface(st);
                videoDecoder.setSurface(miniSurface);
                applyMiniTextureTransform();
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                applyMiniTextureTransform();
            }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                if (miniSurface != null) {
                    videoDecoder.clearSurface(miniSurface);
                    try { miniSurface.release(); } catch (Throwable ignored) {}
                    miniSurface = null;
                }
                if (activityVisible && activitySurface != null) {
                    videoDecoder.setSurface(activitySurface);
                }
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}
        });

        // Hint label if AirPlay isn't streaming yet
        miniHintLabel = new TextView(this);
        miniHintLabel.setText(isMirroringActive() ? "" : L10n.t("mini_hint"));
        miniHintLabel.setTextColor(0xFF9DB0C4);
        miniHintLabel.setTextSize(11f);
        miniHintLabel.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams hLp = new FrameLayout.LayoutParams(boxW - 24, boxH - barH);
        hLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        card.addView(miniHintLabel, hLp);

        // Live countdown digit right over mini preview
        miniCountdownLabel = new TextView(this);
        miniCountdownLabel.setTextSize(42f);
        miniCountdownLabel.setTextColor(CameraUi.ACCENT_AMBER);
        miniCountdownLabel.getPaint().setFakeBoldText(true);
        miniCountdownLabel.setShadowLayer(8f, 0f, 0f, Color.BLACK);
        miniCountdownLabel.setGravity(Gravity.CENTER);
        miniCountdownLabel.setVisibility(View.GONE);
        card.addView(miniCountdownLabel, hLp);

        // Bottom frosted control strip: [Timer]  (Shutter)  [Expand] [Minimize]
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        bar.setBackgroundColor(0xE00A0F18);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(boxW, barH);
        barLp.gravity = Gravity.BOTTOM;
        card.addView(bar, barLp);

        miniTimerBtn = makeMiniTextBtn(formatTimerLabel(timerMode), 60, v -> cycleTimerMode());
        bar.addView(miniTimerBtn);

        miniShutterBtn = new CameraUi.ShutterButtonView(this, false);
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(62, 62);
        shLp.leftMargin = 10;
        shLp.rightMargin = 10;
        miniShutterBtn.setLayoutParams(shLp);
        miniShutterBtn.setActiveTimer(countdownRemaining > 0 || intervalRunning);
        miniShutterBtn.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    touchActivity();
                    miniBurstActive = false;
                    miniShutterBtn.setPressedVisual(true, false);
                    main.postDelayed(miniBurstTask, 420L);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    main.removeCallbacks(miniBurstTask);
                    miniShutterBtn.setPressedVisual(false, false);
                    if (miniBurstActive) {
                        miniBurstActive = false;
                        stopBurst();
                    } else if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                        onShutterPressed();
                    }
                    return true;
            }
            return false;
        });
        bar.addView(miniShutterBtn);

        FrameLayout expandBtn = CameraUi.makeGlassIconButton(
                this, CameraUi.Glyph.EXPAND, 52, 0x20FFFFFF, 0x28FFFFFF, Color.WHITE, v -> {
                    removeMiniOverlay();
                    Intent i = new Intent(this, MainActivity.class);
                    i.putExtra(MainActivity.EXTRA_OPEN_CAMERA, true);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    startActivity(i);
                });
        ((LinearLayout.LayoutParams) expandBtn.getLayoutParams()).rightMargin = 8;
        bar.addView(expandBtn);

        FrameLayout minBtn = CameraUi.makeGlassIconButton(
                this, CameraUi.Glyph.MINIMIZE, 52, 0x20FFFFFF, 0x28FFFFFF, 0xFFD0DCE8, v -> {
                    removeMiniOverlay();
                    if (overlayEnabled && !activityVisible) showBubble();
                });
        bar.addView(minBtn);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                boxW, boxH,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.CENTER;

        try {
            windowManager.addView(card, lp);
            miniOverlayRoot = card;
            updateOverlayVisuals();
        } catch (Throwable t) {
            Log.e(TAG, "Failed to open mini viewfinder", t);
            if (overlayEnabled && !activityVisible) showBubble();
        }
    }

    private TextView makeMiniTextBtn(String text, int w, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(11.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(CameraUi.roundBg(0x20FFFFFF, 0x28FFFFFF, 1, 26f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, 52);
        lp.rightMargin = 4;
        tv.setLayoutParams(lp);
        tv.setOnClickListener(l);
        CameraUi.attachSpringTap(tv);
        return tv;
    }

    private void removeMiniOverlay() {
        main.removeCallbacks(miniBurstTask);
        if (miniBurstActive) {
            miniBurstActive = false;
            stopBurst();
        }
        if (miniSurface != null) {
            videoDecoder.clearSurface(miniSurface);
            try { miniSurface.release(); } catch (Throwable ignored) {}
            miniSurface = null;
        }
        if (miniOverlayRoot != null && windowManager != null) {
            try { windowManager.removeView(miniOverlayRoot); } catch (Throwable ignored) {}
        }
        miniOverlayRoot = null;
        miniTextureView = null;
        miniTimerBtn = null;
        miniShutterBtn = null;
        miniCountdownLabel = null;
        miniHintLabel = null;
        if (activityVisible && activitySurface != null) {
            videoDecoder.setSurface(activitySurface);
        }
    }

    private void applyMiniTextureTransform() {
        if (miniTextureView == null) return;
        main.post(() -> {
            if (miniTextureView == null) return;
            int vw = miniTextureView.getWidth();
            int vh = miniTextureView.getHeight();
            int vidW = getVideoWidth();
            int vidH = getVideoHeight();
            if (vw <= 0 || vh <= 0 || vidW <= 0 || vidH <= 0) return;
            Matrix m = computeZoomTransform(vw, vh, vidW, vidH, DEFAULT_ZOOM, previewRotationDeg);
            miniTextureView.setTransform(m);
        });
    }

    /** Exact minimum zoom where the entire iPhone screen fits inside the watch screen. */
    public static float computeMinFitZoom(int viewW, int viewH, int videoW, int videoH, int rotDeg) {
        if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0) return 0.50f;
        boolean swapped = (rotDeg == 90 || rotDeg == 270);
        float effW = swapped ? videoH : videoW;
        float effH = swapped ? videoW : videoH;
        float viewRatio = (float) viewW / viewH;
        float videoRatio = effW / effH;
        float fitOverFill = (videoRatio < viewRatio) ? (videoRatio / viewRatio) : (viewRatio / videoRatio);
        return Math.max(0.35f, Math.min(0.85f, fitOverFill / BASE_FILL_BOOST));
    }

    /** Smooth aspect-preserving zoom + optional 90/180/270 rotation + vertical pan (-1=top, 0=center, +1=bottom of iPhone screen). */
    public static Matrix computeZoomTransform(int viewW, int viewH, int videoW, int videoH, float userZoom, int rotDeg) {
        return computeZoomTransform(viewW, viewH, videoW, videoH, userZoom, rotDeg, 0f);
    }

    public static Matrix computeZoomTransform(int viewW, int viewH, int videoW, int videoH, float userZoom, int rotDeg, float panNorm) {
        Matrix m = new Matrix();
        boolean swapped = (rotDeg == 90 || rotDeg == 270);
        float viewRatio = (float) viewW / viewH;
        float videoRatio = (float) videoW / videoH;
        // Undo TextureView stretch to preserve source aspect ratio before rotation
        float sx = 1f, sy = 1f;
        if (videoRatio < viewRatio) {
            sy = viewRatio / videoRatio;
        } else {
            sx = videoRatio / viewRatio;
        }
        float factor = BASE_FILL_BOOST * userZoom;
        float cx = viewW * 0.5f;
        float cy = viewH * 0.5f;
        float finalSx = sx * factor;
        float finalSy = sy * factor;
        if (swapped) {
            float effRatio = (float) videoH / videoW;
            float norm = (effRatio < viewRatio) ? (effRatio / viewRatio) : (viewRatio / effRatio);
            float baseNorm = (videoRatio < viewRatio) ? (videoRatio / viewRatio) : (viewRatio / videoRatio);
            float adjust = (baseNorm > 0.01f) ? (norm / baseNorm) : 1f;
            finalSx *= adjust;
            finalSy *= adjust;
        }
        m.setScale(finalSx, finalSy, cx, cy);
        if (Math.abs(panNorm) > 0.001f) {
            float clampedPan = Math.max(-1f, Math.min(1f, panNorm));
            float scaledW = viewW * finalSx;
            float scaledH = viewH * finalSy;
            float maxPanX = Math.max(0f, (scaledW - viewW) * 0.5f);
            float maxPanY = Math.max(0f, (scaledH - viewH) * 0.5f);
            // Pan along the dominant oversized axis (Y for portrait iPhone, X for landscape stream)
            if (maxPanY >= maxPanX) {
                m.postTranslate(0f, -clampedPan * maxPanY);
            } else {
                m.postTranslate(-clampedPan * maxPanX, 0f);
            }
        }
        if (rotDeg != 0) {
            m.postRotate(rotDeg, cx, cy);
        }
        return m;
    }

    private void updateOverlayVisuals() {
        if (shuttingDown) return;
        main.post(() -> {
            if (shuttingDown) return;
            if (bubbleInner != null) bubbleInner.invalidate();
            if (miniTimerBtn != null) {
                miniTimerBtn.setText(formatTimerLabel(timerMode));
                miniTimerBtn.setTextColor(timerMode != 0 ? CameraUi.ACCENT_AMBER : Color.WHITE);
            }
            if (miniShutterBtn != null) {
                miniShutterBtn.setActiveTimer(countdownRemaining > 0 || intervalRunning);
            }
            if (miniHintLabel != null) {
                miniHintLabel.setText(isMirroringActive() ? "" : L10n.t("mini_hint"));
            }
            if (miniCountdownLabel != null) {
                if (countdownRemaining > 0) {
                    miniCountdownLabel.setText(String.valueOf(countdownRemaining));
                    miniCountdownLabel.setVisibility(View.VISIBLE);
                } else {
                    miniCountdownLabel.setVisibility(View.GONE);
                }
            }
        });
    }

    private final class BubbleDrawableView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint innerRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint.FontMetrics fm = new Paint.FontMetrics();
        private long flashUntil = 0L;

        BubbleDrawableView(Context c) {
            super(c);
            bgPaint.setStyle(Paint.Style.FILL);
            innerRimPaint.setStyle(Paint.Style.STROKE);
            innerRimPaint.setStrokeWidth(1.5f);
            innerRimPaint.setColor(0x36FFFFFF);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(4.0f);
            iconPaint.setStyle(Paint.Style.FILL);
            iconPaint.setColor(Color.WHITE);
            textPaint.setColor(Color.WHITE);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setFakeBoldText(true);
            textPaint.setTextSize(30f);
        }

        void flash() {
            flashUntil = SystemClock.uptimeMillis() + 260L;
            invalidate();
            postDelayed(this::invalidate, 280L);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = Math.min(cx, cy) - 4f;
            boolean flashing = SystemClock.uptimeMillis() < flashUntil;

            bgPaint.setColor(flashing ? 0xEE2EE58C : 0xD40A0F18);
            canvas.drawCircle(cx, cy, r, bgPaint);

            int ringColor;
            if (flashing) ringColor = Color.WHITE;
            else if (countdownRemaining > 0) ringColor = CameraUi.ACCENT_AMBER;
            else if (isMirroringActive()) ringColor = CameraUi.ACCENT_EMERALD;
            else if (isBleConnected()) ringColor = CameraUi.ACCENT_SAPPHIRE;
            else ringColor = 0xFF7A8B9C;

            ringPaint.setColor(ringColor);
            canvas.drawCircle(cx, cy, r - 1f, ringPaint);
            canvas.drawCircle(cx, cy, r - 5f, innerRimPaint);

            if (countdownRemaining > 0) {
                textPaint.getFontMetrics(fm);
                float ty = cy - (fm.ascent + fm.descent) * 0.5f;
                canvas.drawText(String.valueOf(countdownRemaining), cx, ty, textPaint);
            } else {
                // Sleek optical lens puck (crisp concentric aperture rings)
                iconPaint.setStyle(Paint.Style.STROKE);
                iconPaint.setStrokeWidth(3.0f);
                iconPaint.setColor(flashing ? 0xFF06100B : Color.WHITE);
                canvas.drawCircle(cx, cy, 15.5f, iconPaint);
                iconPaint.setStyle(Paint.Style.FILL);
                iconPaint.setColor(flashing ? 0xFF06100B : ringColor);
                canvas.drawCircle(cx, cy, 6.2f, iconPaint);
                iconPaint.setColor(Color.WHITE);
                canvas.drawCircle(cx - 2.2f, cy - 2.2f, 1.8f, iconPaint);
            }
        }
    }

    // --- Foreground Notification & Haptics ---

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "A-Camera", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
    }

    private void updateForegroundStatus() {
        String text;
        if (isMirroringActive()) text = L10n.t("notif_live");
        else if (isAirPlayRunning()) text = L10n.t("notif_waiting");
        else text = L10n.t("notif_ble_only");
        enterForeground(text);
    }

    private void enterForeground(String subtitle) {
        Intent open = new Intent(this, MainActivity.class);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) piFlags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlags);
        Notification n = new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("A-Camera")
                .setContentText(subtitle)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        startForeground(NOTIF_ID, n);
    }

    private void vibrateTick() {
        vibrate(22L, 120);
    }

    private void vibrateCapture() {
        vibrate(55L, 220);
    }

    private void vibrateError() {
        vibrate(120L, 180);
    }

    private void vibrate(long ms, int amp) {
        if (vibrator == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createOneShot(ms, amp));
            } else {
                vibrator.vibrate(ms);
            }
        } catch (Throwable ignored) {}
    }

    private void notifyUi() {
        if (shuttingDown) return;
        main.post(() -> {
            if (!shuttingDown && uiListener != null) uiListener.onStateChanged();
        });
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(idleCheckTask);
        main.removeCallbacks(countdownTick);
        removeMiniOverlay();
        removeBubble();
        if (airPlay != null) airPlay.stop();
        if (bleHid != null) bleHid.stop();
        if (videoDecoder != null) videoDecoder.releaseAsync();
        super.onDestroy();
    }
}
