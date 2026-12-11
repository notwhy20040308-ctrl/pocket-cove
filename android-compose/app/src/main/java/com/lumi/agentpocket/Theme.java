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
        Integer extensionHue = PocketExtensionRegistry.resolveRoleAccentArgb(key, false);
        if (extensionHue != null) return extensionHue;
        if (key.contains("agy") || key.contains("antigravity")) return BUBBLE_HUES[1];
        if (key.contains("codex")) return BUBBLE_HUES[3];
        int h = Math.abs(key.hashCode());
        return BUBBLE_HUES[h % BUBBLE_HUES.length];
    }

    static String agentLabel(String a) {
        if (a != null && !a.trim().isEmpty()) {
            String extLabel = PocketExtensionRegistry.resolvePlatformDisplayName(a, null);
            if (extLabel != null && !extLabel.isEmpty()) return extLabel;
        }
        if ("antigravity".equals(a)) return "Antigravity";
        if ("apm".equals(a)) return "APM";
        if ("codex".equals(a) || a == null || a.trim().isEmpty()) return "Codex";
        return a.trim();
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
