package ru.acamera.watch;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-circle 466x466 AMOLED camera viewfinder & controller for Huawei Watch 3 / 4 (HarmonyOS 2-4).
 * - Live AirPlay Screen Mirroring preview of native iPhone Camera
 * - Rotary crown smooth preview zoom + bezel arc indicator
 * - Tap shutter (photo / video start-stop), hold shutter (Burst), countdown timer & intervalometer
 * - Quick drawer for Workout Floating Overlay, AirPlay Wi-Fi toggle, in-app self-update, and clean exit
 */
public final class MainActivity extends Activity {
    public static final String EXTRA_OPEN_CAMERA = "open_camera";
    private final Handler main = new Handler(Looper.getMainLooper());

    private CameraService service;
    private boolean bound = false;

    private TextureView textureView;
    private Surface surface;
    private View flashOverlay;
    private ZoomArcView zoomArcView;

    private View standbyGroup;
    private View topBar;
    private TextView rotateBtn;
    private TextView statusPill;
    private TextView powerBtn;
    private TextView standbyHint;
    private TextView countdownBig;

    // Left-edge swipe-back gesture tracking (replaces system windowSwipeToDismiss)
    private float swipeDownX = 0f;
    private float swipeDownY = 0f;
    private boolean swipeFromEdge = false;

    private View controlsBar;
    private TextView timerBtn;
    private ShutterButtonView shutterBtn;
    private TextView menuBtn;

    private View settingsDrawer;
    private TextView settingsHeader;
    private TextView rowOverlay;
    private TextView rowAirPlay;
    private TextView rowTrackpad;
    private TextView rowAutoOff;
    private TextView rowRefreshBt;
    private TextView rowLang;
    private TextView rowUpdate;
    private TextView rowBack;
    private TextView rowShutdown;
    private TextView rowInfo;

    // Process-scoped executor so an in-progress self-update survives Activity recreation/destroy
    private static final ExecutorService UPDATE_EXEC = Executors.newSingleThreadExecutor();
    private static volatile boolean updateBusy = false;
    private static volatile boolean updateFailed = false;
    private static volatile String pendingUpdateUrl = null;
    private static volatile String pendingUpdateTag = null;
    private static volatile String updateStatusText = null;
    private String appVersionLabel = "";

    private boolean hudHidden = false;
    private boolean closingApp = false;
    private boolean trackpadMode = false;
    private float userZoom = CameraService.DEFAULT_ZOOM;
    private float minZoom = 0.50f;
    private float trackpadPan = 0f; // -1=top of iPhone, 0=center, +1=bottom (camera controls)
    private long zoomArcUntil = 0L;

    // Trackpad coalescing state (~24ms BLE interval)
    private float tpLastX = 0f, tpLastY = 0f;
    private float tpDownX = 0f, tpDownY = 0f;
    private float tpAccX = 0f, tpAccY = 0f;
    private boolean tpMoved = false;
    private boolean tpDragHeld = false;
    private boolean tpFlushScheduled = false;
    private final Runnable tpLongPressTask = () -> {
        if (trackpadMode && !tpMoved && service != null) {
            tpDragHeld = true;
            service.sendMouseMove(0, 0, true);
        }
    };
    private final Runnable tpFlushTask = () -> {
        tpFlushScheduled = false;
        flushTrackpadDelta();
    };

    private final Runnable hideZoomArcTask = () -> {
        if (zoomArcView != null) zoomArcView.invalidate();
    };

    private final Runnable clearFlashTask = () -> {
        if (flashOverlay != null) flashOverlay.setVisibility(View.GONE);
    };

    private final CameraService.UiListener serviceListener = new CameraService.UiListener() {
        @Override
        public void onStateChanged() {
            refreshUi();
        }

        @Override
        public void onShutterFlash() {
            showFlash();
        }

        @Override
        public void onVideoSizeChanged(int w, int h) {
            applyVideoTransform();
        }

        @Override
        public void onServiceShutdown() {
            closingApp = true;
            finish();
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((CameraService.LocalBinder) binder).getService();
            bound = true;
            service.setUiListener(serviceListener);
            service.setActivityVisible(true);
            if (surface != null) {
                service.setActivitySurface(surface);
            }
            applyVideoTransform();
            refreshUi();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bound = false;
            service = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        L10n.init(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // 1. Live AirPlay Video Surface
        textureView = new TextureView(this);
        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                surface = new Surface(st);
                if (service != null) service.setActivitySurface(surface);
                applyVideoTransform();
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                applyVideoTransform();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                if (service != null && surface != null) service.clearActivitySurface(surface);
                if (surface != null) {
                    try { surface.release(); } catch (Throwable ignored) {}
                    surface = null;
                }
                return true;
            }

            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}
        });
        textureView.setOnTouchListener((v, e) -> {
            if (!trackpadMode || service == null) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    tpDownX = tpLastX = e.getX();
                    tpDownY = tpLastY = e.getY();
                    tpAccX = tpAccY = 0f;
                    tpMoved = false;
                    tpDragHeld = false;
                    main.postDelayed(tpLongPressTask, 420L);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float rawDx = e.getX() - tpLastX;
                    float rawDy = e.getY() - tpLastY;
                    tpLastX = e.getX();
                    tpLastY = e.getY();
                    if (!tpMoved && Math.hypot(e.getX() - tpDownX, e.getY() - tpDownY) > 12f) {
                        tpMoved = true;
                        main.removeCallbacks(tpLongPressTask);
                    }
                    // Mild acceleration for crisp targeting + fast crossing
                    float speed = (float) Math.hypot(rawDx, rawDy);
                    float gain = 1.45f + Math.min(1.6f, speed * 0.045f);
                    tpAccX += rawDx * gain;
                    tpAccY += rawDy * gain;
                    if (!tpFlushScheduled) {
                        tpFlushScheduled = true;
                        main.postDelayed(tpFlushTask, 24L);
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    main.removeCallbacks(tpLongPressTask);
                    main.removeCallbacks(tpFlushTask);
                    tpFlushScheduled = false;
                    flushTrackpadDelta();
                    if (tpDragHeld) {
                        tpDragHeld = false;
                        service.releaseMouseButton();
                    } else if (!tpMoved && e.getActionMasked() == MotionEvent.ACTION_UP) {
                        service.sendMouseClick();
                    }
                    return true;
            }
            return false;
        });
        textureView.setOnClickListener(v -> {
            if (trackpadMode) return;
            if (settingsDrawer.getVisibility() == View.VISIBLE) {
                settingsDrawer.setVisibility(View.GONE);
                return;
            }
            if (service != null && service.isMirroringActive()) {
                hudHidden = !hudHidden;
                refreshUi();
            }
        });
        root.addView(textureView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 2. White shutter flash veil
        flashOverlay = new View(this);
        flashOverlay.setBackgroundColor(Color.argb(150, 255, 255, 255));
        flashOverlay.setVisibility(View.GONE);
        root.addView(flashOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 3. Rotary crown zoom arc along watch bezel
        zoomArcView = new ZoomArcView(this);
        root.addView(zoomArcView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 4. Standby info (shown when AirPlay preview isn't active yet)
        LinearLayout standby = new LinearLayout(this);
        standby.setOrientation(LinearLayout.VERTICAL);
        standby.setGravity(Gravity.CENTER);
        standby.setPadding(44, 70, 44, 150);

        TextView brand = new TextView(this);
        brand.setText("A-Camera");
        brand.setTextColor(Color.WHITE);
        brand.setTextSize(18f);
        brand.getPaint().setFakeBoldText(true);
        brand.setGravity(Gravity.CENTER);
        standby.addView(brand);

        standbyHint = new TextView(this);
        standbyHint.setTextColor(Color.parseColor("#9DB0C4"));
        standbyHint.setTextSize(12f);
        standbyHint.setGravity(Gravity.CENTER);
        standbyHint.setPadding(0, 12, 0, 0);
        standby.addView(standbyHint);

        standbyGroup = standby;
        root.addView(standby, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 5. Top bar: [Rotate ↻] [Status Pill] [Quick Power-Off ✕]
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        rotateBtn = new TextView(this);
        rotateBtn.setText("↻");
        rotateBtn.setTextSize(15f);
        rotateBtn.getPaint().setFakeBoldText(true);
        rotateBtn.setTextColor(Color.WHITE);
        rotateBtn.setGravity(Gravity.CENTER);
        rotateBtn.setBackgroundColor(Color.argb(190, 22, 30, 42));
        LinearLayout.LayoutParams rotLp = new LinearLayout.LayoutParams(48, 48);
        rotLp.rightMargin = 6;
        rotateBtn.setLayoutParams(rotLp);
        rotateBtn.setClipToOutline(true);
        rotateBtn.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        rotateBtn.setOnClickListener(v -> {
            if (service != null) {
                service.cyclePreviewRotation();
                applyVideoTransform();
            }
        });
        top.addView(rotateBtn);

        statusPill = new TextView(this);
        statusPill.setTextSize(10.5f);
        statusPill.setSingleLine(true);
        statusPill.setTextColor(Color.WHITE);
        statusPill.setGravity(Gravity.CENTER);
        statusPill.setPadding(12, 9, 12, 9);
        statusPill.setBackgroundColor(Color.argb(180, 14, 20, 28));
        statusPill.setClipToOutline(true);
        statusPill.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 22f);
            }
        });
        statusPill.setOnClickListener(v -> {
            if (service == null || !service.isTrackpadEnabled()) return;
            if (!trackpadMode && !service.isMirroringActive()) {
                Toast.makeText(this, L10n.t("toast_need_airplay"), Toast.LENGTH_SHORT).show();
                return;
            }
            trackpadMode = !trackpadMode;
            if (!trackpadMode) {
                exitTrackpadMode();
            } else {
                hudHidden = false;
                userZoom = CameraService.DEFAULT_ZOOM;
                trackpadPan = 1.0f; // Auto-frame the very bottom of iPhone Camera controls (0.5x/1x/3x, Photo/Video, flip)
                applyVideoTransform();
            }
            refreshUi();
        });
        top.addView(statusPill);

        powerBtn = new TextView(this);
        powerBtn.setText("✕");
        powerBtn.setTextSize(15f);
        powerBtn.getPaint().setFakeBoldText(true);
        powerBtn.setTextColor(Color.parseColor("#FF7A85"));
        powerBtn.setGravity(Gravity.CENTER);
        powerBtn.setBackgroundColor(Color.argb(200, 52, 18, 24));
        LinearLayout.LayoutParams pwrLp = new LinearLayout.LayoutParams(48, 48);
        pwrLp.leftMargin = 6;
        powerBtn.setLayoutParams(pwrLp);
        powerBtn.setClipToOutline(true);
        powerBtn.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        powerBtn.setOnClickListener(v -> {
            closingApp = true;
            if (service != null) {
                service.shutdownCompletely();
            } else {
                stopService(new Intent(this, CameraService.class));
            }
            finish();
        });
        top.addView(powerBtn);

        topBar = top;
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        pillLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        pillLp.topMargin = 38;
        root.addView(top, pillLp);

        // 6. Giant center countdown overlay
        countdownBig = new TextView(this);
        countdownBig.setTextSize(64f);
        countdownBig.setTextColor(Color.parseColor("#FFB433"));
        countdownBig.getPaint().setFakeBoldText(true);
        countdownBig.setShadowLayer(12f, 0f, 0f, Color.BLACK);
        countdownBig.setGravity(Gravity.CENTER);
        countdownBig.setVisibility(View.GONE);
        FrameLayout.LayoutParams cdLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        cdLp.gravity = Gravity.CENTER;
        root.addView(countdownBig, cdLp);

        // 7. Bottom curved controls bar: [Timer]  ( SHUTTER )  [Menu]
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        barLp.bottomMargin = 32;

        timerBtn = makeCircleButton(CameraService.formatTimerLabel(0), 76, Color.argb(185, 22, 30, 42));
        timerBtn.setOnClickListener(v -> {
            if (service != null) service.cycleTimerMode();
        });
        bar.addView(timerBtn);

        shutterBtn = new ShutterButtonView(this);
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(108, 108);
        shLp.leftMargin = 20;
        shLp.rightMargin = 20;
        shutterBtn.setLayoutParams(shLp);
        shutterBtn.setOnTouchListener(new View.OnTouchListener() {
            private boolean burstStarted = false;
            private final Runnable burstTask = () -> {
                if (service != null && service.getTimerMode() == 0) {
                    burstStarted = true;
                    shutterBtn.setPressedVisual(true, true);
                    service.startBurst();
                }
            };

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        burstStarted = false;
                        shutterBtn.setPressedVisual(true, false);
                        main.postDelayed(burstTask, 420L);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        main.removeCallbacks(burstTask);
                        shutterBtn.setPressedVisual(false, false);
                        if (burstStarted) {
                            if (service != null) service.stopBurst();
                        } else if (service != null) {
                            service.onShutterPressed();
                        }
                        return true;
                }
                return false;
            }
        });
        bar.addView(shutterBtn);

        menuBtn = makeCircleButton("☰", 76, Color.argb(185, 22, 30, 42));
        menuBtn.setOnClickListener(v -> {
            if (!updateBusy && updateFailed) {
                updateFailed = false;
                updateStatusText = null;
            }
            settingsDrawer.setVisibility(View.VISIBLE);
            refreshUi();
        });
        bar.addView(menuBtn);

        controlsBar = bar;
        root.addView(bar, barLp);

        // 8. Settings & Modes Drawer
        settingsDrawer = buildSettingsDrawer();
        settingsDrawer.setVisibility(View.GONE);
        root.addView(settingsDrawer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        setContentView(root);

        try {
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            appVersionLabel = (vn != null && !vn.isEmpty()) ? ("v" + vn) : "";
        } catch (Throwable ignored) {}

        // Start & bind CameraService
        Intent svcIntent = new Intent(this, CameraService.class);
        startForegroundService(svcIntent);
        bindService(svcIntent, conn, Context.BIND_AUTO_CREATE);
    }

    private View buildSettingsDrawer() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.argb(242, 10, 14, 20));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(66, 76, 66, 94);

        settingsHeader = new TextView(this);
        settingsHeader.setText(L10n.t("settings_title"));
        settingsHeader.setTextColor(Color.WHITE);
        settingsHeader.setTextSize(16f);
        settingsHeader.getPaint().setFakeBoldText(true);
        settingsHeader.setPadding(0, 0, 0, 14);
        col.addView(settingsHeader);

        rowOverlay = makeMenuRow(col, "", "#1B2634", v -> {
            if (service != null) {
                boolean target = !service.isOverlayEnabled();
                if (!service.setOverlayEnabled(target) && target) {
                    Toast.makeText(this, L10n.t("toast_overlay_perm"), Toast.LENGTH_SHORT).show();
                }
            }
        });

        rowAirPlay = makeMenuRow(col, "", "#1B2634", v -> {
            if (service != null) service.setAirPlayEnabled(!service.isAirPlayEnabled());
        });

        rowTrackpad = makeMenuRow(col, "", "#1B2634", v -> {
            if (service != null) {
                boolean target = !service.isTrackpadEnabled();
                service.setTrackpadEnabled(target);
                if (target) {
                    Toast.makeText(this, L10n.t("toast_assistive"), Toast.LENGTH_LONG).show();
                } else if (trackpadMode) {
                    exitTrackpadMode();
                }
                refreshUi();
            }
        });

        rowAutoOff = makeMenuRow(col, "", "#1B2634", v -> {
            if (service != null) service.cycleAutoOffMinutes();
        });

        rowRefreshBt = makeMenuRow(col, L10n.t("row_bt_refresh"), "#1B2634", v -> {
            if (service != null) {
                service.refreshWatchBluetooth();
                Toast.makeText(this, L10n.t("toast_bt_refresh"), Toast.LENGTH_SHORT).show();
            }
        });

        rowLang = makeMenuRow(col, L10n.t("row_language", L10n.getCurrentLabel()), "#1B2634", v -> {
            L10n.cycleLanguage();
            if (!updateBusy && pendingUpdateUrl == null) {
                updateStatusText = null;
            }
            if (service != null) service.onLanguageChanged();
            refreshUi();
        });

        rowUpdate = makeMenuRow(col, L10n.t("upd_check"), "#1B2634", v -> onUpdateRowClicked());

        rowBack = makeMenuRow(col, L10n.t("row_back"), "#1F3B2E", v -> settingsDrawer.setVisibility(View.GONE));

        rowShutdown = makeMenuRow(col, L10n.t("row_shutdown"), "#3D1B22", v -> {
            closingApp = true;
            if (service != null) {
                service.shutdownCompletely();
            } else {
                stopService(new Intent(this, CameraService.class));
            }
            finish();
        });

        rowInfo = new TextView(this);
        rowInfo.setTextColor(Color.parseColor("#8899AA"));
        rowInfo.setTextSize(11f);
        rowInfo.setGravity(Gravity.CENTER);
        rowInfo.setPadding(0, 14, 0, 0);
        col.addView(rowInfo);

        sv.addView(col);
        return sv;
    }

    private TextView makeMenuRow(LinearLayout parent, String text, String bgHex, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(13f);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundColor(Color.parseColor(bgHex));
        tv.setPadding(16, 18, 16, 18);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 10;
        tv.setLayoutParams(lp);
        tv.setClipToOutline(true);
        tv.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 26f);
            }
        });
        tv.setOnClickListener(l);
        parent.addView(tv);
        return tv;
    }

    private TextView makeCircleButton(String label, int sizePx, int bgColor) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(15f);
        tv.getPaint().setFakeBoldText(true);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundColor(bgColor);
        tv.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        tv.setClipToOutline(true);
        tv.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        return tv;
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent ev) {
        // Rotary crown: in Trackpad mode pans smoothly along iPhone screen (bottom controls <-> center <-> top);
        // in normal mode zooms smoothly from Full Fit (minZoom) to Full Fill (MAX_ZOOM).
        if (ev.getAction() == MotionEvent.ACTION_SCROLL
                && (ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)
                || ev.isFromSource(InputDevice.SOURCE_CLASS_POINTER))) {
            float delta = -ev.getAxisValue(MotionEvent.AXIS_SCROLL);
            if (Math.abs(delta) > 0.01f && settingsDrawer.getVisibility() != View.VISIBLE) {
                if (service != null) service.touchActivity();
                if (trackpadMode) {
                    // Turning crown up (positive delta) pans up toward center/top; down pans toward bottom controls
                    trackpadPan = Math.max(-1f, Math.min(1f, trackpadPan - delta * 0.22f));
                } else {
                    float step = (CameraService.MAX_ZOOM - minZoom) * 0.08f;
                    userZoom = Math.max(minZoom, Math.min(CameraService.MAX_ZOOM, userZoom + delta * step));
                }
                zoomArcUntil = System.currentTimeMillis() + 1400L;
                applyVideoTransform();
                zoomArcView.invalidate();
                main.removeCallbacks(hideZoomArcTask);
                main.postDelayed(hideZoomArcTask, 1450L);
                return true;
            }
        }
        return super.onGenericMotionEvent(ev);
    }

    private void applyVideoTransform() {
        if (textureView == null || service == null) return;
        int vw = textureView.getWidth();
        int vh = textureView.getHeight();
        int vidW = service.getVideoWidth();
        int vidH = service.getVideoHeight();
        if (vw <= 0 || vh <= 0 || vidW <= 0 || vidH <= 0) return;
        int rot = service.getPreviewRotation();
        minZoom = CameraService.computeMinFitZoom(vw, vh, vidW, vidH, rot);
        if (userZoom < minZoom) userZoom = minZoom;
        float pan = trackpadMode ? trackpadPan : 0f;
        Matrix m = CameraService.computeZoomTransform(vw, vh, vidW, vidH, userZoom, rot, pan);
        textureView.setTransform(m);
    }

    private void showFlash() {
        main.removeCallbacks(clearFlashTask);
        flashOverlay.setVisibility(View.VISIBLE);
        main.postDelayed(clearFlashTask, 140L);
    }

    private void refreshUi() {
        if (service == null) return;

        boolean mirroring = service.isMirroringActive();
        boolean bleActive = service.isBleHidActive();
        boolean bleConn = service.isBleConnected();
        boolean bleRefreshing = service.isBleRefreshing();
        boolean apRun = service.isAirPlayRunning();
        int cd = service.getCountdownRemaining();

        // Keep AMOLED screen awake only while actively mirroring, counting down, or using cursor
        boolean keepOn = mirroring || cd > 0 || service.isIntervalRunning() || trackpadMode;
        if (keepOn) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        // Top bar (rotate button + status pill + quick power-off X)
        if (rotateBtn != null) {
            int rot = service.getPreviewRotation();
            rotateBtn.setVisibility(mirroring ? View.VISIBLE : View.GONE);
            rotateBtn.setText(rot == 0 ? "↻" : (rot + "°"));
            rotateBtn.setTextSize(rot == 0 ? 15f : 11f);
            rotateBtn.setTextColor(rot == 0 ? Color.WHITE : Color.BLACK);
            rotateBtn.setBackgroundColor(rot == 0 ? Color.argb(190, 22, 30, 42) : Color.parseColor("#2EE58C"));
        }
        String btDot = bleRefreshing ? "◌BT" : (bleActive ? "●BT" : (bleConn ? "◐BT" : "○BT"));
        String apDot = mirroring ? "●LIVE" : (apRun ? "◌AP" : "○AP");
        if (trackpadMode && (!service.isTrackpadEnabled() || !mirroring)) {
            exitTrackpadMode();
        }
        if (trackpadMode) {
            statusPill.setText(L10n.t("trackpad_pill"));
            statusPill.setTextColor(Color.BLACK);
            statusPill.setBackgroundColor(Color.parseColor("#2EE58C"));
        } else {
            String suffix = service.isTrackpadEnabled() ? " ↖" : "";
            statusPill.setText(btDot + "·" + apDot + suffix);
            statusPill.setTextColor(bleActive ? Color.WHITE : Color.parseColor("#FFD27D"));
            statusPill.setBackgroundColor(Color.argb(180, 14, 20, 28));
        }
        topBar.setVisibility(hudHidden && mirroring && !trackpadMode ? View.GONE : View.VISIBLE);

        // Standby screen
        if (mirroring) {
            standbyGroup.setVisibility(View.GONE);
        } else {
            standbyGroup.setVisibility(View.VISIBLE);
            StringBuilder sb = new StringBuilder();
            if (apRun) {
                sb.append(L10n.t("standby_airplay"));
            } else {
                sb.append(L10n.t("standby_no_wifi"));
            }
            if (bleRefreshing) sb.append(L10n.t("standby_bt_refresh"));
            else if (bleActive) sb.append(L10n.t("standby_bt_ready"));
            else sb.append(L10n.t("standby_bt_hint"));
            standbyHint.setText(sb.toString());
        }

        // Countdown
        if (cd > 0) {
            countdownBig.setText(String.valueOf(cd));
            countdownBig.setVisibility(View.VISIBLE);
        } else {
            countdownBig.setVisibility(View.GONE);
        }

        // Controls (hide bottom bar in trackpad mode so iPhone's bottom Camera UI is 100% unobstructed!)
        controlsBar.setVisibility(trackpadMode ? View.GONE : View.VISIBLE);
        timerBtn.setText(CameraService.formatTimerLabel(service.getTimerMode()));
        timerBtn.setVisibility(hudHidden && mirroring ? View.INVISIBLE : View.VISIBLE);
        menuBtn.setVisibility(hudHidden && mirroring ? View.INVISIBLE : View.VISIBLE);
        shutterBtn.setActiveTimer(cd > 0 || service.isIntervalRunning());

        // Settings rows
        if (settingsHeader != null) settingsHeader.setText(L10n.t("settings_title"));
        String onOffOv = L10n.t(service.isOverlayEnabled() ? "on" : "off");
        String onOffAp = L10n.t(service.isAirPlayEnabled() ? "on" : "off");
        String onOffTp = L10n.t(service.isTrackpadEnabled() ? "on" : "off");
        rowOverlay.setText(L10n.t("row_overlay", onOffOv));
        rowAirPlay.setText(L10n.t("row_airplay", onOffAp));
        if (rowTrackpad != null) rowTrackpad.setText(L10n.t("row_trackpad", onOffTp));
        if (rowAutoOff != null) {
            rowAutoOff.setText(L10n.t("row_auto_off", CameraService.formatAutoOffLabel(service.getAutoOffMinutes())));
        }
        rowRefreshBt.setText(bleRefreshing ? L10n.t("row_bt_refreshing") : (bleActive ? L10n.t("row_bt_ready") : L10n.t("row_bt_refresh")));
        if (rowLang != null) rowLang.setText(L10n.t("row_language", L10n.getCurrentLabel()));
        if (rowBack != null) rowBack.setText(L10n.t("row_back"));
        if (rowShutdown != null) rowShutdown.setText(L10n.t("row_shutdown"));
        if (rowUpdate != null) {
            String updText = updateStatusText != null ? updateStatusText
                    : (pendingUpdateTag != null ? L10n.t("upd_avail", pendingUpdateTag) : L10n.t("upd_check"));
            rowUpdate.setText(updText);
            String bg = updateFailed ? "#3D2428" : (pendingUpdateUrl != null ? "#14422C" : "#1B2634");
            rowUpdate.setBackgroundColor(Color.parseColor(bg));
        }
        rowInfo.setText("A-Camera " + appVersionLabel + " • " + (service.getBleDeviceName().isEmpty() ? "BLE" : service.getBleDeviceName())
                + (mirroring ? (" • " + service.getVideoWidth() + "×" + service.getVideoHeight()
                + " " + service.getVideoFps() + "fps") : "")
                + "\n" + L10n.t("shots_count", service.getShotCount()));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_OPEN_CAMERA, false)) {
            if (settingsDrawer != null) settingsDrawer.setVisibility(View.GONE);
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (!trackpadMode) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    swipeDownX = ev.getX();
                    swipeDownY = ev.getY();
                    swipeFromEdge = swipeDownX < 68f;
                    break;
                case MotionEvent.ACTION_UP:
                    if (swipeFromEdge) {
                        float dx = ev.getX() - swipeDownX;
                        float dy = Math.abs(ev.getY() - swipeDownY);
                        swipeFromEdge = false;
                        if (dx > 95f && dy < 110f) {
                            MotionEvent cancel = MotionEvent.obtain(ev);
                            cancel.setAction(MotionEvent.ACTION_CANCEL);
                            super.dispatchTouchEvent(cancel);
                            cancel.recycle();
                            handleBackNavigation();
                            return true;
                        }
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    swipeFromEdge = false;
                    break;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public void onBackPressed() {
        handleBackNavigation();
    }

    private void handleBackNavigation() {
        if (settingsDrawer != null && settingsDrawer.getVisibility() == View.VISIBLE) {
            settingsDrawer.setVisibility(View.GONE);
            refreshUi();
        } else if (trackpadMode) {
            exitTrackpadMode();
            refreshUi();
        } else {
            moveTaskToBack(true);
        }
    }

    private void exitTrackpadMode() {
        trackpadMode = false;
        tpDragHeld = false;
        tpFlushScheduled = false;
        main.removeCallbacks(tpLongPressTask);
        main.removeCallbacks(tpFlushTask);
        tpAccX = tpAccY = 0f;
        trackpadPan = 0f;
        userZoom = CameraService.DEFAULT_ZOOM;
        applyVideoTransform();
        if (service != null) service.releaseMouseButton();
    }

    private void flushTrackpadDelta() {
        if (service == null) return;
        int vx = Math.round(tpAccX);
        int vy = Math.round(tpAccY);
        if (vx == 0 && vy == 0) return;
        tpAccX -= vx;
        tpAccY -= vy;
        // Map watch-screen movement back to iPhone frame coordinates respecting current preview rotation
        int rot = service.getPreviewRotation();
        int dx, dy;
        if (rot == 90) {
            dx = vy;
            dy = -vx;
        } else if (rot == 180) {
            dx = -vx;
            dy = -vy;
        } else if (rot == 270) {
            dx = -vy;
            dy = vx;
        } else {
            dx = vx;
            dy = vy;
        }
        service.sendMouseMove(dx, dy, tpDragHeld);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (service != null) {
            service.setActivityVisible(true);
            if (surface != null) service.setActivitySurface(surface);
            applyVideoTransform();
            refreshUi();
        }
    }

    @Override
    protected void onPause() {
        if (trackpadMode) exitTrackpadMode();
        if (!closingApp && service != null) {
            service.setActivityVisible(false);
        }
        super.onPause();
    }

    private void onUpdateRowClicked() {
        if (updateBusy) return;
        updateBusy = true;
        updateFailed = false;
        final String urlToInstall = pendingUpdateUrl;
        if (urlToInstall != null) {
            updateStatusText = L10n.t("upd_prep");
            refreshUi();
            UPDATE_EXEC.execute(() -> {
                try {
                    UpdateManager.downloadVerifyAndInstall(getApplicationContext(), urlToInstall, msg ->
                            main.post(() -> {
                                updateStatusText = msg;
                                refreshUi();
                            }));
                } catch (Throwable t) {
                    android.util.Log.e("ACam.Update", "Self-update failed", t);
                    main.post(() -> {
                        updateFailed = true;
                        updateStatusText = L10n.t("upd_retry_err");
                        refreshUi();
                    });
                } finally {
                    updateBusy = false;
                }
            });
            return;
        }
        updateStatusText = L10n.t("upd_checking");
        refreshUi();
        UPDATE_EXEC.execute(() -> {
            try {
                UpdateManager.CheckResult res = UpdateManager.checkLatest(getApplicationContext());
                    main.post(() -> {
                        updateBusy = false;
                        if (res.updateAvailable) {
                            pendingUpdateUrl = res.apkUrl;
                            pendingUpdateTag = res.latestTag;
                            updateStatusText = null;
                        } else {
                            updateStatusText = null;
                            Toast.makeText(MainActivity.this, L10n.t("upd_latest", res.currentVersion), Toast.LENGTH_SHORT).show();
                        }
                        refreshUi();
                    });
                } catch (Throwable t) {
                    android.util.Log.e("ACam.Update", "Check failed", t);
                    main.post(() -> {
                        updateBusy = false;
                        updateFailed = true;
                        updateStatusText = L10n.t("upd_net_err");
                        refreshUi();
                    });
                }
            });
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(hideZoomArcTask);
        main.removeCallbacks(clearFlashTask);
        if (bound) {
            if (service != null) {
                service.setUiListener(null);
                if (surface != null) service.clearActivitySurface(surface);
            }
            unbindService(conn);
            bound = false;
        }
        super.onDestroy();
    }

    /** Crisp white Apple-Watch-style shutter ring. */
    private static final class ShutterButtonView extends View {
        private final Paint outer = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint inner = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean pressed = false;
        private boolean burst = false;
        private boolean timerActive = false;

        ShutterButtonView(Context c) {
            super(c);
            outer.setStyle(Paint.Style.STROKE);
            outer.setStrokeWidth(6f);
            outer.setColor(Color.WHITE);
            inner.setStyle(Paint.Style.FILL);
        }

        void setPressedVisual(boolean p, boolean b) {
            pressed = p;
            burst = b;
            invalidate();
        }

        void setActiveTimer(boolean active) {
            if (timerActive != active) {
                timerActive = active;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = Math.min(cx, cy) - 5f;

            // Subtle dark backdrop so button stays legible on bright scenes
            inner.setColor(Color.argb(120, 0, 0, 0));
            canvas.drawCircle(cx, cy, r + 2f, inner);

            outer.setColor(timerActive ? Color.parseColor("#FFB433") : Color.WHITE);
            canvas.drawCircle(cx, cy, r, outer);

            if (timerActive) {
                // Stop square inside ring
                inner.setColor(Color.parseColor("#FF4D5A"));
                float s = r * 0.38f;
                canvas.drawRoundRect(cx - s, cy - s, cx + s, cy + s, 8f, 8f, inner);
            } else {
                inner.setColor(burst ? Color.parseColor("#FF4D5A") : Color.WHITE);
                float ir = pressed ? (r - 15f) : (r - 10f);
                canvas.drawCircle(cx, cy, ir, inner);
            }
        }
    }

    /** Bezel zoom arc + numeric badge while turning rotary crown. */
    private final class ZoomArcView extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();

        ZoomArcView(Context c) {
            super(c);
            track.setStyle(Paint.Style.STROKE);
            track.setStrokeWidth(7f);
            track.setStrokeCap(Paint.Cap.ROUND);
            track.setColor(Color.argb(110, 255, 255, 255));

            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(7f);
            fill.setStrokeCap(Paint.Cap.ROUND);
            fill.setColor(Color.parseColor("#2EE58C"));

            label.setColor(Color.WHITE);
            label.setTextSize(28f);
            label.setTextAlign(Paint.Align.CENTER);
            label.setFakeBoldText(true);
            label.setShadowLayer(6f, 0f, 0f, Color.BLACK);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (System.currentTimeMillis() > zoomArcUntil) return;
            float pad = 12f;
            oval.set(pad, pad, getWidth() - pad, getHeight() - pad);
            if (trackpadMode) {
                // Show vertical pan indicator along right bezel (-1=top -> 0=center -> +1=bottom)
                float frac = (trackpadPan + 1f) * 0.5f;
                canvas.drawArc(oval, -35f, 70f, false, track);
                canvas.drawArc(oval, -35f + Math.max(0f, 56f * frac), 14f, false, fill);
            } else {
                float span = Math.max(0.05f, CameraService.MAX_ZOOM - minZoom);
                float frac = Math.max(0f, Math.min(1f, (userZoom - minZoom) / span));
                canvas.drawArc(oval, -35f, 70f, false, track);
                canvas.drawArc(oval, -35f, 70f * frac, false, fill);
                String text = frac <= 0.02f ? L10n.t("zoom_fit")
                        : (frac >= 0.98f ? L10n.t("zoom_fill") : String.format(java.util.Locale.US, "%.2f×", userZoom));
                canvas.drawText(text, getWidth() * 0.5f, 118f, label);
            }
        }
    }
}
