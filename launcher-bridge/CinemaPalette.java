package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

import java.util.HashMap;
import java.util.Map;

/**
 * Extracts a 3-colour harmonic cinema palette (primary, secondary, accent) from an app screenshot
 * or fallback artwork, filtering out near-black/near-white pixels so dark scenes stay atmospheric.
 */
final class CinemaPalette {
    final int primary;
    final int secondary;
    final int accent;
    final int left;
    final int right;

    private static final Map<String, CinemaPalette> CACHE = new HashMap<>();

    CinemaPalette(int primary, int secondary, int accent) {
        this(primary, secondary, accent, primary, secondary);
    }

    CinemaPalette(int primary, int secondary, int accent, int left, int right) {
        this.primary = primary;
        this.secondary = secondary;
        this.accent = accent;
        this.left = left;
        this.right = right;
    }

    static void invalidate(String pkg) {
        if (pkg != null) synchronized (CACHE) { CACHE.remove(pkg); }
    }

    static CinemaPalette forTab(String pkg, Bitmap screenshot, Drawable artwork, int fallbackColor) {
        if (pkg != null) {
            synchronized (CACHE) {
                CinemaPalette cached = CACHE.get(pkg);
                if (cached != null) return cached;
            }
        }
        CinemaPalette pal = screenshot != null
                ? fromBitmap(screenshot, fallbackColor)
                : fromBaseColor(artworkColor(artwork, fallbackColor));
        if (pkg != null) {
            synchronized (CACHE) { CACHE.put(pkg, pal); }
        }
        return pal;
    }

    static CinemaPalette fromBitmap(Bitmap bmp, int fallbackColor) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w < 6 || h < 6) return fromBaseColor(fallbackColor);
        int leftZone = sampleBoldZone(bmp, 0, Math.max(1, (w * 44) / 100), 0, h, fallbackColor);
        int rightZone = sampleBoldZone(bmp, (w * 56) / 100, w, 0, h, shiftHue(leftZone, -42f, 1.0f));
        int left = sampleZone(bmp, 0, w / 3, 0, h, fallbackColor);
        int center = sampleZone(bmp, w / 3, (w * 2) / 3, 0, h, left);
        int right = sampleZone(bmp, (w * 2) / 3, w, 0, h, shiftHue(center, -36f, 0.9f));
        int accent = brighten(pickAccent(left, center, right));
        return new CinemaPalette(center, right, accent, leftZone, rightZone);
    }

    /** Extracts bold, full-saturation Left / Right / Center colors optimized for room Ambilight bulbs. */
    static CinemaPalette fromRoomFrame(Bitmap bmp, int fallbackColor) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w < 8 || h < 8) return fromBaseColor(punchUp(fallbackColor));
        int y0 = Math.max(0, (h * 10) / 100);
        int y1 = Math.min(h, (h * 90) / 100);
        int left = sampleBoldZone(bmp, 0, Math.max(1, (w * 44) / 100), y0, y1, fallbackColor);
        int right = sampleBoldZone(bmp, (w * 56) / 100, w, y0, y1, shiftHue(left, -48f, 1.0f));
        int center = sampleBoldZone(bmp, w / 4, (w * 3) / 4, y0, y1, left);
        int accent = punchUp(pickAccent(left, center, right));
        return new CinemaPalette(center, right, accent, left, right);
    }

    static CinemaPalette fromBaseColor(int base) {
        int c = ensureRich(base);
        int sec = shiftHue(c, -42f, 0.85f);
        int acc = brighten(shiftHue(c, 28f, 1.05f));
        return new CinemaPalette(c, sec, acc, punchUp(c), punchUp(sec));
    }

    private static int artworkColor(Drawable d, int fallback) {
        if (d == null) return fallback;
        if (d instanceof BitmapDrawable) {
            Bitmap b = ((BitmapDrawable) d).getBitmap();
            if (b != null) return sampleZone(b, 0, b.getWidth(), 0, b.getHeight(), fallback);
        }
        int w = Math.max(1, Math.min(48, d.getIntrinsicWidth() > 0 ? d.getIntrinsicWidth() : 32));
        int h = Math.max(1, Math.min(48, d.getIntrinsicHeight() > 0 ? d.getIntrinsicHeight() : 32));
        Bitmap tmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(tmp);
        d.setBounds(0, 0, w, h);
        d.draw(c);
        int col = sampleZone(tmp, 0, w, 0, h, fallback);
        tmp.recycle();
        return col;
    }

    /**
     * Picks the dominant chromatic hue bucket inside a region rather than averaging with white/grey,
     * keeping room Ambilight saturated and bright instead of pastel.
     */
    private static int sampleBoldZone(Bitmap bmp, int x0, int x1, int y0, int y1, int fallback) {
        int stepX = Math.max(1, (x1 - x0) / 12);
        int stepY = Math.max(1, (y1 - y0) / 9);
        float[] bWeight = new float[12];
        float[] bR = new float[12];
        float[] bG = new float[12];
        float[] bB = new float[12];
        float[] hsv = new float[3];
        long brightLum = 0;
        int samples = 0;
        for (int y = y0; y < y1; y += stepY) {
            for (int x = x0; x < x1; x += stepX) {
                int px = bmp.getPixel(x, y);
                int r = Color.red(px), g = Color.green(px), b = Color.blue(px);
                Color.RGBToHSV(r, g, b, hsv);
                samples++;
                brightLum += Math.max(r, Math.max(g, b));
                float sat = hsv[1];
                float val = hsv[2];
                if (val < 0.08f || sat < 0.16f) continue;
                int bucket = Math.min(11, Math.max(0, (int) (hsv[0] / 30f)));
                float w = (0.04f + sat * sat * 14f) * (0.35f + 0.65f * val);
                bWeight[bucket] += w;
                bR[bucket] += r * w;
                bG[bucket] += g * w;
                bB[bucket] += b * w;
            }
        }
        int best = -1;
        float bestW = 0f;
        for (int i = 0; i < 12; i++) {
            if (bWeight[i] > bestW) {
                bestW = bWeight[i];
                best = i;
            }
        }
        if (best >= 0 && bestW > 0f) {
            int col = Color.rgb(
                    Math.min(255, Math.round(bR[best] / bestW)),
                    Math.min(255, Math.round(bG[best] / bestW)),
                    Math.min(255, Math.round(bB[best] / bestW)));
            return punchUp(col);
        }
        if (samples > 0 && (brightLum / samples) > 130) {
            return 0xFF8CD2FF; // Crisp electric ice-blue for bright monochrome/clouds instead of muddy grey
        }
        return punchUp(fallback);
    }

    static int punchUp(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[1] = Math.max(0.86f, Math.min(1.0f, 0.68f + 0.32f * hsv[1]));
        hsv[2] = 1.0f;
        return Color.HSVToColor(hsv);
    }

    private static int sampleZone(Bitmap bmp, int x0, int x1, int y0, int y1, int fallback) {
        int stepX = Math.max(1, (x1 - x0) / 8);
        int stepY = Math.max(1, (y1 - y0) / 6);
        long rSum = 0, gSum = 0, bSum = 0, wSum = 0;
        float[] hsv = new float[3];
        for (int y = y0; y < y1; y += stepY) {
            for (int x = x0; x < x1; x += stepX) {
                int px = bmp.getPixel(x, y);
                int r = Color.red(px), g = Color.green(px), b = Color.blue(px);
                Color.RGBToHSV(r, g, b, hsv);
                float sat = hsv[1];
                float val = hsv[2];
                if (val < 0.08f || val > 0.96f && sat < 0.12f) continue;
                int weight = Math.round(1 + sat * 10f + val * 3f);
                rSum += (long) r * weight;
                gSum += (long) g * weight;
                bSum += (long) b * weight;
                wSum += weight;
            }
        }
        if (wSum == 0) return ensureRich(fallback);
        return ensureRich(Color.rgb((int) (rSum / wSum), (int) (gSum / wSum), (int) (bSum / wSum)));
    }

    private static int pickAccent(int a, int b, int c) {
        return saturation(a) >= saturation(b) && saturation(a) >= saturation(c) ? a
                : saturation(b) >= saturation(c) ? b : c;
    }

    private static float saturation(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        return hsv[1];
    }

    private static int ensureRich(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        if (hsv[1] < 0.25f) hsv[1] = 0.35f;
        if (hsv[2] < 0.35f) hsv[2] = 0.55f;
        if (hsv[2] > 0.92f) hsv[2] = 0.88f;
        return Color.HSVToColor(hsv);
    }

    private static int shiftHue(int color, float deltaDeg, float valScale) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[0] = (hsv[0] + deltaDeg + 360f) % 360f;
        hsv[1] = Math.min(0.85f, Math.max(0.28f, hsv[1] * 0.95f));
        hsv[2] = Math.min(0.90f, Math.max(0.32f, hsv[2] * valScale));
        return Color.HSVToColor(hsv);
    }

    private static int brighten(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[1] = Math.min(0.75f, Math.max(0.25f, hsv[1] * 0.85f));
        hsv[2] = Math.min(0.98f, Math.max(0.72f, hsv[2] * 1.25f));
        return Color.HSVToColor(hsv);
    }
}
