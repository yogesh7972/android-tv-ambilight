package com.gathin.tvhome;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

import java.util.Random;

/**
 * Live Cinema Stage backdrop: renders a smooth 3-colour atmospheric aura (primary, secondary, horizon accent)
 * baked onto small offscreen radial textures for 60fps TV performance, overlaid with subtle drifting
 * cinema projector dust motes tinted by the active scene's palette.
 */
public final class CinemaStageView extends View {
    private static final int TEX_W = 320;
    private static final int TEX_H = 180;
    private static final int MOTE_COUNT = 28;

    private final Paint auraPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint motePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect dstRect = new Rect();

    private Bitmap primaryTex;
    private Bitmap secondaryTex;
    private Bitmap horizonTex;

    private int primary = 0xFF7A1C24;
    private int secondary = 0xFF1A2848;
    private int accent = 0xFFE86A58;
    private PorterDuffColorFilter primaryFilter;
    private PorterDuffColorFilter secondaryFilter;
    private PorterDuffColorFilter horizonFilter;
    private ValueAnimator colorAnim;
    private final ArgbEvaluator argb = new ArgbEvaluator();

    private final float[] mx = new float[MOTE_COUNT];
    private final float[] my = new float[MOTE_COUNT];
    private final float[] mr = new float[MOTE_COUNT];
    private final float[] mvy = new float[MOTE_COUNT];
    private final float[] mvx = new float[MOTE_COUNT];
    private final float[] ma = new float[MOTE_COUNT];
    private final float[] mphase = new float[MOTE_COUNT];

    private boolean active;
    private boolean reducedMotion;
    private long lastTickMs;

    public CinemaStageView(Context ctx) {
        this(ctx, null);
    }

    public CinemaStageView(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        setWillNotDraw(false);
        initMotes();
    }

    private void initMotes() {
        Random rnd = new Random(42L);
        float density = getResources().getDisplayMetrics().density;
        for (int i = 0; i < MOTE_COUNT; i++) {
            mx[i] = rnd.nextFloat();
            my[i] = rnd.nextFloat();
            mr[i] = (1.3f + rnd.nextFloat() * 2.4f) * density;
            mvy[i] = 0.008f + rnd.nextFloat() * 0.016f;
            mvx[i] = (rnd.nextFloat() - 0.5f) * 0.005f;
            ma[i] = 0.08f + rnd.nextFloat() * 0.22f;
            mphase[i] = rnd.nextFloat() * 6.283f;
        }
    }

    void setReducedMotion(boolean reduced) {
        this.reducedMotion = reduced;
        if (reduced) invalidate();
        else if (active) postInvalidateOnAnimation();
    }

    void setActive(boolean active) {
        if (this.active == active) return;
        this.active = active;
        lastTickMs = SystemClock.uptimeMillis();
        if (active && !reducedMotion) postInvalidateOnAnimation();
    }

    void setPalette(CinemaPalette pal, boolean animate) {
        if (pal == null) return;
        setColors(pal.primary, pal.secondary, pal.accent, animate);
    }

    private void rebuildFilters() {
        primaryFilter = new PorterDuffColorFilter(0xFF000000 | primary, PorterDuff.Mode.SRC_IN);
        secondaryFilter = new PorterDuffColorFilter(0xFF000000 | secondary, PorterDuff.Mode.SRC_IN);
        horizonFilter = new PorterDuffColorFilter(0xFF000000 | accent, PorterDuff.Mode.SRC_IN);
    }

    void setColors(int newPrimary, int newSecondary, int newAccent, boolean animate) {
        if (newPrimary == primary && newSecondary == secondary && newAccent == accent) return;
        if (colorAnim != null) colorAnim.cancel();
        if (!animate || reducedMotion) {
            primary = newPrimary;
            secondary = newSecondary;
            accent = newAccent;
            rebuildFilters();
            invalidate();
            return;
        }
        final int p0 = primary, s0 = secondary, a0 = accent;
        colorAnim = ValueAnimator.ofFloat(0f, 1f);
        colorAnim.setDuration(420L);
        colorAnim.addUpdateListener(v -> {
            float t = (float) v.getAnimatedValue();
            primary = (int) argb.evaluate(t, p0, newPrimary);
            secondary = (int) argb.evaluate(t, s0, newSecondary);
            accent = (int) argb.evaluate(t, a0, newAccent);
            rebuildFilters();
            invalidate();
        });
        colorAnim.start();
    }

    private void ensureTextures() {
        if (primaryFilter == null) rebuildFilters();
        if (primaryTex != null) return;
        primaryTex = makeMask(0.32f, 0.36f, 0.62f, 0x8CFFFFFF, 0x38FFFFFF);
        secondaryTex = makeMask(0.80f, 0.24f, 0.54f, 0x72FFFFFF, 0x26FFFFFF);
        horizonTex = makeMask(0.52f, 0.88f, 0.56f, 0x48FFFFFF, 0x18FFFFFF);
    }

    private static Bitmap makeMask(float cx, float cy, float radiusFrac, int c0, int c1) {
        Bitmap bmp = Bitmap.createBitmap(TEX_W, TEX_H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(
                TEX_W * cx, TEX_H * cy, TEX_W * radiusFrac,
                new int[]{c0, c1, 0x00FFFFFF},
                new float[]{0f, 0.45f, 1f},
                Shader.TileMode.CLAMP));
        c.drawRect(0, 0, TEX_W, TEX_H, p);
        return bmp;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        ensureTextures();
        dstRect.set(0, 0, w, h);

        long now = SystemClock.uptimeMillis();
        float dt = lastTickMs == 0 ? 0f : Math.min(0.05f, (now - lastTickMs) / 1000f);
        lastTickMs = now;

        float breath = reducedMotion ? 1.0f : (0.92f + 0.08f * (float) Math.sin(now * 0.00085));

        auraPaint.setAlpha(Math.round(255 * breath));
        auraPaint.setColorFilter(primaryFilter);
        canvas.drawBitmap(primaryTex, null, dstRect, auraPaint);

        auraPaint.setAlpha(Math.round(225 * (2f - breath)));
        auraPaint.setColorFilter(secondaryFilter);
        canvas.drawBitmap(secondaryTex, null, dstRect, auraPaint);

        auraPaint.setAlpha(Math.round(180 * breath));
        auraPaint.setColorFilter(horizonFilter);
        canvas.drawBitmap(horizonTex, null, dstRect, auraPaint);

        // Subtle drifting cinema projector motes
        int rA = Color.red(accent), gA = Color.green(accent), bA = Color.blue(accent);
        int rP = Color.red(primary), gP = Color.green(primary), bP = Color.blue(primary);
        for (int i = 0; i < MOTE_COUNT; i++) {
            if (!reducedMotion && active && dt > 0f) {
                my[i] -= mvy[i] * dt;
                mx[i] += (mvx[i] + 0.003f * (float) Math.sin(now * 0.0006 + mphase[i])) * dt;
                if (my[i] < -0.04f) { my[i] = 1.04f; mx[i] = (mx[i] + 0.37f) % 1.0f; }
                if (mx[i] < -0.02f) mx[i] += 1.04f;
                if (mx[i] > 1.02f) mx[i] -= 1.04f;
            }
            float twinkle = 0.65f + 0.35f * (float) Math.sin(now * 0.0014 + mphase[i]);
            int alpha = Math.max(6, Math.min(90, Math.round(255 * ma[i] * twinkle)));
            boolean useAccent = (i & 1) == 0;
            motePaint.setColor(Color.argb(alpha,
                    useAccent ? rA : rP,
                    useAccent ? gA : gP,
                    useAccent ? bA : bP));
            float px = mx[i] * w;
            float py = my[i] * h;
            canvas.drawCircle(px, py, mr[i], motePaint);
        }

        if (active && !reducedMotion) {
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (colorAnim != null) colorAnim.cancel();
    }
}
