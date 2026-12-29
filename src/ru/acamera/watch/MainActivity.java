package ru.acamera.watch;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A-Camera v2.0 ("Optical Halo") for Huawei Watch 3 / 4 (HarmonyOS 2-4, 466x466 AMOLED):
 * - Live AirPlay viewfinder with soft gradient scrims, optional 3x3 grid + corner reticles,
 *   optical tick-mark crown zoom arc, unified frosted curved bottom dock & full-bezel countdown ring
 * - Giant blind tactile shutter Standby screen (instant Bluetooth shooting without AirPlay)
 * - Clean BLE HID Cursor / Trackpad mode with zero bottom UI obstruction
 * - CurvedScrollView Settings drawer with vector glyphs, status pills, Max Brightness boost & self-updater
 */
public final class MainActivity extends Activity {
    public static final String EXTRA_OPEN_CAMERA = "open_camera";
    private final Handler main = new Handler(Looper.getMainLooper());

    private CameraService service;
    private boolean bound = false;

    // Live viewfinder & bezel layers
    private TextureView textureView;
    private Surface surface;
    private CameraUi.ScrimView topScrim;
    private CameraUi.ScrimView bottomScrim;
    private View flashOverlay;
    private CameraUi.BezelOverlayView bezelOverlay;

    // Standby layer (Concept C giant blind shutter + Concept A radial aura)
    private CameraUi.AuraFrameLayout standbyGroup;
    private TextView standbyTopPill;
    private CameraUi.ShutterButtonView standbyShutterBtn;
    private TextView standbySubHint;
    private TextView standbyTimerBtn;

    // Live top bar: [Rotate] [Status / Timer / Cursor Pill] [Close X]
    private View topBar;
    private FrameLayout rotateBtnBox;
    private CameraUi.GlyphView rotateGlyph;
    private TextView rotateAngleText;
    private LinearLayout statusPillBox;
    private CameraUi.GlyphView statusCursorGlyph;
    private TextView statusPillText;
    private FrameLayout powerBtnBox;

    // Live bottom unified frosted dock: [Timer] ( Shutter ) [Menu]
    private LinearLayout controlsDock;
    private TextView timerBtn;
    private CameraUi.ShutterButtonView shutterBtn;
    private FrameLayout menuBtnBox;

    // Curved Settings drawer
    private CameraUi.CurvedScrollView settingsDrawer;
    private TextView settingsHeader;
    private CameraUi.SettingRow rowOverlay;
    private CameraUi.SettingRow rowAirPlay;
    private CameraUi.SettingRow rowTrackpad;
    private CameraUi.SettingRow rowBrightness;
    private CameraUi.SettingRow rowAutoOff;
    private CameraUi.SettingRow rowRefreshBt;
    private CameraUi.SettingRow rowLang;
    private CameraUi.SettingRow rowUpdate;
    private CameraUi.SettingRow rowBack;
    private CameraUi.SettingRow rowShutdown;
    private TextView rowInfo;

    // Left-edge swipe-back gesture tracking
    private float swipeDownX = 0f;
    private float swipeDownY = 0f;
    private boolean swipeFromEdge = false;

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
    private boolean activeBurst = false;
    private CameraUi.ShutterButtonView activeBurstTarget = null;
    private final Runnable activeBurstTask = () -> {
        if (service != null && service.getTimerMode() == 0 && activeBurstTarget != null) {
            activeBurst = true;
            activeBurstTarget.setPressedVisual(true, true);
            service.startBurst();
        }
    };
    private float userZoom = CameraService.DEFAULT_ZOOM;
    private float minZoom = 0.50f;
    private float trackpadPan = 0f; // -1=top of iPhone, 0=center, +1=bottom (camera controls)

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
        if (bezelOverlay != null) bezelOverlay.clearZoomArc();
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
        root.setBackgroundColor(CameraUi.BG_AMOLED);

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

        // 2. Soft gradient scrims for effortless Live HUD legibility
        topScrim = new CameraUi.ScrimView(this, true);
        FrameLayout.LayoutParams tsLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, 108);
        tsLp.gravity = Gravity.TOP;
        root.addView(topScrim, tsLp);

        bottomScrim = new CameraUi.ScrimView(this, false);
        FrameLayout.LayoutParams bsLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, 140);
        bsLp.gravity = Gravity.BOTTOM;
        root.addView(bottomScrim, bsLp);

        // 3. White shutter flash veil
        flashOverlay = new View(this);
        flashOverlay.setBackgroundColor(0x96FFFFFF);
        flashOverlay.setVisibility(View.GONE);
        root.addView(flashOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 4. Standby Screen (Concept C giant blind tactile shutter + Concept A radial aura)
        standbyGroup = buildStandbyView();
        root.addView(standbyGroup, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 5. Full-bezel overlay (3x3 grid + corner reticles + 360deg countdown ring + zoom ticks + cursor rim)
        bezelOverlay = new CameraUi.BezelOverlayView(this);
        root.addView(bezelOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 6. Live Top Bar: [Rotate] [Status / Countdown / Cursor Pill] [Close X]
        topBar = buildLiveTopBar();
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        topLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        topLp.topMargin = 46;
        root.addView(topBar, topLp);

        // 7. Live Bottom Unified Frosted Dock: [Timer]  ( Shutter )  [Menu]
        // (Completely hidden in Trackpad mode — ZERO bottom text/elements!)
        controlsDock = buildLiveBottomDock();
        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        dockLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        dockLp.bottomMargin = 22;
        root.addView(controlsDock, dockLp);

        // 8. Curved Settings Drawer (W-Music v2 CurvedScrollView + vector glyphs + pill toggles)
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

    private CameraUi.AuraFrameLayout buildStandbyView() {
        CameraUi.AuraFrameLayout aura = new CameraUi.AuraFrameLayout(this, CameraUi.AURA_EMERALD, 0.24f);

        // Top compact frosted status pill (tap to toggle AirPlay preview right from Standby!)
        standbyTopPill = new TextView(this);
        standbyTopPill.setTextColor(Color.WHITE);
        standbyTopPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        standbyTopPill.getPaint().setFakeBoldText(true);
        standbyTopPill.setSingleLine(true);
        standbyTopPill.setEllipsize(android.text.TextUtils.TruncateAt.END);
        standbyTopPill.setMaxWidth(248);
        standbyTopPill.setGravity(Gravity.CENTER);
        standbyTopPill.setPadding(14, 7, 14, 7);
        standbyTopPill.setBackground(CameraUi.roundBg(CameraUi.GLASS_FILL, CameraUi.GLASS_STROKE, 1, 99f));
        standbyTopPill.setOnClickListener(v -> {
            if (service != null && service.getCountdownRemaining() == 0) {
                service.setAirPlayEnabled(!service.isAirPlayEnabled());
            }
        });
        CameraUi.attachSpringTap(standbyTopPill);
        FrameLayout.LayoutParams tpLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        tpLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        tpLp.topMargin = 44;
        aura.addView(standbyTopPill, tpLp);

        // Giant centered blind tactile shutter (Concept C!)
        standbyShutterBtn = new CameraUi.ShutterButtonView(this, true);
        standbyShutterBtn.setCenterLabel(L10n.t("standby_shoot"));
        attachShutterGesture(standbyShutterBtn);
        FrameLayout.LayoutParams shLp = new FrameLayout.LayoutParams(174, 174);
        shLp.gravity = Gravity.CENTER;
        shLp.bottomMargin = 18;
        aura.addView(standbyShutterBtn, shLp);

        // Compact secondary hint right under the giant shutter
        standbySubHint = new TextView(this);
        standbySubHint.setTextColor(0xFF96AABB);
        standbySubHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        standbySubHint.setSingleLine(true);
        standbySubHint.setEllipsize(android.text.TextUtils.TruncateAt.END);
        standbySubHint.setMaxWidth(340);
        standbySubHint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams shHintLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        shHintLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        shHintLp.bottomMargin = 104;
        aura.addView(standbySubHint, shHintLp);

        // Bottom frosted glass pill dock: [Timer] | [Menu] | [Close X]
        LinearLayout sDock = new LinearLayout(this);
        sDock.setOrientation(LinearLayout.HORIZONTAL);
        sDock.setGravity(Gravity.CENTER_VERTICAL);
        sDock.setPadding(10, 6, 10, 6);
        sDock.setBackground(CameraUi.roundBg(CameraUi.GLASS_FILL, CameraUi.GLASS_STROKE, 1, 99f));

        standbyTimerBtn = new TextView(this);
        standbyTimerBtn.setText(CameraService.formatTimerLabel(0));
        standbyTimerBtn.setTextColor(Color.WHITE);
        standbyTimerBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        standbyTimerBtn.getPaint().setFakeBoldText(true);
        standbyTimerBtn.setGravity(Gravity.CENTER);
        standbyTimerBtn.setLayoutParams(new LinearLayout.LayoutParams(58, 46));
        standbyTimerBtn.setOnClickListener(v -> {
            if (service != null) service.cycleTimerMode();
        });
        CameraUi.attachSpringTap(standbyTimerBtn);
        sDock.addView(standbyTimerBtn);

        sDock.addView(makeDockDivider());

        FrameLayout sMenuBtn = CameraUi.makeGlassIconButton(
                this, CameraUi.Glyph.MENU, 46, 0x00000000, 0, Color.WHITE, v -> openSettings());
        sDock.addView(sMenuBtn);

        sDock.addView(makeDockDivider());

        FrameLayout sCloseBtn = CameraUi.makeGlassIconButton(
                this, CameraUi.Glyph.CLOSE, 46, 0x00000000, 0, 0xFFFF7A85, v -> shutdownAndClose());
        sDock.addView(sCloseBtn);

        FrameLayout.LayoutParams sdLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        sdLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        sdLp.bottomMargin = 34;
        aura.addView(sDock, sdLp);

        return aura;
    }

    private View makeDockDivider() {
        View v = new View(this);
        v.setBackgroundColor(0x28FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(1, 22);
        lp.leftMargin = 6;
        lp.rightMargin = 6;
        v.setLayoutParams(lp);
        return v;
    }

    private View buildLiveTopBar() {
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        // Rotate button: vector ROTATE glyph at 0°, emerald angle badge at 90/180/270°
        rotateBtnBox = new FrameLayout(this);
        rotateBtnBox.setBackground(CameraUi.roundBg(CameraUi.GLASS_FILL, CameraUi.GLASS_STROKE, 1, 22f));
        LinearLayout.LayoutParams rotLp = new LinearLayout.LayoutParams(44, 44);
        rotLp.rightMargin = 6;
        rotateBtnBox.setLayoutParams(rotLp);

        rotateGlyph = new CameraUi.GlyphView(this, CameraUi.Glyph.ROTATE, Color.WHITE, 3.0f);
        FrameLayout.LayoutParams rgLp = new FrameLayout.LayoutParams(26, 26);
        rgLp.gravity = Gravity.CENTER;
        rotateBtnBox.addView(rotateGlyph, rgLp);

        rotateAngleText = new TextView(this);
        rotateAngleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        rotateAngleText.getPaint().setFakeBoldText(true);
        rotateAngleText.setTextColor(0xFF06100B);
        rotateAngleText.setGravity(Gravity.CENTER);
        rotateAngleText.setVisibility(View.GONE);
        rotateBtnBox.addView(rotateAngleText, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        rotateBtnBox.setOnClickListener(v -> {
            if (service != null) {
                service.cyclePreviewRotation();
                applyVideoTransform();
            }
        });
        CameraUi.attachSpringTap(rotateBtnBox);
        top.addView(rotateBtnBox);

        // Center frosted status / countdown / cursor pill
        statusPillBox = new LinearLayout(this);
        statusPillBox.setOrientation(LinearLayout.HORIZONTAL);
        statusPillBox.setGravity(Gravity.CENTER_VERTICAL);
        statusPillBox.setPadding(11, 8, 11, 8);
        statusPillBox.setBackground(CameraUi.roundBg(CameraUi.GLASS_FILL, CameraUi.GLASS_STROKE, 1, 99f));

        statusCursorGlyph = new CameraUi.GlyphView(this, CameraUi.Glyph.CURSOR, Color.WHITE, 2.5f);
        LinearLayout.LayoutParams scgLp = new LinearLayout.LayoutParams(15, 15);
        scgLp.rightMargin = 4;
        statusCursorGlyph.setVisibility(View.GONE);
        statusPillBox.addView(statusCursorGlyph, scgLp);

        statusPillText = new TextView(this);
        statusPillText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        statusPillText.getPaint().setFakeBoldText(true);
        statusPillText.setSingleLine(true);
        statusPillText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusPillText.setMaxWidth(134);
        statusPillText.setTextColor(Color.WHITE);
        statusPillBox.addView(statusPillText);

        statusPillBox.setOnClickListener(v -> {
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
                trackpadPan = 1.0f; // Auto-frame the very bottom of iPhone Camera controls
                applyVideoTransform();
                if (!service.isBleMouseSubscribed()) {
                    service.refreshWatchBluetooth();
                    Toast.makeText(this, L10n.t("toast_cursor_bt_hint"), Toast.LENGTH_LONG).show();
                }
            }
            refreshUi();
        });
        CameraUi.attachSpringTap(statusPillBox);
        top.addView(statusPillBox);

        // Quick power-off X button (zero overlay flicker)
        powerBtnBox = CameraUi.makeGlassIconButton(
                this, CameraUi.Glyph.CLOSE, 44, CameraUi.GLASS_DANGER, CameraUi.GLASS_DANGER_STROKE,
                0xFFFF7A85, v -> shutdownAndClose());
        ((LinearLayout.LayoutParams) powerBtnBox.getLayoutParams()).leftMargin = 6;
        top.addView(powerBtnBox);

        return top;
    }

    private LinearLayout buildLiveBottomDock() {
        // Unified frosted glass pill dock (Concept C + M-Wallet v3 vibe)
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER_VERTICAL);
        dock.setPadding(12, 7, 12, 7);
        dock.setBackground(CameraUi.roundBg(CameraUi.GLASS_FILL, CameraUi.GLASS_STROKE, 1, 99f));

        timerBtn = new TextView(this);
        timerBtn.setText(CameraService.formatTimerLabel(0));
        timerBtn.setTextColor(Color.WHITE);
        timerBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        timerBtn.getPaint().setFakeBoldText(true);
        timerBtn.setGravity(Gravity.CENTER);
        timerBtn.setBackground(CameraUi.roundBg(0x18FFFFFF, 0x22FFFFFF, 1, 30f));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(60, 60);
        timerBtn.setLayoutParams(tLp);
        timerBtn.setOnClickListener(v -> {
            if (service != null) service.cycleTimerMode();
        });
        CameraUi.attachSpringTap(timerBtn);
        dock.addView(timerBtn);

        shutterBtn = new CameraUi.ShutterButtonView(this, false);
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(92, 92);
        shLp.leftMargin = 14;
        shLp.rightMargin = 14;
        shutterBtn.setLayoutParams(shLp);
        attachShutterGesture(shutterBtn);
        dock.addView(shutterBtn);

        menuBtnBox = CameraUi.makeGlassIconButton(
                this, CameraUi.Glyph.MENU, 60, 0x18FFFFFF, 0x22FFFFFF, Color.WHITE, v -> openSettings());
        dock.addView(menuBtnBox);

        return dock;
    }

    private void attachShutterGesture(CameraUi.ShutterButtonView target) {
        target.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    cancelActiveBurst(false);
                    activeBurstTarget = target;
                    target.setPressedVisual(true, false);
                    v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(75).start();
                    main.postDelayed(activeBurstTask, 420L);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    boolean wasBurst = activeBurst;
                    cancelActiveBurst(true);
                    target.setPressedVisual(false, false);
                    v.animate().scaleX(1f).scaleY(1f).setDuration(125).start();
                    if (!wasBurst && e.getActionMasked() == MotionEvent.ACTION_UP && service != null) {
                        service.onShutterPressed();
                    }
                    return true;
            }
            return false;
        });
    }

    private void cancelActiveBurst(boolean stopIfRunning) {
        main.removeCallbacks(activeBurstTask);
        if (activeBurstTarget != null) {
            activeBurstTarget.setPressedVisual(false, false);
            activeBurstTarget.animate().scaleX(1f).scaleY(1f).setDuration(80).start();
            activeBurstTarget = null;
        }
        if (activeBurst) {
            activeBurst = false;
            if (stopIfRunning && service != null) {
                service.stopBurst();
            }
        }
    }

    private CameraUi.CurvedScrollView buildSettingsDrawer() {
        CameraUi.CurvedScrollView sv = new CameraUi.CurvedScrollView(this, CameraUi.AURA_EMERALD);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(54, 62, 54, 96);

        settingsHeader = new TextView(this);
        settingsHeader.setText(L10n.t("settings_title"));
        settingsHeader.setTextColor(Color.WHITE);
        settingsHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        settingsHeader.getPaint().setFakeBoldText(true);
        settingsHeader.setGravity(Gravity.CENTER);
        settingsHeader.setPadding(0, 0, 0, 12);
        LinearLayout.LayoutParams hdrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hdrLp.gravity = Gravity.CENTER_HORIZONTAL;
        col.addView(settingsHeader, hdrLp);

        rowOverlay = new CameraUi.SettingRow(this, CameraUi.Glyph.OVERLAY, CameraUi.ACCENT_EMERALD,
                L10n.t("row_overlay_label"), v -> {
            if (service != null) {
                boolean target = !service.isOverlayEnabled();
                if (!service.setOverlayEnabled(target) && target) {
                    Toast.makeText(this, L10n.t("toast_overlay_perm"), Toast.LENGTH_SHORT).show();
                }
            }
        });
        col.addView(rowOverlay);

        rowAirPlay = new CameraUi.SettingRow(this, CameraUi.Glyph.AIRPLAY, CameraUi.ACCENT_EMERALD,
                L10n.t("row_airplay_label"), v -> {
            if (service != null) service.setAirPlayEnabled(!service.isAirPlayEnabled());
        });
        col.addView(rowAirPlay);

        rowTrackpad = new CameraUi.SettingRow(this, CameraUi.Glyph.CURSOR, CameraUi.ACCENT_EMERALD,
                L10n.t("row_trackpad_label"), v -> {
            if (service != null) {
                boolean target = !service.isTrackpadEnabled();
                service.setTrackpadEnabled(target);
                if (target) {
                    if (!service.isBleMouseSubscribed()) {
                        service.refreshWatchBluetooth();
                        Toast.makeText(this, L10n.t("toast_cursor_bt_hint"), Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(this, L10n.t("toast_assistive"), Toast.LENGTH_LONG).show();
                    }
                } else if (trackpadMode) {
                    exitTrackpadMode();
                }
                refreshUi();
            }
        });
        col.addView(rowTrackpad);

        rowBrightness = new CameraUi.SettingRow(this, CameraUi.Glyph.SUN, CameraUi.ACCENT_AMBER,
                L10n.t("row_bright_label"), v -> {
            if (service != null) service.setMaxBrightnessEnabled(!service.isMaxBrightnessEnabled());
        });
        col.addView(rowBrightness);

        rowAutoOff = new CameraUi.SettingRow(this, CameraUi.Glyph.CLOCK, CameraUi.ACCENT_SAPPHIRE,
                L10n.t("row_auto_off_label"), v -> {
            if (service != null) service.cycleAutoOffMinutes();
        });
        col.addView(rowAutoOff);

        rowRefreshBt = new CameraUi.SettingRow(this, CameraUi.Glyph.BLUETOOTH, CameraUi.ACCENT_SAPPHIRE,
                L10n.t("row_bt_label"), v -> {
            if (service != null) {
                service.refreshWatchBluetooth();
                Toast.makeText(this, L10n.t("toast_bt_refresh"), Toast.LENGTH_SHORT).show();
            }
        });
        col.addView(rowRefreshBt);

        rowLang = new CameraUi.SettingRow(this, CameraUi.Glyph.GLOBE, 0xFFD0DCE8,
                L10n.t("row_lang_label"), v -> {
            L10n.cycleLanguage();
            if (!updateBusy && pendingUpdateUrl == null) {
                updateStatusText = null;
            }
            if (service != null) service.onLanguageChanged();
            refreshUi();
        });
        col.addView(rowLang);

        rowUpdate = new CameraUi.SettingRow(this, CameraUi.Glyph.UPDATE, CameraUi.ACCENT_EMERALD,
                L10n.t("upd_check"), v -> onUpdateRowClicked());
        col.addView(rowUpdate);

        rowBack = new CameraUi.SettingRow(this, CameraUi.Glyph.BACK, CameraUi.ACCENT_EMERALD,
                L10n.t("row_back"), v -> {
            settingsDrawer.setVisibility(View.GONE);
            refreshUi();
        });
        rowBack.setRowTint(0x282EE58C, 0x522EE58C, CameraUi.ACCENT_EMERALD);
        col.addView(rowBack);

        rowShutdown = new CameraUi.SettingRow(this, CameraUi.Glyph.POWER, 0xFFFF7A85,
                L10n.t("row_shutdown"), v -> shutdownAndClose());
        rowShutdown.setRowTint(0x38FF4D5A, 0x55FF6B78, 0xFFFF7A85);
        col.addView(rowShutdown);

        rowInfo = new TextView(this);
        rowInfo.setTextColor(0xFF8395A7);
        rowInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        rowInfo.setGravity(Gravity.CENTER);
        rowInfo.setPadding(0, 14, 0, 0);
        col.addView(rowInfo);

        sv.addView(col);
        return sv;
    }

    private void openSettings() {
        if (!updateBusy && updateFailed) {
            updateFailed = false;
            updateStatusText = null;
        }
        settingsDrawer.setVisibility(View.VISIBLE);
        refreshUi();
        settingsDrawer.post(settingsDrawer::applyCurvedScale);
    }

    private void shutdownAndClose() {
        closingApp = true;
        if (service != null) {
            service.shutdownCompletely();
        } else {
            stopService(new Intent(this, CameraService.class));
        }
        finish();
    }

    private void applyScreenBrightness(boolean maxBright) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        float desired = maxBright ? 1.0f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        if (Math.abs(lp.screenBrightness - desired) > 0.01f) {
            lp.screenBrightness = desired;
            getWindow().setAttributes(lp);
        }
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_SCROLL
                && (ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)
                || ev.isFromSource(InputDevice.SOURCE_CLASS_POINTER))) {
            float delta = -ev.getAxisValue(MotionEvent.AXIS_SCROLL);
            if (Math.abs(delta) > 0.01f) {
                if (service != null) service.touchActivity();
                // Allow rotary scrolling inside Curved Settings drawer
                if (settingsDrawer.getVisibility() == View.VISIBLE) {
                    settingsDrawer.smoothScrollBy(0, Math.round(-delta * 96f));
                    return true;
                }
                if (service == null || !service.isMirroringActive()) {
                    return true;
                }
                long until = SystemClock.uptimeMillis() + 1400L;
                if (trackpadMode) {
                    trackpadPan = Math.max(-1f, Math.min(1f, trackpadPan - delta * 0.22f));
                    bezelOverlay.showPanArc((trackpadPan + 1f) * 0.5f, until);
                } else {
                    float step = (CameraService.MAX_ZOOM - minZoom) * 0.08f;
                    userZoom = Math.max(minZoom, Math.min(CameraService.MAX_ZOOM, userZoom + delta * step));
                    float span = Math.max(0.05f, CameraService.MAX_ZOOM - minZoom);
                    float frac = Math.max(0f, Math.min(1f, (userZoom - minZoom) / span));
                    String text = frac <= 0.02f ? L10n.t("zoom_fit")
                            : (frac >= 0.98f ? L10n.t("zoom_fill")
                            : String.format(java.util.Locale.US, "%.2f×", userZoom));
                    bezelOverlay.showZoomArc(frac, text, until);
                }
                applyVideoTransform();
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
        main.postDelayed(clearFlashTask, 135L);
    }

    private void refreshUi() {
        if (service == null) return;

        boolean mirroring = service.isMirroringActive();
        boolean bleActive = service.isBleHidActive();
        boolean bleConn = service.isBleConnected();
        boolean bleRefreshing = service.isBleRefreshing();
        boolean apRun = service.isAirPlayRunning();
        int cd = service.getCountdownRemaining();
        boolean timerRunning = cd > 0 || service.isIntervalRunning();
        boolean settingsOpen = settingsDrawer.getVisibility() == View.VISIBLE;

        if (trackpadMode && (!service.isTrackpadEnabled() || !mirroring)) {
            exitTrackpadMode();
        }

        // Keep screen awake during AirPlay listening/mirroring, countdown, or trackpad;
        // let idle Standby (AirPlay OFF) sleep normally to protect AMOLED & battery.
        boolean keepOn = mirroring || apRun || timerRunning || trackpadMode;
        if (keepOn) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        // Optional Max Brightness boost for bright sunlight shooting
        applyScreenBrightness(service.isMaxBrightnessEnabled());

        // Full-bezel overlay: 360deg countdown ring + zoom ticks + cursor perimeter
        bezelOverlay.setTrackpadMode(mirroring && trackpadMode && !settingsOpen);
        bezelOverlay.setCountdownState(
                settingsOpen ? 0 : service.getCountdownTotalSec(),
                settingsOpen ? 0L : service.getCountdownEndUptimeMs());

        String timerLabel = CameraService.formatTimerLabel(service.getTimerMode());

        // Mode split: Standby (giant blind tactile shutter) vs Live Viewfinder
        if (!mirroring) {
            hudHidden = false;
            standbyGroup.setVisibility(View.VISIBLE);
            topBar.setVisibility(View.GONE);
            controlsDock.setVisibility(View.GONE);
            topScrim.setVisibility(View.GONE);
            bottomScrim.setVisibility(View.GONE);

            standbyGroup.setAuraColor(timerRunning ? CameraUi.AURA_AMBER
                    : (bleActive ? CameraUi.AURA_EMERALD : CameraUi.AURA_AMBER));

            if (cd > 0) {
                standbyTopPill.setText("⏱ " + cd + L10n.t("sec_unit"));
                standbyTopPill.setTextColor(0xFF0A0800);
                standbyTopPill.setBackground(CameraUi.roundBg(CameraUi.ACCENT_AMBER, 0, 0, 99f));
            } else {
                String topText = bleRefreshing ? L10n.t("standby_bt_refresh")
                        : (apRun ? L10n.t("standby_bt_wait_ap") : L10n.t("standby_no_wifi"));
                standbyTopPill.setText((bleActive ? "● " : "○ ") + topText);
                standbyTopPill.setTextColor(bleActive ? Color.WHITE : 0xFFFFD27D);
                standbyTopPill.setBackground(CameraUi.roundBg(CameraUi.GLASS_FILL, CameraUi.GLASS_STROKE, 1, 99f));
            }

            standbyShutterBtn.setAccentColor(bleActive ? CameraUi.ACCENT_EMERALD : CameraUi.ACCENT_AMBER);
            standbyShutterBtn.setCenterLabel(L10n.t("standby_shoot"));
            standbyShutterBtn.setActiveTimer(timerRunning);

            if (bleRefreshing) {
                standbySubHint.setText("");
                standbySubHint.setVisibility(View.GONE);
            } else if (!bleActive) {
                standbySubHint.setText(L10n.t("standby_bt_hint"));
                standbySubHint.setVisibility(View.VISIBLE);
            } else if (apRun) {
                standbySubHint.setText(L10n.t("standby_airplay_sub"));
                standbySubHint.setVisibility(View.VISIBLE);
            } else {
                standbySubHint.setText(L10n.t("standby_ap_tap_hint"));
                standbySubHint.setVisibility(View.VISIBLE);
            }

            standbyTimerBtn.setText(timerLabel);
            standbyTimerBtn.setTextColor(service.getTimerMode() != 0 ? CameraUi.ACCENT_AMBER : Color.WHITE);
        } else {
            standbyGroup.setVisibility(View.GONE);

            boolean showTop = !hudHidden || trackpadMode || cd > 0;
            topBar.setVisibility(showTop ? View.VISIBLE : View.GONE);
            topScrim.setVisibility(showTop ? View.VISIBLE : View.GONE);

            // Rotate button
            int rot = service.getPreviewRotation();
            rotateBtnBox.setVisibility(View.VISIBLE);
            if (rot == 0) {
                rotateGlyph.setVisibility(View.VISIBLE);
                rotateAngleText.setVisibility(View.GONE);
                rotateBtnBox.setBackground(CameraUi.roundBg(CameraUi.GLASS_FILL, CameraUi.GLASS_STROKE, 1, 23f));
            } else {
                rotateGlyph.setVisibility(View.GONE);
                rotateAngleText.setVisibility(View.VISIBLE);
                rotateAngleText.setText(rot + "°");
                rotateBtnBox.setBackground(CameraUi.roundBg(CameraUi.ACCENT_EMERALD, 0, 0, 23f));
            }

            // Status / Timer / Cursor pill
            if (trackpadMode) {
                statusCursorGlyph.setVisibility(View.VISIBLE);
                statusCursorGlyph.setColor(0xFF06100B);
                statusPillText.setText(L10n.t("trackpad_pill"));
                statusPillText.setTextColor(0xFF06100B);
                statusPillBox.setBackground(CameraUi.roundBg(CameraUi.ACCENT_EMERALD, 0, 0, 99f));
            } else if (cd > 0) {
                statusCursorGlyph.setVisibility(View.GONE);
                statusPillText.setText("⏱ " + cd + L10n.t("sec_unit"));
                statusPillText.setTextColor(0xFF0A0800);
                statusPillBox.setBackground(CameraUi.roundBg(CameraUi.ACCENT_AMBER, 0, 0, 99f));
            } else {
                String btDot = bleRefreshing ? "◌BT" : (bleActive ? "●BT" : (bleConn ? "◐BT" : "○BT"));
                statusPillText.setText(btDot + " · ●LIVE");
                statusPillText.setTextColor(bleActive ? Color.WHITE : 0xFFFFD27D);
                statusPillBox.setBackground(CameraUi.roundBg(CameraUi.GLASS_FILL, CameraUi.GLASS_STROKE, 1, 99f));
                statusCursorGlyph.setVisibility(service.isTrackpadEnabled() ? View.VISIBLE : View.GONE);
                statusCursorGlyph.setColor(CameraUi.ACCENT_EMERALD);
            }

            // Bottom unified frosted dock: COMPLETELY GONE in Trackpad mode (zero bottom obstruction!)
            if (trackpadMode) {
                controlsDock.setVisibility(View.GONE);
                bottomScrim.setVisibility(View.GONE);
            } else {
                controlsDock.setVisibility(View.VISIBLE);
                bottomScrim.setVisibility(hudHidden ? View.GONE : View.VISIBLE);
                timerBtn.setText(timerLabel);
                timerBtn.setTextColor(service.getTimerMode() != 0 ? CameraUi.ACCENT_AMBER : Color.WHITE);
                timerBtn.setVisibility(hudHidden ? View.GONE : View.VISIBLE);
                menuBtnBox.setVisibility(hudHidden ? View.GONE : View.VISIBLE);
                controlsDock.setBackground(hudHidden
                        ? null
                        : CameraUi.roundBg(CameraUi.GLASS_FILL, CameraUi.GLASS_STROKE, 1, 99f));
                shutterBtn.setActiveTimer(timerRunning);
            }
        }

        // Settings rows (skip updating hidden drawer on 1Hz countdown ticks to avoid GC churn)
        if (!settingsOpen) return;
        settingsHeader.setText(L10n.t("settings_title"));

        boolean ovOn = service.isOverlayEnabled();
        rowOverlay.setTitle(L10n.t("row_overlay_label"));
        rowOverlay.setBadge(L10n.t(ovOn ? "on" : "off"), ovOn, CameraUi.ACCENT_EMERALD);

        boolean apOn = service.isAirPlayEnabled();
        rowAirPlay.setTitle(L10n.t("row_airplay_label"));
        rowAirPlay.setBadge(L10n.t(apOn ? "on" : "off"), apOn, CameraUi.ACCENT_EMERALD);

        boolean tpOn = service.isTrackpadEnabled();
        rowTrackpad.setTitle(L10n.t("row_trackpad_label"));
        rowTrackpad.setBadge(L10n.t(tpOn ? "on" : "off"), tpOn, CameraUi.ACCENT_EMERALD);

        boolean brightOn = service.isMaxBrightnessEnabled();
        rowBrightness.setTitle(L10n.t("row_bright_label"));
        rowBrightness.setBadge(L10n.t(brightOn ? "on" : "off"), brightOn, CameraUi.ACCENT_AMBER);

        int autoMin = service.getAutoOffMinutes();
        rowAutoOff.setTitle(L10n.t("row_auto_off_label"));
        rowAutoOff.setBadge(CameraService.formatAutoOffLabel(autoMin), autoMin > 0, CameraUi.ACCENT_SAPPHIRE);

        rowRefreshBt.setTitle(L10n.t("row_bt_label"));
        if (bleRefreshing) {
            rowRefreshBt.setBadge(L10n.t("bt_state_busy"), false, CameraUi.ACCENT_AMBER);
        } else if (bleActive) {
            rowRefreshBt.setBadge(L10n.t("bt_state_ready"), true, CameraUi.ACCENT_EMERALD);
        } else {
            rowRefreshBt.setBadge(L10n.t("bt_state_refresh"), false, CameraUi.ACCENT_SAPPHIRE);
        }

        rowLang.setTitle(L10n.t("row_lang_label"));
        rowLang.setBadge(L10n.getShortBadgeLabel(), false, CameraUi.ACCENT_SAPPHIRE);

        String updTitle = updateStatusText != null ? updateStatusText
                : (pendingUpdateTag != null ? L10n.t("upd_avail", pendingUpdateTag) : L10n.t("upd_check"));
        rowUpdate.setTitle(updTitle);
        if (updateFailed) {
            rowUpdate.setBadge("!", true, CameraUi.ACCENT_CRIMSON);
        } else if (pendingUpdateTag != null && updateStatusText == null) {
            rowUpdate.setBadge(pendingUpdateTag, true, CameraUi.ACCENT_EMERALD);
        } else {
            rowUpdate.setBadge(appVersionLabel, false, CameraUi.ACCENT_EMERALD);
        }

        rowBack.setTitle(L10n.t("row_back"));
        rowShutdown.setTitle(L10n.t("row_shutdown"));

        rowInfo.setText("A-Camera " + appVersionLabel + " · "
                + (service.getBleDeviceName().isEmpty() ? "BLE" : service.getBleDeviceName())
                + (mirroring ? (" · " + service.getVideoWidth() + "×" + service.getVideoHeight()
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
        cancelActiveBurst(true);
        applyScreenBrightness(false);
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
        cancelActiveBurst(true);
        main.removeCallbacks(hideZoomArcTask);
        main.removeCallbacks(clearFlashTask);
        main.removeCallbacks(tpLongPressTask);
        main.removeCallbacks(tpFlushTask);
        if (bound) {
            if (service != null) {
                service.clearUiListener(serviceListener);
                if (surface != null) service.clearActivitySurface(surface);
            }
            unbindService(conn);
            bound = false;
        }
        super.onDestroy();
    }
}
