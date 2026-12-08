package com.lumi.agentpocket;

import android.graphics.Color;

/**
 * Pure color & label helpers retained for Java model synthesis (`PocketModels`).
 */
final class Theme {
    // Pure luminous bubble colors (Mint, Iris, Coral, Amber, Azure, Rose)
    static final int[] BUBBLE_HUES = new int[]{
            Color.rgb(42, 186, 170),  // Mint Teal
            Color.rgb(122, 104, 224), // Lavender Iris
            Color.rgb(238, 108, 138), // Rose Coral
            Color.rgb(74, 154, 236),  // Sky Azure
            Color.rgb(238, 158, 62),  // Sunlit Amber
            Color.rgb(168, 106, 214)  // Orchid Violet
    };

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

    static String agentLabel(String a) {
        if ("antigravity".equals(a)) return "Antigravity";
        if ("lumi".equals(a)) return "露米";
        if ("apm".equals(a)) return "APM";
        return "Codex";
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
