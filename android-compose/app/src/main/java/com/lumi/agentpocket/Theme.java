package com.lumi.agentpocket;

import android.graphics.Color;

/**
 * Pure color & label helpers retained for Java model synthesis (`PocketModels`).
 */
final class Theme {
    // Pure luminous bubble colors (Mint, Iris, Coral, Amber, Azure, Rose) — pure ARGB so PocketModels stays JVM-testable.
    static final int[] BUBBLE_HUES = new int[]{
            0xFF2ABAAA, // Mint Teal
            0xFF7A68E0, // Lavender Iris
            0xFFEE6C8A, // Rose Coral
            0xFF4A9AEC, // Sky Azure
            0xFFEE9E3E, // Sunlit Amber
            0xFFA86AD6  // Orchid Violet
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
        if (hex == null) return fallback;
        String trimmed = hex.trim();
        if (trimmed.isEmpty()) return fallback;
        if (trimmed.startsWith("#")) {
            String digits = trimmed.substring(1);
            try {
                if (digits.length() == 6) {
                    return 0xFF000000 | Integer.parseInt(digits, 16);
                }
                if (digits.length() == 8) {
                    return (int) Long.parseLong(digits, 16);
                }
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        try {
            return Color.parseColor(trimmed);
        } catch (Throwable e) {
            return fallback;
        }
    }
}
