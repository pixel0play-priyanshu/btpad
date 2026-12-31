package com.priyanshu.btpad;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

/**
 * "Precision Studio Instrument" design system (Antigravity spec):
 * Braun/Leica drafting-desk aesthetic. Structural radii 2-6dp, 1dp
 * hairlines, tonal steps, no shadows/gradients/glass. 999 radius is
 * reserved for the status lamp only.
 */
final class Design {
    // Chassis / surfaces
    static final int BG        = 0xFF0C0A08;
    static final int WELL      = 0xFF070605;
    static final int SURFACE   = 0xFF14110E;
    static final int PAD       = 0xFF110E0B;
    static final int KEY_FACE  = 0xFF1C1814;
    static final int KEY_MOD   = 0xFF171310;
    static final int KEY_PRESS = 0xFF28221C;
    static final int AMBER_WASH= 0xFF241A0D;
    static final int ERROR_WASH= 0xFF23130F;
    // Lines
    static final int LINE_SUBTLE = 0xFF221D18;
    static final int LINE        = 0xFF332B23;
    static final int LINE_STRONG = 0xFF4A3F33;
    static final int AMBER_LINE  = 0xFF7D5822;
    // Ink
    static final int BONE      = 0xFFECE3D3;
    static final int SECONDARY = 0xFFB0A493;
    static final int MUTED     = 0xFF8A7E6E;
    static final int FAINT     = 0xFF5A5146;
    static final int AMBER     = 0xFFE9A13B;
    static final int AMBER_DIM = 0xFF9F6E28;
    static final int VERMILION = 0xFFD1573B;
    static final int INK_ON_AMBER = 0xFF120D06;

    static final int R_KEY = 3, R_CTRL = 4, R_SLAB = 6;

    /** Detent motion: fast settle, no overshoot. */
    static final PathInterpolator DETENT = new PathInterpolator(0.2f, 0f, 0f, 1f);

    private Design() {}

    static GradientDrawable slab(Context c, int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fill);
        d.setCornerRadius(radiusDp * c.getResources().getDisplayMetrics().density);
        if (stroke != 0) d.setStroke(Math.max(1,
            Math.round(c.getResources().getDisplayMetrics().density)), stroke);
        return d;
    }

    /** Mono micro-label: 10sp, +0.14em, uppercase. */
    static TextView microLabel(Context c, String text, int color) {
        TextView t = new TextView(c);
        t.setText(text.toUpperCase());
        t.setTextColor(color);
        t.setTextSize(10);
        t.setTypeface(Typeface.MONOSPACE);
        t.setLetterSpacing(0.14f);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** Mono readout: 12sp tabular figures. */
    static TextView readout(Context c, String text, int color) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(12);
        t.setTypeface(Typeface.MONOSPACE);
        t.setFontFeatureSettings("tnum");
        t.setIncludeFontPadding(false);
        return t;
    }
}

/** Status lamp: the only fully-round element in the instrument. */
class LampView extends View {
    static final int HOLLOW = 0, PULSE = 1, STEADY = 2, ERROR = 3;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int state = HOLLOW;
    private float pulse = 1f;
    private ValueAnimator animator;

    LampView(Context c) { super(c); }

    void setState(int s) {
        if (s == state) return;
        state = s;
        if (animator != null) { animator.cancel(); animator = null; }
        pulse = 1f;
        if (s == PULSE) {
            animator = ValueAnimator.ofFloat(0.25f, 1f);
            animator.setDuration(1100);
            animator.setRepeatMode(ValueAnimator.REVERSE);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setInterpolator(Design.DETENT);
            animator.addUpdateListener(a -> { pulse = (float) a.getAnimatedValue(); invalidate(); });
            animator.start();
        }
        invalidate();
    }

    @Override protected void onDetachedFromWindow() {
        if (animator != null) animator.cancel();
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = Math.min(cx, cy) - 1;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, getResources().getDisplayMetrics().density));
        switch (state) {
            case STEADY:
                paint.setColor(Design.AMBER_LINE);
                canvas.drawCircle(cx, cy, r, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Design.AMBER);
                canvas.drawCircle(cx, cy, r * 0.62f, paint);
                break;
            case PULSE:
                paint.setColor(Design.AMBER_LINE);
                canvas.drawCircle(cx, cy, r, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.argb((int) (255 * pulse), 233, 161, 59));
                canvas.drawCircle(cx, cy, r * 0.62f, paint);
                break;
            case ERROR:
                paint.setColor(Design.VERMILION);
                canvas.drawCircle(cx, cy, r, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy, r * 0.3f, paint);
                break;
            default: // HOLLOW
                paint.setColor(Design.LINE_STRONG);
                canvas.drawCircle(cx, cy, r, paint);
                break;
        }
    }
}

/**
 * Calibrated ruled slider: engraved tick scale with a blade thumb,
 * replacing SeekBar. Value range 0..max, integer steps.
 */
class RuledSlider extends View {
    interface OnChange { void apply(int progress); }
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int max;
    private int progress;
    private OnChange listener;

    RuledSlider(Context c, int max, int initial, OnChange l) {
        super(c);
        this.max = max;
        this.progress = initial;
        this.listener = l;
        setMinimumHeight(dp(36));
    }

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    int getProgress() { return progress; }

    private float trackLeft()  { return dp(8); }
    private float trackRight() { return getWidth() - dp(8); }
    private float xFor(int p)  { return trackLeft() + (trackRight() - trackLeft()) * p / max; }

    @Override protected void onDraw(Canvas canvas) {
        float cy = getHeight() / 2f;
        float left = trackLeft(), right = trackRight();
        // Baseline rule
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Design.LINE);
        canvas.drawRect(left, cy - dp(0.5f), right, cy + dp(0.5f), paint);
        // Filled portion up to blade
        paint.setColor(Design.AMBER_DIM);
        canvas.drawRect(left, cy - dp(0.5f), xFor(progress), cy + dp(0.5f), paint);
        // Engraved ticks: minor every 2 steps, major every 10
        for (int i = 0; i <= max; i += 2) {
            boolean major = i % 10 == 0;
            float x = xFor(i);
            float h = dp(major ? 7 : 4);
            paint.setColor(i <= progress ? Design.AMBER_DIM : Design.LINE_STRONG);
            canvas.drawRect(x - dp(0.5f), cy + dp(4), x + dp(0.5f), cy + dp(4) + h, paint);
        }
        // Blade thumb
        float bx = xFor(progress);
        paint.setColor(Design.AMBER);
        canvas.drawRect(bx - dp(1.5f), cy - dp(11), bx + dp(1.5f), cy + dp(11), paint);
        paint.setColor(Design.INK_ON_AMBER);
        canvas.drawRect(bx - dp(0.5f), cy - dp(11), bx + dp(0.5f), cy - dp(6), paint);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                float frac = (e.getX() - trackLeft()) / Math.max(1f, trackRight() - trackLeft());
                int p = Math.round(Math.max(0f, Math.min(1f, frac)) * max);
                if (p != progress) {
                    progress = p;
                    invalidate();
                    if (listener != null) listener.apply(p);
                }
                return true;
            case MotionEvent.ACTION_UP:
                performClick();
                return true;
        }
        return super.onTouchEvent(e);
    }

    @Override public boolean performClick() { return super.performClick(); }
}

/**
 * Keycap: dark plinth with a top face inset above it. Press travel
 * slides the face down 2dp into the plinth. Optional amber pip for
 * latched modifiers.
 */
class KeycapDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    int face, outline;
    boolean pip;
    private float travelPx = 0f;

    KeycapDrawable(Context c, int face, int outline, boolean pip) {
        this.density = c.getResources().getDisplayMetrics().density;
        this.face = face;
        this.outline = outline;
        this.pip = pip;
    }

    void setTravel(float px) { travelPx = px; invalidateSelf(); }
    float getTravel() { return travelPx; }

    @Override public void draw(Canvas canvas) {
        Rect b = getBounds();
        float r = Design.R_KEY * density;
        float plinth = 2 * density;
        RectF rect = new RectF(b.left, b.top + plinth, b.right, b.bottom);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Design.WELL);
        canvas.drawRoundRect(rect, r, r, paint);
        rect.set(b.left, b.top + travelPx, b.right, b.bottom - plinth + travelPx);
        paint.setColor(face);
        canvas.drawRoundRect(rect, r, r, paint);
        if (outline != 0) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, density));
            paint.setColor(outline);
            float inset = paint.getStrokeWidth() / 2f;
            canvas.drawRoundRect(new RectF(rect.left + inset, rect.top + inset,
                rect.right - inset, rect.bottom - inset), r, r, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        if (pip) {
            paint.setColor(Design.AMBER);
            float pr = 1.6f * density;
            canvas.drawCircle(b.left + 7 * density,
                b.bottom - plinth - 6 * density + travelPx, pr, paint);
        }
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(android.graphics.ColorFilter cf) { paint.setColorFilter(cf); }
    @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
}
