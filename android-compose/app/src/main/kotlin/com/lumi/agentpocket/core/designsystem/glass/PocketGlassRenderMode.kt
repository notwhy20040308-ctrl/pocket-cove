package com.lumi.agentpocket

import android.os.Build
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale

/**
 * 3-tier hardware GPU budget classification for Liquid Glass surfaces:
 * - [FULL_OPTICAL]: Live Kyant `layerBackdrop` + `drawBackdrop` (vibrancy, blur, SDF lens refraction)
 *   on Android 13+ phones (full optical quality) and Android 13+ tablets (downscaled optical budget
 *   in BALANCED mode with reduced blur radius, `depthEffect = false`, and no full-screen `windowBlur`).
 * - [LIGHTWEIGHT_FROST]: High-FPS cached Canvas luminous translucent crystal glaze (`0.80f–0.84f` dome
 *   gradient, top skylight specular sheen, Beer-Lambert edge tint, Fresnel rim; zero full-screen FBO passes).
 * - [ZERO_GLASS]: Pure Paper Journal skin — zero backdrop capture, zero glass shader invocations.
 */
enum class PocketGlassRenderMode {
    FULL_OPTICAL,
    LIGHTWEIGHT_FROST,
    ZERO_GLASS
}

/**
 * User-selectable Liquid Glass rendering quality preference persisted in
 * [com.lumi.agentpocket.core.theme.AppDisplayPrefsStore].
 */
enum class GlassQualityPreference(val wireValue: String) {
    AUTO("auto"),
    FULL("full"),
    SMOOTH("smooth");

    companion object {
        fun fromWire(raw: String?): GlassQualityPreference {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == normalized } ?: AUTO
        }
    }
}

internal val LocalGlassRenderMode = staticCompositionLocalOf { PocketGlassRenderMode.FULL_OPTICAL }

internal const val LIGHTWEIGHT_FROST_PIXEL_THRESHOLD = 2_800_000L
internal const val LIGHTWEIGHT_FROST_TABLET_SW_DP = 600

/**
 * Pure deterministic resolver for [PocketGlassRenderMode].
 * - Skins without live backdrop support ALWAYS resolve to [PocketGlassRenderMode.ZERO_GLASS].
 * - [GlassQualityPreference.FULL] forces [PocketGlassRenderMode.FULL_OPTICAL].
 * - [GlassQualityPreference.SMOOTH] forces [PocketGlassRenderMode.LIGHTWEIGHT_FROST].
 * - [GlassQualityPreference.AUTO] enables [PocketGlassRenderMode.FULL_OPTICAL] on Android 13+
 *   (API >= 33, where AGSL backdrop refraction + RenderEffect blur are fully supported),
 *   and uses zero-FBO [PocketGlassRenderMode.LIGHTWEIGHT_FROST] on API < 33 devices (e.g. HarmonyOS / Android 12
 *   tablets) so they never waste 50% GPU frame budget on ineffective offscreen captures.
 */
internal fun resolvePocketGlassRenderMode(
    supportsLiveBackdrop: Boolean,
    preference: GlassQualityPreference,
    sdkInt: Int = Build.VERSION.SDK_INT,
    screenWidthPx: Int,
    screenHeightPx: Int,
    smallestScreenWidthDp: Int = 0
): PocketGlassRenderMode {
    if (!supportsLiveBackdrop) return PocketGlassRenderMode.ZERO_GLASS
    return when (preference) {
        GlassQualityPreference.FULL -> PocketGlassRenderMode.FULL_OPTICAL
        GlassQualityPreference.SMOOTH -> PocketGlassRenderMode.LIGHTWEIGHT_FROST
        GlassQualityPreference.AUTO -> {
            if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
                PocketGlassRenderMode.LIGHTWEIGHT_FROST
            } else {
                PocketGlassRenderMode.FULL_OPTICAL
            }
        }
    }
}
