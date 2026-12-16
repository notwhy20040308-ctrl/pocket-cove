package com.lumi.agentpocket

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.block.host.V3DynamicCatalog
import com.lumi.agentpocket.skin.glass.GlassLiveModeOverride
import com.lumi.agentpocket.skin.glass.GlassLiveMotionConfig
import com.lumi.agentpocket.skin.glass.GlassLiveOverrides
import com.lumi.agentpocket.skin.glass.GlassLivePaletteOverride
import com.lumi.agentpocket.skin.glass.GlassLiveParticleConfig
import com.lumi.agentpocket.skin.glass.GlassLiveThemeBundle
import org.json.JSONArray
import org.json.JSONObject

internal val LocalGlassLiveRevision = compositionLocalOf { "builtin" }

/**
 * Parses hot-updatable Liquid Glass theme & AGSL shader packs delivered over the existing
 * `/api/app/v3/catalog` & SSE `event: v3Catalog` channel (`blocks` entry with `slot = "glass-live-themes"`).
 *
 * Editing `v3-catalog/blocks/glass-live-themes.div.json` on PC updates colors, translucency,
 * AGSL GPU shaders (backdrop & card/bar overlays), particles, and even brand-new Liquid Glass
 * palettes on Android in <1 second with zero APK rebuild or gateway restart.
 */
internal object GlassLiveThemeParser {
    internal const val SLOT_ID: String = "glass-live-themes"
    private const val MAX_AGSL_BYTES: Int = 64 * 1024
    private val PALETTE_ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{0,31}$")

    fun applyFromCatalog(catalog: V3DynamicCatalog): Boolean {
        val descriptor = catalog.blockForSlot(SLOT_ID)
        if (descriptor == null) {
            return GlassLiveOverrides.update(GlassLiveThemeBundle())
        }
        val parsed = runCatching {
            parseBundle(JSONObject(descriptor.divCardJson), fallbackRevision = catalog.revision)
        }.getOrNull() ?: GlassLiveThemeBundle()
        return GlassLiveOverrides.update(parsed)
    }

    fun parseBundle(card: JSONObject, fallbackRevision: String = "live"): GlassLiveThemeBundle {
        val rawRev = card.optString("revision", "").trim().ifBlank { fallbackRevision }
        val palettesObj = card.optJSONObject("palettes") ?: return GlassLiveThemeBundle(revision = rawRev)
        val out = LinkedHashMap<String, GlassLivePaletteOverride>()
        val keys = palettesObj.keys()
        while (keys.hasNext()) {
            val rawKey = keys.next()
            val id = rawKey.trim().lowercase()
            if (!PALETTE_ID_REGEX.matches(id)) continue
            val entryObj = palettesObj.optJSONObject(rawKey) ?: continue
            val day = entryObj.optJSONObject("day")?.let(::parseModeOverride)
            val night = entryObj.optJSONObject("night")?.let(::parseModeOverride)
            out[id] = GlassLivePaletteOverride(
                id = id,
                addToPaletteBar = entryObj.optBoolean("addToPaletteBar", false),
                dayLabel = entryObj.optString("dayLabel", "").trim().take(24).ifBlank { null },
                nightLabel = entryObj.optString("nightLabel", "").trim().take(24).ifBlank { null },
                daySwatch = parseColorOrNull(entryObj.optString("daySwatch", "")),
                nightSwatch = parseColorOrNull(entryObj.optString("nightSwatch", "")),
                day = day,
                night = night,
            )
        }
        return GlassLiveThemeBundle(revision = rawRev, palettes = out)
    }

    private fun parseModeOverride(obj: JSONObject): GlassLiveModeOverride = GlassLiveModeOverride(
        accent = parseColorOrNull(obj.optString("accent", "")),
        userBubbleAccent = parseColorOrNull(obj.optString("userBubbleAccent", "")),
        inkPrimary = parseColorOrNull(obj.optString("inkPrimary", "")),
        inkSecondary = parseColorOrNull(obj.optString("inkSecondary", "")),
        bodyTop = parseColorOrNull(obj.optString("bodyTop", "")),
        bodyMid = parseColorOrNull(obj.optString("bodyMid", "")),
        bodyBottom = parseColorOrNull(obj.optString("bodyBottom", "")),
        sheetTop = parseColorOrNull(obj.optString("sheetTop", "")),
        sheetMid = parseColorOrNull(obj.optString("sheetMid", "")),
        sheetBottom = parseColorOrNull(obj.optString("sheetBottom", "")),
        rimColor = parseColorOrNull(obj.optString("rimColor", "")),
        borderColor = parseColorOrNull(obj.optString("borderColor", "")),
        backdropBaseTop = parseColorOrNull(obj.optString("backdropBaseTop", "")),
        backdropBaseMid = parseColorOrNull(obj.optString("backdropBaseMid", "")),
        backdropBaseBottom = parseColorOrNull(obj.optString("backdropBaseBottom", "")),
        backdropOrbPrimary = parseColorOrNull(obj.optString("backdropOrbPrimary", "")),
        backdropOrbSecondary = parseColorOrNull(obj.optString("backdropOrbSecondary", "")),
        backdropOrbWarm = parseColorOrNull(obj.optString("backdropOrbWarm", "")),
        backdropOrbDeep = parseColorOrNull(obj.optString("backdropOrbDeep", "")),
        backdropSheen = parseColorOrNull(obj.optString("backdropSheen", "")),
        surfaceAlphaTop = optFloatClamped(obj, "surfaceAlphaTop", 0f, 1f),
        surfaceAlphaMid = optFloatClamped(obj, "surfaceAlphaMid", 0f, 1f),
        surfaceAlphaBot = optFloatClamped(obj, "surfaceAlphaBot", 0f, 1f),
        chromeAlphaTop = optFloatClamped(obj, "chromeAlphaTop", 0f, 1f),
        chromeAlphaMid = optFloatClamped(obj, "chromeAlphaMid", 0f, 1f),
        chromeAlphaBot = optFloatClamped(obj, "chromeAlphaBot", 0f, 1f),
        chromeBlurDp = optFloatClamped(obj, "chromeBlurDp", 0f, 36f),
        modalAlphaTop = optFloatClamped(obj, "modalAlphaTop", 0f, 1f),
        modalAlphaMid = optFloatClamped(obj, "modalAlphaMid", 0f, 1f),
        modalAlphaBot = optFloatClamped(obj, "modalAlphaBot", 0f, 1f),
        modalBlurDp = optFloatClamped(obj, "modalBlurDp", 0f, 36f),
        sheetTopSheenAlpha = optFloatClamped(obj, "sheetTopSheenAlpha", 0f, 1f),
        sheetRimHighlightAlpha = optFloatClamped(obj, "sheetRimHighlightAlpha", 0f, 1f),
        rimPeakAlpha = optFloatClamped(obj, "rimPeakAlpha", 0f, 1f),
        sheenAlpha = optFloatClamped(obj, "sheenAlpha", 0f, 1f),
        assistantBubbleAlphaTop = optFloatClamped(obj, "assistantBubbleAlphaTop", 0f, 1f),
        assistantBubbleAlphaMid = optFloatClamped(obj, "assistantBubbleAlphaMid", 0f, 1f),
        assistantBubbleAlphaBot = optFloatClamped(obj, "assistantBubbleAlphaBot", 0f, 1f),
        frostIntensitySurface = optFloatClamped(obj, "frostIntensitySurface", 0f, 1.25f),
        frostIntensityChrome = optFloatClamped(obj, "frostIntensityChrome", 0f, 1.25f),
        frostIntensityModal = optFloatClamped(obj, "frostIntensityModal", 0f, 1.25f),
        frostIntensityUserBubble = optFloatClamped(obj, "frostIntensityUserBubble", 0f, 1.25f),
        frostIntensityAssistantBubble = optFloatClamped(obj, "frostIntensityAssistantBubble", 0f, 1.25f),
        snowLip = if (obj.has("snowLip") && !obj.isNull("snowLip")) obj.optBoolean("snowLip") else null,
        backdropAgsl = sanitizeAgsl(obj.opt("backdropAgsl") as? String),
        surfaceOverlayAgsl = sanitizeAgsl(obj.opt("surfaceOverlayAgsl") as? String),
        animated = if (obj.has("animated") && !obj.isNull("animated")) obj.optBoolean("animated") else null,
        fps = optIntClamped(obj, "fps", 10, 60),
        shaderParam0 = parseFloat4OrNull(obj.optJSONArray("shaderParam0")),
        shaderParam1 = parseFloat4OrNull(obj.optJSONArray("shaderParam1")),
        particles = obj.optJSONObject("particles")?.let(::parseParticles),
        motion = obj.optJSONObject("motion")?.let(::parseMotion),
    )

    private fun parseMotion(obj: JSONObject): GlassLiveMotionConfig {
        val anchor = obj.optString("frostAnchor", GlassLiveMotionConfig.DEFAULT.frostAnchor)
            .trim()
            .lowercase()
            .takeIf { it == "top-right" || it == "bottom-right" || it == "auto" }
            ?: GlassLiveMotionConfig.DEFAULT.frostAnchor
        return GlassLiveMotionConfig(
            frostAnchor = anchor,
            imeFrostFade = optFloatClamped(obj, "imeFrostFade", 0f, 0.85f) ?: GlassLiveMotionConfig.DEFAULT.imeFrostFade,
            focusTransitionMs = optIntClamped(obj, "focusTransitionMs", 80, 900) ?: GlassLiveMotionConfig.DEFAULT.focusTransitionMs,
            resizeDampMs = optIntClamped(obj, "resizeDampMs", 40, 400) ?: GlassLiveMotionConfig.DEFAULT.resizeDampMs,
            pauseBackdropOnResize = obj.optBoolean("pauseBackdropOnResize", GlassLiveMotionConfig.DEFAULT.pauseBackdropOnResize),
        )
    }

    private fun parseParticles(obj: JSONObject): GlassLiveParticleConfig {
        val style = obj.optString("style", "snow").trim().lowercase()
            .takeIf { it == "snow" || it == "starlight" || it == "none" } ?: "snow"
        return GlassLiveParticleConfig(
            enabled = obj.optBoolean("enabled", style != "none"),
            style = style,
            dendriteCount = optIntClamped(obj, "dendriteCount", 0, 48),
            hexPlateCount = optIntClamped(obj, "hexPlateCount", 0, 48),
            flurryCount = optIntClamped(obj, "flurryCount", 0, 60),
            diamondDustCount = optIntClamped(obj, "diamondDustCount", 0, 80),
            warmOrbCount = optIntClamped(obj, "warmOrbCount", 0, 24),
            fairyLightCount = optIntClamped(obj, "fairyLightCount", 0, 20),
            baseFallSpeedNorm = optFloatClamped(obj, "baseFallSpeedNorm", -0.25f, 0.35f),
            baseWindXNorm = optFloatClamped(obj, "baseWindXNorm", -0.25f, 0.25f),
            swayAmplitudeNorm = optFloatClamped(obj, "swayAmplitudeNorm", 0f, 0.15f),
            swayFreqRad = optFloatClamped(obj, "swayFreqRad", 0.05f, 6f),
            gustAmplitudeNorm = optFloatClamped(obj, "gustAmplitudeNorm", 0f, 0.12f),
            flakeAlphaScale = optFloatClamped(obj, "flakeAlphaScale", 0f, 2f) ?: 1f,
            lightIntensityScale = optFloatClamped(obj, "lightIntensityScale", 0f, 2f) ?: 1f,
            bokehAlphaScale = optFloatClamped(obj, "bokehAlphaScale", 0f, 2f) ?: 1f,
            fairyColors = parseColorList(obj.optJSONArray("fairyColors")),
            bokehColors = parseColorList(obj.optJSONArray("bokehColors")),
            dustColor = parseColorOrNull(obj.optString("dustColor", "")),
            crystalTint = parseColorOrNull(obj.optString("crystalTint", "")),
        )
    }

    internal fun sanitizeAgsl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.indexOf('\u0000') >= 0) return null
        val bytes = trimmed.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > MAX_AGSL_BYTES) return null
        if (!trimmed.contains("main(") && !trimmed.contains("main (")) return null
        return trimmed
    }

    internal fun parseColorOrNull(raw: String?): Color? {
        if (raw.isNullOrBlank()) return null
        val clean = raw.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
        val argb: Long = when (clean.length) {
            6 -> clean.toLongOrNull(16)?.or(0xFF000000L) ?: return null
            8 -> clean.toLongOrNull(16) ?: return null
            3 -> {
                val r = clean[0].digitToIntOrNull(16) ?: return null
                val g = clean[1].digitToIntOrNull(16) ?: return null
                val b = clean[2].digitToIntOrNull(16) ?: return null
                (0xFFL shl 24) or ((r * 17L) shl 16) or ((g * 17L) shl 8) or (b * 17L)
            }
            else -> return null
        }
        return Color(argb)
    }

    private fun parseColorList(arr: JSONArray?): List<Color> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = ArrayList<Color>(arr.length().coerceAtMost(8))
        for (i in 0 until arr.length().coerceAtMost(8)) {
            parseColorOrNull(arr.optString(i, ""))?.let(out::add)
        }
        return out
    }

    private fun parseFloat4OrNull(arr: JSONArray?): List<Float>? {
        if (arr == null || arr.length() == 0) return null
        return List(4) { idx ->
            val v = if (idx < arr.length()) arr.optDouble(idx, 0.0) else 0.0
            if (v.isFinite()) v.toFloat() else 0f
        }
    }

    private fun optFloatClamped(obj: JSONObject, key: String, min: Float, max: Float): Float? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.optDouble(key, Double.NaN)
        if (!raw.isFinite()) return null
        return raw.toFloat().coerceIn(min, max)
    }

    private fun optIntClamped(obj: JSONObject, key: String, min: Int, max: Int): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.optDouble(key, Double.NaN)
        if (!raw.isFinite()) return null
        return raw.toInt().coerceIn(min, max)
    }
}
