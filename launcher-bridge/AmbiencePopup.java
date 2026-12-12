package com.gathin.tvhome;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Floating translucent status pill shown over any foreground TV app when Room Ambilight is toggled
 * or updated from the remote shortcut or Ambilight settings. Uses TYPE_ACCESSIBILITY_OVERLAY so it
 * renders above video players without requesting SYSTEM_ALERT_WINDOW.
 */
final class AmbiencePopup {

    private static final long SHOW_MS = 2200L;

    private final Context ctx;
    private final WindowManager wm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideTask = this::animateOut;

    private LinearLayout root;
    private View dotView;
    private TextView titleView;
    private TextView subView;
    private WindowManager.LayoutParams attachedLp;
    private boolean attached;

    AmbiencePopup(Context ctx) {
        this.ctx = ctx;
        this.wm = ctx.getSystemService(WindowManager.class);
    }

    void show(boolean on, int dotColor, String title, String subtitle) {
        if (wm == null) return;
        handler.post(() -> {
            ensureViews();
            titleView.setText(title != null && !title.isEmpty()
                    ? title : (on ? "Ambilight Sync · ON" : "Ambilight Sync · OFF"));
            if (subtitle != null && !subtitle.isEmpty()) {
                subView.setText(subtitle);
                subView.setVisibility(View.VISIBLE);
            } else {
                subView.setVisibility(View.GONE);
            }
            tintDot(dotColor, on);

            handler.removeCallbacks(hideTask);
            if (!attached) {
                attachedLp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT);
                attachedLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                attachedLp.y = dp(24);
                try {
                    root.setAlpha(0f);
                    root.setTranslationY(-dp(12));
                    wm.addView(root, attachedLp);
                    attached = true;
                } catch (RuntimeException ignored) {
                    attached = false;
                    return;
                }
            } else if (attachedLp != null) {
                try {
                    wm.updateViewLayout(root, attachedLp);
                } catch (RuntimeException ignored) {
                }
            }
            root.animate().cancel();
            root.animate().alpha(1f).translationY(0f).setDuration(180L).start();
            handler.postDelayed(hideTask, SHOW_MS);
        });
    }

    void dismissImmediate() {
        handler.removeCallbacks(hideTask);
        if (wm != null && attached && root != null) {
            try {
                root.animate().cancel();
                wm.removeViewImmediate(root);
            } catch (RuntimeException ignored) {
            }
            attached = false;
        }
    }

    private void animateOut() {
        if (!attached || root == null) return;
        root.animate().cancel();
        root.animate()
                .alpha(0f)
                .translationY(-dp(10))
                .setDuration(220L)
                .withEndAction(() -> {
                    if (wm != null && attached && root != null) {
                        try {
                            wm.removeViewImmediate(root);
                        } catch (RuntimeException ignored) {
                        }
                        attached = false;
                    }
                })
                .start();
    }

    private void ensureViews() {
        if (root != null) return;
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(20), dp(12), dp(24), dp(12));
        root.setMinimumWidth(dp(240));
        root.setElevation(dp(10));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(24));
        bg.setColor(0xF210141E);
        bg.setStroke(dp(1), 0x4DFFFFFF);
        root.setBackground(bg);

        dotView = new View(ctx);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(13), dp(13));
        dlp.setMarginEnd(dp(12));
        root.addView(dotView, dlp);

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setPaddingRelative(0, 0, dp(4), 0);

        titleView = new TextView(ctx);
        titleView.setTextSize(15f);
        titleView.setTextColor(0xFFFFFFFF);
        titleView.setMaxLines(1);
        titleView.setEllipsize(TextUtils.TruncateAt.END);

        subView = new TextView(ctx);
        subView.setTextSize(12f);
        subView.setTextColor(0xCCFFFFFF);
        subView.setMaxLines(1);
        subView.setEllipsize(TextUtils.TruncateAt.END);

        textCol.addView(titleView);
        textCol.addView(subView);
        root.addView(textCol);
    }

    private void tintDot(int color, boolean on) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(0xFF000000 | (color != 0 ? color : (on ? 0xFFFF4060 : 0xFFFFB454)));
        d.setStroke(dp(1), 0x80FFFFFF);
        dotView.setBackground(d);
    }

    private int dp(int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
