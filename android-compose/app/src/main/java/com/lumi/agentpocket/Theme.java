package com.lumi.agentpocket;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Adaptive Day ("晴空水珠" Clear Sky Glass) & Night ("星云琉璃" Nebula Glow) visual tokens
 * plus pure candy/jewel iridescent bubble palettes for AgentPocket v0.3.
 */
final class Theme {
    static volatile boolean nightMode = false;

    // Dynamic palette getters (react cleanly to Day/Night mode)
    static int bg() { return nightMode ? Color.rgb(12, 18, 30) : Color.rgb(241, 246, 250); }
    static int bgBottom() { return nightMode ? Color.rgb(20, 28, 48) : Color.rgb(248, 245, 252); }
    static int surface() { return nightMode ? Color.rgb(24, 34, 52) : Color.WHITE; }
    static int surfaceAlt() { return nightMode ? Color.rgb(33, 46, 70) : Color.rgb(233, 240, 246); }
    static int surfaceGlass() { return nightMode ? Color.argb(215, 24, 34, 54) : Color.argb(228, 255, 255, 255); }
    static int track() { return nightMode ? Color.rgb(34, 46, 68) : Color.rgb(225, 234, 242); }
    static int line() { return nightMode ? Color.argb(80, 148, 178, 222) : Color.rgb(214, 224, 234); }

    static int accent() { return nightMode ? Color.rgb(92, 214, 198) : Color.rgb(29, 108, 102); }
    static int accentDark() { return nightMode ? Color.rgb(42, 138, 130) : Color.rgb(20, 74, 70); }
    static int accentSoft() { return nightMode ? Color.argb(56, 92, 214, 198) : Color.rgb(223, 242, 240); }

    static int text() { return nightMode ? Color.rgb(236, 243, 252) : Color.rgb(26, 39, 48); }
    static int muted() { return nightMode ? Color.rgb(154, 172, 196) : Color.rgb(96, 114, 128); }
    static int hint() { return nightMode ? Color.rgb(112, 132, 158) : Color.rgb(138, 154, 168); }

    // Legacy static aliases for FridgeExtension compatibility
    static final int BG = Color.rgb(241, 246, 250);
    static final int SURFACE = Color.WHITE;
    static final int SURFACE_ALT = Color.rgb(233, 240, 246);
    static final int TRACK = Color.rgb(225, 234, 242);
    static final int LINE = Color.rgb(214, 224, 234);
    static final int ACCENT = Color.rgb(29, 108, 102);
    static final int ACCENT_DARK = Color.rgb(20, 74, 70);
    static final int ACCENT_SOFT = Color.rgb(223, 242, 240);
    static final int TEXT = Color.rgb(26, 39, 48);
    static final int MUTED = Color.rgb(96, 114, 128);
    static final int HINT = Color.rgb(138, 154, 168);

    static final int LIVE = Color.rgb(32, 176, 118);
    static final int LIVE_SOFT = Color.argb(42, 32, 176, 118);
    static final int WARN = Color.rgb(226, 142, 38);
    static final int WARN_SOFT = Color.argb(42, 226, 142, 38);
    static final int DANGER = Color.rgb(216, 74, 86);
    static final int DANGER_SOFT = Color.argb(42, 216, 74, 86);

    // Pure luminous bubble colors (Mint, Iris, Coral, Amber, Azure, Rose)
    static final int[] BUBBLE_HUES = new int[]{
            Color.rgb(42, 186, 170),  // Mint Teal
            Color.rgb(122, 104, 224), // Lavender Iris
            Color.rgb(238, 108, 138), // Rose Coral
            Color.rgb(74, 154, 236),  // Sky Azure
            Color.rgb(238, 158, 62),  // Sunlit Amber
            Color.rgb(168, 106, 214)  // Orchid Violet
    };

    // Platform & APM accents
    static final int CODEX_INK = Color.rgb(58, 128, 218);
    static final int CODEX_SOFT = Color.argb(38, 58, 128, 218);
    static final int AGY_INK = Color.rgb(128, 102, 222);
    static final int AGY_SOFT = Color.argb(38, 128, 102, 222);
    static final int LUMI_INK = Color.rgb(226, 98, 134);
    static final int LUMI_SOFT = Color.argb(38, 226, 98, 134);
    static final int APM_INK = Color.rgb(224, 148, 42);
    static final int APM_SOFT = Color.argb(42, 224, 148, 42);

    static int dp(Context ctx, float v) {
        return (int) (ctx.getResources().getDisplayMetrics().density * v + 0.5f);
    }

    static GradientDrawable round(Context ctx, int fillColor, float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dp(ctx, radiusDp));
        if (strokeDp > 0) {
            d.setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor);
        }
        return d;
    }

    static GradientDrawable cardBg(Context ctx) {
        return round(ctx, surface(), 18, line(), 1);
    }

    static GradientDrawable pillBg(Context ctx, int fillColor) {
        return round(ctx, fillColor, 999, 0, 0);
    }

    static TextView text(Context ctx, String v, float sp, int color, boolean medium) {
        TextView t = new TextView(ctx);
        t.setText(v);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(dp(ctx, 2.5f), 1.05f);
        if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static TextView chip(Context ctx, String label, int ink, int fill) {
        TextView t = text(ctx, label, 11, ink, true);
        t.setPadding(dp(ctx, 8), dp(ctx, 3), dp(ctx, 8), dp(ctx, 3));
        t.setBackground(pillBg(ctx, fill));
        return t;
    }

    static LinearLayout col(Context ctx) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout row(Context ctx) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static void gap(Context ctx, LinearLayout p, float hDp) {
        p.addView(new View(ctx), new LinearLayout.LayoutParams(1, dp(ctx, hDp)));
    }

    static void hgap(Context ctx, LinearLayout p, float wDp) {
        p.addView(new View(ctx), new LinearLayout.LayoutParams(dp(ctx, wDp), 1));
    }

    static Button pillButton(Context ctx, String label, boolean primary, Runnable action) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setTextColor(primary ? (nightMode ? Color.rgb(12, 24, 28) : Color.WHITE) : accent());
        b.setMinHeight(dp(ctx, 36));
        b.setMinimumHeight(dp(ctx, 36));
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        b.setPadding(dp(ctx, 12), dp(ctx, 4), dp(ctx, 12), dp(ctx, 4));
        b.setBackground(round(ctx, primary ? accent() : accentSoft(), 12, 0, 0));
        b.setOnClickListener(v -> action.run());
        attachPressFeedback(b);
        return b;
    }

    static void attachPressFeedback(View v) {
        v.setOnTouchListener((view, ev) -> {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(0.965f).scaleY(0.965f).setDuration(85).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(150).setInterpolator(Anim.EMPHASIZED_DECEL).start();
            }
            return false;
        });
    }

    static int stableHue(String key) {
        if (key == null || key.isEmpty()) return BUBBLE_HUES[0];
        if (key.contains("agent-pocket")) return BUBBLE_HUES[0];
        if (key.contains("cyberlife") || key.contains("lumi")) return BUBBLE_HUES[2];
        if (key.contains("fridge")) return Color.rgb(54, 178, 128);
        if (key.contains("agy") || key.contains("antigravity")) return BUBBLE_HUES[1];
        if (key.contains("codex")) return BUBBLE_HUES[3];
        int h = Math.abs(key.hashCode());
        return BUBBLE_HUES[h % BUBBLE_HUES.length];
    }

    static int blend(int c1, int c2, float ratio) {
        float inv = 1f - ratio;
        return Color.argb(
                (int) (Color.alpha(c1) * inv + Color.alpha(c2) * ratio),
                (int) (Color.red(c1) * inv + Color.red(c2) * ratio),
                (int) (Color.green(c1) * inv + Color.green(c2) * ratio),
                (int) (Color.blue(c1) * inv + Color.blue(c2) * ratio)
        );
    }

    static int withAlpha(int c, int alpha) {
        return Color.argb(Math.max(0, Math.min(255, alpha)), Color.red(c), Color.green(c), Color.blue(c));
    }

    static String agentLabel(String a) {
        if ("antigravity".equals(a)) return "Antigravity";
        if ("lumi".equals(a)) return "露米";
        if ("apm".equals(a)) return "APM";
        return "Codex";
    }

    static int agentInk(String a) {
        if ("antigravity".equals(a)) return AGY_INK;
        if ("lumi".equals(a)) return LUMI_INK;
        if ("apm".equals(a)) return APM_INK;
        return CODEX_INK;
    }

    static int agentSoft(String a) {
        if ("antigravity".equals(a)) return AGY_SOFT;
        if ("lumi".equals(a)) return LUMI_SOFT;
        if ("apm".equals(a)) return APM_SOFT;
        return CODEX_SOFT;
    }

    static String statusLabel(String s) {
        if ("running".equals(s)) return "运行中";
        if ("waiting".equals(s)) return "等待中";
        if ("error".equals(s)) return "异常";
        if ("done".equals(s) || "verified".equals(s)) return "已完成";
        if ("uncertain".equals(s)) return "结果待核对";
        if ("accepted".equals(s)) return "已到 PC";
        if ("queued".equals(s)) return "已排队";
        if ("applied".equals(s)) return "窗口接手";
        return "空闲";
    }

    static int statusColor(String s) {
        if ("running".equals(s) || "applied".equals(s)) return LIVE;
        if ("waiting".equals(s) || "queued".equals(s) || "uncertain".equals(s)) return WARN;
        if ("error".equals(s) || "rejected".equals(s)) return DANGER;
        if ("done".equals(s) || "verified".equals(s) || "completed".equals(s)) return accent();
        return muted();
    }

    static int parseColorSafe(String hex, int fallback) {
        if (hex == null || hex.trim().isEmpty()) return fallback;
        try {
            return Color.parseColor(hex.trim());
        } catch (Exception e) {
            return fallback;
        }
    }
}
