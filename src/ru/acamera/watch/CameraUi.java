package ru.acamera.watch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Pure Android Canvas UI toolkit for A-Camera v2.0 ("Optical Halo").
 * Shares visual DNA with M-Wallet v3 (outer countdown bezel ring, frosted dock)
 * and W-Music v2 (AMOLED #000 + Radial Aura, CurvedScrollView, crisp vector glyphs).
 * Zero external libraries and zero per-frame allocations in onDraw().
 */
public final class CameraUi {
    public static final int BG_AMOLED = 0xFF000000;
    public static final int ACCENT_EMERALD = 0xFF2EE58C;
    public static final int ACCENT_AMBER = 0xFFFFB433;
    public static final int ACCENT_CRIMSON = 0xFFFF4D5A;
    public static final int ACCENT_SAPPHIRE = 0xFF56A8FF;

    public static final int AURA_EMERALD = 0x482EE58C;
    public static final int AURA_AMBER = 0x42FFB433;

    public static final int GLASS_FILL = 0xC80B1018;
    public static final int GLASS_ROW = 0x16FFFFFF;
    public static final int GLASS_STROKE = 0x2EFFFFFF;
    public static final int GLASS_DANGER = 0xC83A121A;
    public static final int GLASS_DANGER_STROKE = 0x4DFF6B78;

    public enum Glyph {
        ROTATE, CLOSE, MENU, TIMER, CURSOR, GRID, SUN,
        OVERLAY, AIRPLAY, CLOCK, BLUETOOTH, GLOBE, UPDATE,
        POWER, BACK, EXPAND, MINIMIZE, CAMERA
    }

    private CameraUi() {}

    public static void attachSpringTap(View v) {
        v.setOnTouchListener((view, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(0.92f).scaleY(0.92f).setDuration(75).start();
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(125).start();
            }
            return false;
        });
    }

    public static GradientDrawable roundBg(int fill, int strokeColor, int strokePx, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        if (strokePx > 0 && strokeColor != 0) d.setStroke(strokePx, strokeColor);
        return d;
    }

    // ==================== 1. RADIAL AURA CONTAINER ====================

    public static final class AuraFrameLayout extends FrameLayout {
        private final Paint auraPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int auraColor;
        private final float centerYFrac;
        private int lastW = 0, lastH = 0, lastColor = 0;

        public AuraFrameLayout(Context ctx, int auraColor, float centerYFrac) {
            super(ctx);
            this.auraColor = auraColor;
            this.centerYFrac = centerYFrac;
            setBackgroundColor(BG_AMOLED);
            setWillNotDraw(false);
        }

        public void setAuraColor(int color) {
            if (this.auraColor != color) {
                this.auraColor = color;
                this.lastColor = 0;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (w != lastW || h != lastH || auraColor != lastColor) {
                lastW = w;
                lastH = h;
                lastColor = auraColor;
                float r = Math.max(w, h) * 0.68f;
                auraPaint.setShader(new RadialGradient(
                        w * 0.5f, h * centerYFrac, r,
                        new int[]{auraColor, (auraColor & 0x00FFFFFF) | 0x16000000, 0x00000000},
                        new float[]{0f, 0.52f, 1f},
                        Shader.TileMode.CLAMP));
            }
            canvas.drawRect(0, 0, w, h, auraPaint);
        }
    }

    // ==================== 2. CURVED ROUND SCROLLVIEW ====================

    public static final class CurvedScrollView extends ScrollView {
        private final Paint auraPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int auraColor;
        private int lastW = 0, lastH = 0, lastColor = 0;

        public CurvedScrollView(Context ctx, int auraColor) {
            super(ctx);
            this.auraColor = auraColor;
            setBackgroundColor(BG_AMOLED);
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
            setWillNotDraw(false);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w > 0 && h > 0) {
                if (w != lastW || h != lastH || auraColor != lastColor) {
                    lastW = w;
                    lastH = h;
                    lastColor = auraColor;
                    auraPaint.setShader(new RadialGradient(
                            w * 0.5f, h * 0.05f, Math.max(w, h) * 0.60f,
                            new int[]{auraColor, 0x00000000},
                            null, Shader.TileMode.CLAMP));
                }
                int sy = getScrollY();
                canvas.save();
                canvas.translate(0, sy);
                canvas.drawRect(0, 0, w, h, auraPaint);
                canvas.restore();
            }
            super.onDraw(canvas);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            applyCurvedScale();
        }

        @Override
        protected void onScrollChanged(int l, int t, int oldl, int oldt) {
            super.onScrollChanged(l, t, oldl, oldt);
            applyCurvedScale();
        }

        public void applyCurvedScale() {
            if (getChildCount() == 0) return;
            View child = getChildAt(0);
            if (!(child instanceof ViewGroup)) return;
            ViewGroup vg = (ViewGroup) child;
            int vh = getHeight();
            if (vh <= 0) return;
            float half = vh * 0.5f;
            int sy = getScrollY();
            for (int i = 0; i < vg.getChildCount(); i++) {
                View item = vg.getChildAt(i);
                if (item.getVisibility() != VISIBLE) continue;
                float cy = (item.getTop() + item.getBottom()) * 0.5f - sy;
                float norm = Math.min(1.0f, Math.abs(cy - half) / half);
                float edge = Math.max(0f, (norm - 0.50f) / 0.50f);
                float scale = 1.0f - 0.14f * edge * edge;
                float alpha = 1.0f - 0.36f * edge * edge;
                item.setScaleX(scale);
                item.setScaleY(0.92f + 0.08f * scale);
                item.setAlpha(alpha);
            }
        }
    }

    // ==================== 3. SOFT GRADIENT SCRIM ====================

    public static final class ScrimView extends View {
        private final Paint paint = new Paint();
        private final boolean fromTop;
        private int lastH = 0;

        public ScrimView(Context ctx, boolean fromTop) {
            super(ctx);
            this.fromTop = fromTop;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (h != lastH) {
                lastH = h;
                int c0 = fromTop ? 0xC4000000 : 0x00000000;
                int c1 = fromTop ? 0x00000000 : 0xD8000000;
                paint.setShader(new LinearGradient(0f, 0f, 0f, h, c0, c1, Shader.TileMode.CLAMP));
            }
            canvas.drawRect(0, 0, w, h, paint);
        }
    }

    // ==================== 4. CRISP VECTOR GLYPH VIEW ====================

    public static final class GlyphView extends View {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();
        private Glyph glyph;
        private int color;
        private float strokeWidthPx;

        public GlyphView(Context ctx, Glyph glyph, int color, float strokeWidthPx) {
            super(ctx);
            this.glyph = glyph;
            this.color = color;
            this.strokeWidthPx = strokeWidthPx;

            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            stroke.setColor(color);
            stroke.setStrokeWidth(strokeWidthPx);

            fill.setStyle(Paint.Style.FILL);
            fill.setColor(color);
        }

        public void setGlyph(Glyph g) {
            if (this.glyph != g) {
                this.glyph = g;
                invalidate();
            }
        }

        public void setColor(int c) {
            if (this.color != c) {
                this.color = c;
                stroke.setColor(c);
                fill.setColor(c);
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0 || glyph == null) return;
            float cx = w * 0.5f, cy = h * 0.5f;
            float s = Math.min(w, h) * 0.34f;
            stroke.setStrokeWidth(strokeWidthPx);
            path.reset();

            switch (glyph) {
                case ROTATE:
                    rect.set(cx - s, cy - s, cx + s, cy + s);
                    canvas.drawArc(rect, -35f, 295f, false, stroke);
                    path.moveTo(cx + s * 0.85f, cy - s * 0.98f);
                    path.lineTo(cx + s * 0.88f, cy - s * 0.25f);
                    path.lineTo(cx + s * 0.16f, cy - s * 0.28f);
                    canvas.drawPath(path, stroke);
                    break;

                case CLOSE:
                    float cs = s * 0.78f;
                    canvas.drawLine(cx - cs, cy - cs, cx + cs, cy + cs, stroke);
                    canvas.drawLine(cx + cs, cy - cs, cx - cs, cy + cs, stroke);
                    break;

                case MENU:
                    float mw = s * 0.95f;
                    float mg = s * 0.62f;
                    canvas.drawLine(cx - mw, cy - mg, cx + mw, cy - mg, stroke);
                    canvas.drawLine(cx - mw, cy, cx + mw, cy, stroke);
                    canvas.drawLine(cx - mw, cy + mg, cx + mw, cy + mg, stroke);
                    break;

                case TIMER:
                    float tr = s * 0.84f;
                    canvas.drawCircle(cx, cy + s * 0.12f, tr, stroke);
                    canvas.drawLine(cx - s * 0.36f, cy - s * 0.96f, cx + s * 0.36f, cy - s * 0.96f, stroke);
                    canvas.drawLine(cx, cy + s * 0.12f, cx, cy - s * 0.32f, stroke);
                    canvas.drawLine(cx, cy + s * 0.12f, cx + s * 0.36f, cy + s * 0.12f, stroke);
                    break;

                case CURSOR:
                    path.moveTo(cx - s * 0.65f, cy - s * 0.88f);
                    path.lineTo(cx + s * 0.85f, cy + s * 0.02f);
                    path.lineTo(cx + s * 0.08f, cy + s * 0.24f);
                    path.lineTo(cx - s * 0.22f, cy + s * 0.92f);
                    path.close();
                    canvas.drawPath(path, fill);
                    break;

                case GRID:
                    float g = s * 0.92f;
                    float g3 = g * 0.34f;
                    canvas.drawLine(cx - g3, cy - g, cx - g3, cy + g, stroke);
                    canvas.drawLine(cx + g3, cy - g, cx + g3, cy + g, stroke);
                    canvas.drawLine(cx - g, cy - g3, cx + g, cy - g3, stroke);
                    canvas.drawLine(cx - g, cy + g3, cx + g, cy + g3, stroke);
                    break;

                case SUN:
                    canvas.drawCircle(cx, cy, s * 0.44f, stroke);
                    for (int i = 0; i < 8; i++) {
                        double a = i * Math.PI * 0.25;
                        float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
                        canvas.drawLine(cx + ca * s * 0.72f, cy + sa * s * 0.72f,
                                cx + ca * s * 1.02f, cy + sa * s * 1.02f, stroke);
                    }
                    break;

                case OVERLAY:
                    rect.set(cx - s * 0.95f, cy - s * 0.72f, cx + s * 0.45f, cy + s * 0.55f);
                    canvas.drawRoundRect(rect, s * 0.28f, s * 0.28f, stroke);
                    canvas.drawCircle(cx + s * 0.52f, cy + s * 0.45f, s * 0.44f, fill);
                    break;

                case AIRPLAY:
                    rect.set(cx - s * 0.95f, cy - s * 0.78f, cx + s * 0.95f, cy + s * 0.35f);
                    canvas.drawRoundRect(rect, s * 0.24f, s * 0.24f, stroke);
                    path.moveTo(cx, cy + s * 0.28f);
                    path.lineTo(cx - s * 0.52f, cy + s * 0.96f);
                    path.lineTo(cx + s * 0.52f, cy + s * 0.96f);
                    path.close();
                    canvas.drawPath(path, fill);
                    break;

                case CLOCK:
                    canvas.drawCircle(cx, cy, s * 0.92f, stroke);
                    canvas.drawLine(cx, cy, cx, cy - s * 0.48f, stroke);
                    canvas.drawLine(cx, cy, cx + s * 0.42f, cy + s * 0.22f, stroke);
                    break;

                case BLUETOOTH:
                    path.moveTo(cx - s * 0.48f, cy - s * 0.42f);
                    path.lineTo(cx + s * 0.52f, cy + s * 0.42f);
                    path.lineTo(cx, cy + s * 0.92f);
                    path.lineTo(cx, cy - s * 0.92f);
                    path.lineTo(cx + s * 0.52f, cy - s * 0.42f);
                    path.lineTo(cx - s * 0.48f, cy + s * 0.42f);
                    canvas.drawPath(path, stroke);
                    break;

                case GLOBE:
                    canvas.drawCircle(cx, cy, s * 0.92f, stroke);
                    rect.set(cx - s * 0.44f, cy - s * 0.92f, cx + s * 0.44f, cy + s * 0.92f);
                    canvas.drawOval(rect, stroke);
                    canvas.drawLine(cx - s * 0.88f, cy, cx + s * 0.88f, cy, stroke);
                    break;

                case UPDATE:
                    canvas.drawLine(cx, cy + s * 0.72f, cx, cy - s * 0.78f, stroke);
                    path.moveTo(cx - s * 0.56f, cy - s * 0.22f);
                    path.lineTo(cx, cy - s * 0.82f);
                    path.lineTo(cx + s * 0.56f, cy - s * 0.22f);
                    canvas.drawPath(path, stroke);
                    canvas.drawLine(cx - s * 0.65f, cy + s * 0.92f, cx + s * 0.65f, cy + s * 0.92f, stroke);
                    break;

                case POWER:
                    rect.set(cx - s * 0.82f, cy - s * 0.82f, cx + s * 0.82f, cy + s * 0.82f);
                    canvas.drawArc(rect, -52f, 284f, false, stroke);
                    canvas.drawLine(cx, cy - s * 0.98f, cx, cy - s * 0.12f, stroke);
                    break;

                case BACK:
                    canvas.drawLine(cx + s * 0.75f, cy, cx - s * 0.70f, cy, stroke);
                    path.moveTo(cx - s * 0.16f, cy - s * 0.56f);
                    path.lineTo(cx - s * 0.74f, cy);
                    path.lineTo(cx - s * 0.16f, cy + s * 0.56f);
                    canvas.drawPath(path, stroke);
                    break;

                case EXPAND:
                    float e = s * 0.82f;
                    float e2 = s * 0.34f;
                    path.moveTo(cx - e, cy - e2); path.lineTo(cx - e, cy - e); path.lineTo(cx - e2, cy - e);
                    path.moveTo(cx + e2, cy - e); path.lineTo(cx + e, cy - e); path.lineTo(cx + e, cy - e2);
                    path.moveTo(cx - e, cy + e2); path.lineTo(cx - e, cy + e); path.lineTo(cx - e2, cy + e);
                    path.moveTo(cx + e2, cy + e); path.lineTo(cx + e, cy + e); path.lineTo(cx + e, cy + e2);
                    canvas.drawPath(path, stroke);
                    break;

                case MINIMIZE:
                    canvas.drawLine(cx - s * 0.78f, cy, cx + s * 0.78f, cy, stroke);
                    break;

                case CAMERA:
                    rect.set(cx - s * 0.95f, cy - s * 0.58f, cx + s * 0.95f, cy + s * 0.72f);
                    canvas.drawRoundRect(rect, s * 0.28f, s * 0.28f, stroke);
                    canvas.drawCircle(cx, cy + s * 0.08f, s * 0.36f, stroke);
                    canvas.drawLine(cx - s * 0.35f, cy - s * 0.82f, cx + s * 0.35f, cy - s * 0.82f, stroke);
                    break;
            }
        }
    }

    // ==================== 5. TACTILE SHUTTER BUTTON (LIVE & GIANT STANDBY) ====================

    public static final class ShutterButtonView extends View {
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint backdropPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint outerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint innerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint.FontMetrics fm = new Paint.FontMetrics();
        private final RectF stopRect = new RectF();

        private final boolean giantMode;
        private boolean pressed = false;
        private boolean burst = false;
        private boolean timerActive = false;
        private int accentColor = ACCENT_EMERALD;
        private String centerLabel = "";
        private int lastW = 0, lastH = 0, lastGlowColor = 0;

        public ShutterButtonView(Context c, boolean giantMode) {
            super(c);
            this.giantMode = giantMode;
            backdropPaint.setStyle(Paint.Style.FILL);
            outerPaint.setStyle(Paint.Style.STROKE);
            outerPaint.setStrokeWidth(giantMode ? 6.5f : 5.5f);
            outerPaint.setColor(Color.WHITE);
            innerPaint.setStyle(Paint.Style.FILL);

            labelPaint.setColor(0xFF0A1018);
            labelPaint.setTextAlign(Paint.Align.CENTER);
            labelPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            labelPaint.setTextSize(giantMode ? 22f : 14f);
        }

        public void setPressedVisual(boolean p, boolean b) {
            if (pressed != p || burst != b) {
                pressed = p;
                burst = b;
                invalidate();
            }
        }

        public void setActiveTimer(boolean active) {
            if (timerActive != active) {
                timerActive = active;
                invalidate();
            }
        }

        public void setAccentColor(int color) {
            if (accentColor != color) {
                accentColor = color;
                lastGlowColor = 0;
                invalidate();
            }
        }

        public void setCenterLabel(String label) {
            String next = label != null ? label : "";
            if (!next.equals(centerLabel)) {
                centerLabel = next;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float maxR = Math.min(cx, cy);
            float ringR = giantMode ? (maxR * 0.78f) : (maxR - 5f);

            if (giantMode) {
                int gc = timerActive ? ACCENT_AMBER : (burst ? ACCENT_CRIMSON : accentColor);
                if (w != lastW || h != lastH || gc != lastGlowColor) {
                    lastW = w;
                    lastH = h;
                    lastGlowColor = gc;
                    glowPaint.setShader(new RadialGradient(
                            cx, cy, maxR,
                            new int[]{(gc & 0x00FFFFFF) | 0x44000000, (gc & 0x00FFFFFF) | 0x12000000, 0x00000000},
                            new float[]{0.55f, 0.80f, 1f},
                            Shader.TileMode.CLAMP));
                }
                canvas.drawCircle(cx, cy, maxR, glowPaint);
            } else {
                backdropPaint.setColor(0x70000000);
                canvas.drawCircle(cx, cy, ringR + 2f, backdropPaint);
            }

            outerPaint.setColor(timerActive ? ACCENT_AMBER : Color.WHITE);
            canvas.drawCircle(cx, cy, ringR, outerPaint);

            if (timerActive) {
                innerPaint.setColor(ACCENT_CRIMSON);
                float hs = ringR * 0.36f;
                stopRect.set(cx - hs, cy - hs, cx + hs, cy + hs);
                canvas.drawRoundRect(stopRect, giantMode ? 14f : 8f, giantMode ? 14f : 8f, innerPaint);
            } else {
                innerPaint.setColor(burst ? ACCENT_CRIMSON : Color.WHITE);
                float inset = giantMode ? (pressed ? 20f : 14f) : (pressed ? 14f : 9.5f);
                canvas.drawCircle(cx, cy, Math.max(8f, ringR - inset), innerPaint);
                if (giantMode && !centerLabel.isEmpty()) {
                    labelPaint.setColor(burst ? Color.WHITE : 0xFF0A1018);
                    labelPaint.getFontMetrics(fm);
                    float ty = cy - (fm.ascent + fm.descent) * 0.5f;
                    canvas.drawText(centerLabel, cx, ty, labelPaint);
                }
            }
        }
    }

    // ==================== 6. FULL-BEZEL OVERLAY (GRID, COUNTDOWN RING, ZOOM TICKS, CURSOR RIM) ====================

    public static final class BezelOverlayView extends View {
        private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bracketPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cursorRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint panTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint panThumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint zoomPillBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint zoomLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint.FontMetrics fm = new Paint.FontMetrics();
        private final RectF oval = new RectF();
        private final RectF pillRect = new RectF();

        private boolean showGrid = false;
        private boolean trackpadMode = false;
        private int countdownTotalSec = 0;
        private long countdownEndUptimeMs = 0L;
        private boolean animPosted = false;

        private long zoomArcUntilMs = 0L;
        private float zoomFrac = 0.5f;
        private float panFrac = 0.5f;
        private String zoomBadgeText = "";

        private final Runnable frameTick = () -> {
            animPosted = false;
            if (isCountdownAnimating()) {
                invalidate();
            }
        };

        public BezelOverlayView(Context ctx) {
            super(ctx);
            gridPaint.setStyle(Paint.Style.STROKE);
            gridPaint.setStrokeWidth(1.5f);
            gridPaint.setColor(0x34FFFFFF);

            bracketPaint.setStyle(Paint.Style.STROKE);
            bracketPaint.setStrokeWidth(2.4f);
            bracketPaint.setStrokeCap(Paint.Cap.SQUARE);
            bracketPaint.setColor(0x88FFFFFF);

            ringTrackPaint.setStyle(Paint.Style.STROKE);
            ringTrackPaint.setStrokeWidth(8f);
            ringTrackPaint.setColor(0x38FFB433);

            ringFillPaint.setStyle(Paint.Style.STROKE);
            ringFillPaint.setStrokeWidth(8.5f);
            ringFillPaint.setStrokeCap(Paint.Cap.ROUND);
            ringFillPaint.setColor(ACCENT_AMBER);

            cursorRimPaint.setStyle(Paint.Style.STROKE);
            cursorRimPaint.setStrokeWidth(5f);
            cursorRimPaint.setColor(0xCC2EE58C);

            tickPaint.setStyle(Paint.Style.STROKE);
            tickPaint.setStrokeCap(Paint.Cap.ROUND);

            panTrackPaint.setStyle(Paint.Style.STROKE);
            panTrackPaint.setStrokeWidth(7f);
            panTrackPaint.setStrokeCap(Paint.Cap.ROUND);
            panTrackPaint.setColor(0x48FFFFFF);

            panThumbPaint.setStyle(Paint.Style.STROKE);
            panThumbPaint.setStrokeWidth(8f);
            panThumbPaint.setStrokeCap(Paint.Cap.ROUND);
            panThumbPaint.setColor(ACCENT_EMERALD);

            zoomPillBg.setStyle(Paint.Style.FILL);
            zoomPillBg.setColor(0xB80A0F18);

            zoomLabelPaint.setColor(Color.WHITE);
            zoomLabelPaint.setTextSize(24f);
            zoomLabelPaint.setTypeface(Typeface.MONOSPACE);
            zoomLabelPaint.setFakeBoldText(true);
            zoomLabelPaint.setTextAlign(Paint.Align.CENTER);
        }

        public void setGridVisible(boolean visible) {
            if (showGrid != visible) {
                showGrid = visible;
                invalidate();
            }
        }

        public void setTrackpadMode(boolean active) {
            if (trackpadMode != active) {
                trackpadMode = active;
                invalidate();
            }
        }

        public void setCountdownState(int totalSec, long endUptimeMs) {
            if (countdownTotalSec != totalSec || countdownEndUptimeMs != endUptimeMs) {
                countdownTotalSec = totalSec;
                countdownEndUptimeMs = endUptimeMs;
                invalidate();
            }
        }

        public void showZoomArc(float frac, String label, long untilMs) {
            this.zoomFrac = Math.max(0f, Math.min(1f, frac));
            this.zoomBadgeText = label != null ? label : "";
            this.zoomArcUntilMs = untilMs;
            invalidate();
        }

        public void showPanArc(float frac, long untilMs) {
            this.panFrac = Math.max(0f, Math.min(1f, frac));
            this.zoomArcUntilMs = untilMs;
            invalidate();
        }

        public void clearZoomArc() {
            zoomArcUntilMs = 0L;
            invalidate();
        }

        private boolean isCountdownAnimating() {
            return countdownTotalSec > 0 && countdownEndUptimeMs > SystemClock.uptimeMillis();
        }

        @Override
        protected void onDetachedFromWindow() {
            removeCallbacks(frameTick);
            animPosted = false;
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float cx = w * 0.5f;
            float cy = h * 0.5f;

            // 1. Optional 3x3 Rule-of-Thirds grid + optical corner reticles
            if (showGrid && !trackpadMode) {
                float left = w * 0.16f, right = w * 0.84f;
                float top = h * 0.20f, bottom = h * 0.78f;
                float gx1 = left + (right - left) / 3f;
                float gx2 = left + (right - left) * 2f / 3f;
                float gy1 = top + (bottom - top) / 3f;
                float gy2 = top + (bottom - top) * 2f / 3f;
                canvas.drawLine(gx1, top, gx1, bottom, gridPaint);
                canvas.drawLine(gx2, top, gx2, bottom, gridPaint);
                canvas.drawLine(left, gy1, right, gy1, gridPaint);
                canvas.drawLine(left, gy2, right, gy2, gridPaint);

                float bl = 18f;
                // Top-left
                canvas.drawLine(left, top + bl, left, top, bracketPaint);
                canvas.drawLine(left, top, left + bl, top, bracketPaint);
                // Top-right
                canvas.drawLine(right - bl, top, right, top, bracketPaint);
                canvas.drawLine(right, top, right, top + bl, bracketPaint);
                // Bottom-left
                canvas.drawLine(left, bottom - bl, left, bottom, bracketPaint);
                canvas.drawLine(left, bottom, left + bl, bottom, bracketPaint);
                // Bottom-right
                canvas.drawLine(right - bl, bottom, right, bottom, bracketPaint);
                canvas.drawLine(right, bottom - bl, right, bottom, bracketPaint);
            }

            // 2. Trackpad perimeter ring (zero text at bottom!)
            if (trackpadMode) {
                float pad = 4f;
                canvas.drawCircle(cx, cy, Math.min(cx, cy) - pad, cursorRimPaint);
            }

            // 3. Full-bezel smooth countdown arc (M-Wallet / Concept C signature)
            if (isCountdownAnimating()) {
                long rem = Math.max(0L, countdownEndUptimeMs - SystemClock.uptimeMillis());
                float totalMs = countdownTotalSec * 1000f;
                float frac = Math.max(0f, Math.min(1f, rem / totalMs));
                float pad = 6f;
                oval.set(pad, pad, w - pad, h - pad);
                canvas.drawArc(oval, -90f, 360f, false, ringTrackPaint);
                canvas.drawArc(oval, -90f, 360f * frac, false, ringFillPaint);
                if (!animPosted) {
                    animPosted = true;
                    postDelayed(frameTick, 33L); // ~30fps smooth battery-safe sweep
                }
            }

            // 4. Right-bezel optical tick marks (zoom) or pan rail (trackpad)
            if (SystemClock.uptimeMillis() <= zoomArcUntilMs) {
                if (trackpadMode) {
                    float pad = 16f;
                    oval.set(pad, pad, w - pad, h - pad);
                    canvas.drawArc(oval, -34f, 68f, false, panTrackPaint);
                    canvas.drawArc(oval, -34f + Math.max(0f, 54f * panFrac), 14f, false, panThumbPaint);
                } else {
                    // 13 optical lens ticks from -36 deg to +36 deg along right bezel
                    int ticks = 13;
                    float outerR = Math.min(cx, cy) - 10f;
                    int activeIdx = Math.round(zoomFrac * (ticks - 1));
                    for (int i = 0; i < ticks; i++) {
                        // Invert so turning up fills bottom->top visually
                        float deg = 36f - i * (72f / (ticks - 1));
                        double rad = Math.toRadians(deg);
                        float ca = (float) Math.cos(rad);
                        float sa = (float) Math.sin(rad);
                        boolean isMajor = (i == 0 || i == ticks / 2 || i == ticks - 1 || i == activeIdx);
                        float innerR = outerR - (i == activeIdx ? 18f : (isMajor ? 13f : 8f));
                        tickPaint.setStrokeWidth(i == activeIdx ? 4.2f : (isMajor ? 2.6f : 1.8f));
                        tickPaint.setColor(i <= activeIdx ? ACCENT_EMERALD : 0x55FFFFFF);
                        canvas.drawLine(cx + ca * innerR, cy + sa * innerR,
                                cx + ca * outerR, cy + sa * outerR, tickPaint);
                    }
                    if (!zoomBadgeText.isEmpty()) {
                        float tw = zoomLabelPaint.measureText(zoomBadgeText);
                        float py = 114f;
                        pillRect.set(cx - tw * 0.5f - 18f, py - 24f, cx + tw * 0.5f + 18f, py + 14f);
                        canvas.drawRoundRect(pillRect, 19f, 19f, zoomPillBg);
                        zoomLabelPaint.getFontMetrics(fm);
                        float ty = pillRect.centerY() - (fm.ascent + fm.descent) * 0.5f;
                        canvas.drawText(zoomBadgeText, cx, ty, zoomLabelPaint);
                    }
                }
            }
        }
    }

    // ==================== 7. CURVED SETTINGS ROW (ICON + LABEL + STATUS PILL) ====================

    public static final class SettingRow extends LinearLayout {
        private final GlyphView iconView;
        private final TextView titleView;
        private final TextView badgeView;

        public SettingRow(Context ctx, Glyph glyph, int iconColor, String title, View.OnClickListener click) {
            super(ctx);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(16, 13, 14, 13);
            setBackground(roundBg(GLASS_ROW, 0x20FFFFFF, 1, 28f));

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = 9;
            setLayoutParams(rowLp);

            iconView = new GlyphView(ctx, glyph, iconColor, 3.0f);
            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(34, 34);
            icLp.rightMargin = 10;
            addView(iconView, icLp);

            titleView = new TextView(ctx);
            titleView.setText(title);
            titleView.setTextColor(Color.WHITE);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            titleView.setSingleLine(true);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            addView(titleView, tLp);

            badgeView = new TextView(ctx);
            badgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            badgeView.getPaint().setFakeBoldText(true);
            badgeView.setSingleLine(true);
            badgeView.setPadding(12, 5, 12, 5);
            badgeView.setVisibility(GONE);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            bLp.leftMargin = 8;
            addView(badgeView, bLp);

            setOnClickListener(click);
            attachSpringTap(this);
        }

        public void setTitle(String text) {
            titleView.setText(text);
        }

        public void setBadge(String text, boolean highlighted, int accentColor) {
            if (text == null || text.isEmpty()) {
                badgeView.setVisibility(GONE);
                return;
            }
            badgeView.setVisibility(VISIBLE);
            badgeView.setText(text);
            if (highlighted) {
                badgeView.setTextColor(0xFF06100B);
                badgeView.setBackground(roundBg(accentColor, 0, 0, 99f));
                setBackground(roundBg(0x1EFFFFFF, (accentColor & 0x00FFFFFF) | 0x48000000, 1, 28f));
                iconView.setColor(accentColor);
            } else {
                badgeView.setTextColor(0xFFA8B6C4);
                badgeView.setBackground(roundBg(0x22FFFFFF, 0, 0, 99f));
                setBackground(roundBg(GLASS_ROW, 0x1EFFFFFF, 1, 28f));
                iconView.setColor(0xFFD0DCE8);
            }
        }

        public void setRowTint(int fillColor, int strokeColor, int iconColor) {
            setBackground(roundBg(fillColor, strokeColor, 1, 28f));
            iconView.setColor(iconColor);
        }
    }

    // ==================== 8. FROSTED GLASS ICON BUTTON ====================

    public static FrameLayout makeGlassIconButton(Context ctx, Glyph glyph, int sizePx,
                                                  int fillColor, int strokeColor, int iconColor,
                                                  View.OnClickListener click) {
        FrameLayout box = new FrameLayout(ctx);
        box.setBackground(roundBg(fillColor, strokeColor, 1, sizePx * 0.5f));
        box.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));

        GlyphView gv = new GlyphView(ctx, glyph, iconColor, 3.2f);
        int inner = Math.round(sizePx * 0.62f);
        FrameLayout.LayoutParams gLp = new FrameLayout.LayoutParams(inner, inner);
        gLp.gravity = Gravity.CENTER;
        box.addView(gv, gLp);

        box.setOnClickListener(click);
        attachSpringTap(box);
        return box;
    }
}
