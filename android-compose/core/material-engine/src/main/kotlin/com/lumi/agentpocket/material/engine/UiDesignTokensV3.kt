package com.lumi.agentpocket.material.engine

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.json.JSONObject
import java.util.Locale

/**
 * Unified v3 material physical tuning parameters shared across GLES 3.0 `.frag` uniforms,
 * DivKit layout variables, and Canvas fallback surfaces on both Android 12 (API 31) and Android 13+.
 */
@Immutable
public data class UiMaterialParamsV3(
    val sheenGain: Float = 1.0f,
    val rimIntensity: Float = 1.0f,
    val rimWidthDp: Float = 2.6f,
    val grainStrength: Float = 1.0f,
    val roughness: Float = 0.32f,
) {
    public fun clamped(): UiMaterialParamsV3 = UiMaterialParamsV3(
        sheenGain = if (sheenGain.isFinite()) sheenGain.coerceIn(0.0f, 2.5f) else 1.0f,
        rimIntensity = if (rimIntensity.isFinite()) rimIntensity.coerceIn(0.0f, 2.5f) else 1.0f,
        rimWidthDp = if (rimWidthDp.isFinite()) rimWidthDp.coerceIn(0.5f, 8.0f) else 2.6f,
        grainStrength = if (grainStrength.isFinite()) grainStrength.coerceIn(0.0f, 2.5f) else 1.0f,
        roughness = if (roughness.isFinite()) roughness.coerceIn(0.02f, 1.0f) else 0.32f,
    )

    public companion object {
        public val DEFAULT: UiMaterialParamsV3 = UiMaterialParamsV3()

        public fun fromJson(raw: JSONObject?): UiMaterialParamsV3 {
            if (raw == null) return DEFAULT
            fun optFloat(key: String, fallback: Float): Float =
                if (raw.has(key) && !raw.isNull(key)) raw.optDouble(key, fallback.toDouble()).toFloat() else fallback
            return UiMaterialParamsV3(
                sheenGain = optFloat("sheenGain", DEFAULT.sheenGain),
                rimIntensity = optFloat("rimIntensity", DEFAULT.rimIntensity),
                rimWidthDp = optFloat("rimWidthDp", DEFAULT.rimWidthDp),
                grainStrength = optFloat("grainStrength", DEFAULT.grainStrength),
                roughness = optFloat("roughness", DEFAULT.roughness),
            ).clamped()
        }
    }
}

/**
 * Single canonical semantic Design Token table (v3) replacing all three legacy fragmented vocabularies
 * (`.aptheme` v2 `panelSurface`/`ink`, `ui-config` `cardBg`/`insetBg`, and `MetalMaterialRecipe`).
 *
 * Every UI surface, GLES 3.0 `.frag` shader uniform, and DivKit JSON variable reads from this exact table.
 */
@Immutable
public data class UiDesignTokensV3(
    val canvasBg: Color,
    val surfaceBg: Color,
    val insetBg: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val accent: Color,
    val divider: Color,
    val scrim: Color,
    val cornerRadiusDp: Float = 18f,
    val material: UiMaterialParamsV3 = UiMaterialParamsV3.DEFAULT,
) {
    /**
     * Exports canonical DivKit global variables so any DivKit JSON building block automatically
     * re-skins live when the active theme or token values change over SSE.
     */
    public fun toDivVariables(): Map<String, Any> = linkedMapOf(
        "token_canvas_bg" to colorToHexArgb(canvasBg),
        "token_surface_bg" to colorToHexArgb(surfaceBg),
        "token_inset_bg" to colorToHexArgb(insetBg),
        "token_ink_primary" to colorToHexArgb(inkPrimary),
        "token_ink_secondary" to colorToHexArgb(inkSecondary),
        "token_accent" to colorToHexArgb(accent),
        "token_divider" to colorToHexArgb(divider),
        "token_scrim" to colorToHexArgb(scrim),
        "token_corner_radius" to cornerRadiusDp.toDouble(),
        "token_sheen_gain" to material.sheenGain.toDouble(),
        "token_rim_intensity" to material.rimIntensity.toDouble(),
        "token_rim_width_dp" to material.rimWidthDp.toDouble(),
    )

    public companion object {
        private val HEX_COLOR = Regex("^#([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")

        public val DEFAULT_DAY: UiDesignTokensV3 = UiDesignTokensV3(
            canvasBg = Color(0xFFDCE2EB),
            surfaceBg = Color(0xFFEDF1F7),
            insetBg = Color(0xFFC8D1DE),
            inkPrimary = Color(0xFF141B24),
            inkSecondary = Color(0xFF4C596B),
            accent = Color(0xFF2B67D9),
            divider = Color(0x384F627A),
            scrim = Color(0x550B111A),
            cornerRadiusDp = 18f,
            material = UiMaterialParamsV3.DEFAULT,
        )

        public val DEFAULT_NIGHT: UiDesignTokensV3 = UiDesignTokensV3(
            canvasBg = Color(0xFF0E131B),
            surfaceBg = Color(0xFF1B2330),
            insetBg = Color(0xFF101620),
            inkPrimary = Color(0xFFEEF3FA),
            inkSecondary = Color(0xFF99A7BC),
            accent = Color(0xFF6BA6FF),
            divider = Color(0x2EAFC3E0),
            scrim = Color(0x88000000),
            cornerRadiusDp = 18f,
            material = UiMaterialParamsV3.DEFAULT,
        )

        public fun parseHexColorOrNull(raw: String?): Color? {
            val text = raw?.trim().orEmpty()
            val match = HEX_COLOR.matchEntire(text) ?: return null
            val hex = match.groupValues[1]
            val parsed = hex.toLongOrNull(16) ?: return null
            val argb = if (hex.length == 6) (0xFF000000L or parsed) else parsed
            return Color(argb)
        }

        public fun colorToHexArgb(color: Color): String =
            String.format(Locale.US, "#%08X", color.toArgb())

        /**
         * Parses canonical v3 token JSON. Rejects missing required color roles by falling back
         * cleanly to [fallback] so partial remote edits never blank text or borders.
         */
        public fun fromJson(raw: JSONObject?, fallback: UiDesignTokensV3): UiDesignTokensV3 {
            if (raw == null) return fallback
            fun color(key: String, default: Color): Color =
                parseHexColorOrNull(raw.opt(key) as? String) ?: default
            val radius = if (raw.has("cornerRadiusDp") && !raw.isNull("cornerRadiusDp")) {
                raw.optDouble("cornerRadiusDp", fallback.cornerRadiusDp.toDouble())
                    .toFloat()
                    .takeIf { it.isFinite() }
                    ?.coerceIn(0f, 32f)
                    ?: fallback.cornerRadiusDp
            } else {
                fallback.cornerRadiusDp
            }
            return UiDesignTokensV3(
                canvasBg = color("canvasBg", fallback.canvasBg),
                surfaceBg = color("surfaceBg", fallback.surfaceBg),
                insetBg = color("insetBg", fallback.insetBg),
                inkPrimary = color("inkPrimary", fallback.inkPrimary),
                inkSecondary = color("inkSecondary", fallback.inkSecondary),
                accent = color("accent", fallback.accent),
                divider = color("divider", fallback.divider),
                scrim = color("scrim", fallback.scrim),
                cornerRadiusDp = radius,
                material = UiMaterialParamsV3.fromJson(raw.optJSONObject("material")),
            )
        }

        /**
         * Explicit one-way read-only migration adapter for legacy v2 `.aptheme` palette JSON
         * (`surface`, `panelSurface`, `ink`, `muted`, `accent`, `divider`, `scrim`).
         * New v3 themes must never write legacy keys.
         */
        public fun fromLegacyV2Palette(legacy: JSONObject?, radiusDp: Float, fallback: UiDesignTokensV3): UiDesignTokensV3 {
            if (legacy == null) return fallback
            fun color(key: String, default: Color): Color =
                parseHexColorOrNull(legacy.opt(key) as? String) ?: default
            val surface = color("surface", fallback.surfaceBg)
            val panel = color("panelSurface", fallback.insetBg)
            return UiDesignTokensV3(
                canvasBg = surface,
                surfaceBg = surface,
                insetBg = panel,
                inkPrimary = color("ink", fallback.inkPrimary),
                inkSecondary = color("muted", fallback.inkSecondary),
                accent = color("accent", fallback.accent),
                divider = color("divider", fallback.divider),
                scrim = color("scrim", fallback.scrim),
                cornerRadiusDp = radiusDp.coerceIn(0f, 32f),
                material = fallback.material,
            )
        }
    }
}
