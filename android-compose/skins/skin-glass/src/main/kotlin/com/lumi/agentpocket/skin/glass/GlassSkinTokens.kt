package com.lumi.agentpocket.skin.glass

import android.os.Build
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.ui.contract.tokens.QuotaLayoutMode
import com.lumi.agentpocket.ui.contract.tokens.UiColorTokens
import com.lumi.agentpocket.ui.contract.tokens.UiMetricsTokens
import com.lumi.agentpocket.ui.contract.tokens.UiPlatformColorTokens
import com.lumi.agentpocket.ui.contract.tokens.UiShapeTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinCapabilities
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiTypographyTokens

private val GlassLiveColor = Color(0xFF1E9B72)
private val GlassWarnColor = Color(0xFFD9822B)
private val GlassDangerColor = Color(0xFFD94A54)

private val GlassAnalyticShapes = UiShapeTokens(
    island = RoundedCornerShape(24.dp),
    card = RoundedCornerShape(20.dp),
    dialog = RoundedCornerShape(22.dp),
    sheetTopCorner = 28.dp,
    control = CircleShape,
    chip = CircleShape,
    badge = CircleShape,
    input = RoundedCornerShape(18.dp),
)

private val GlassSquircleShapes = UiShapeTokens(
    island = ContinuousRoundedRectangle(24.dp),
    card = ContinuousRoundedRectangle(20.dp),
    dialog = ContinuousRoundedRectangle(22.dp),
    sheetTopCorner = 28.dp,
    control = CircleShape,
    chip = ContinuousCapsule,
    badge = ContinuousCapsule,
    input = ContinuousRoundedRectangle(18.dp),
)

internal fun glassThemeAccent(palette: String, night: Boolean): Color =
    GlassMaterialSource.resolve(night = night, palette = palette).accent

internal fun glassHasGreenPalette(palette: String): Boolean {
    val hue = glassThemeAccent(palette = palette, night = false)
    return hue.green > hue.red && hue.green > hue.blue
}

internal fun glassRunningAccent(palette: String, night: Boolean): Color =
    if (glassHasGreenPalette(palette)) {
        if (night) Color(0xFFFFCF93) else Color(0xFF253E78)
    } else {
        if (night) Color(0xFF8EE6C4) else Color(0xFF12563C)
    }

internal fun glassConnectedAccent(palette: String, night: Boolean, live: Color = GlassLiveColor): Color =
    when {
        !glassHasGreenPalette(palette) -> live
        night -> Color(0xFFD8BDF3)
        else -> Color(0xFF604077)
    }

internal fun glassInkPrimary(night: Boolean, palette: String): Color {
    val base = when {
        night -> Color(0xFFF5F8FC)
        palette == "cream" -> Color(0xFF1E130B)
        palette == "sky" || palette == GlassSkinManifest.RIVER -> Color(0xFF0B1522)
        palette == "snowglobe" -> Color(0xFF0C1A28)
        else -> Color(0xFF0A1F1A)
    }
    return GlassLiveOverrides.applyInkPrimary(base, night = night, palette = palette)
}

internal fun glassInkSecondary(night: Boolean, palette: String): Color {
    val base = glassInkPrimary(night = night, palette = palette).copy(alpha = if (night) 0.72f else 0.70f)
    return GlassLiveOverrides.applyInkSecondary(base, night = night, palette = palette)
}

/**
 * Orthogonal Material Physics shared identically across Phone & Pad and across all palettes
 * for the Liquid Glass skin (so every card, floating bar, dialog, drawer, and bubble obeys
 * one coherent optical language).
 */
@Immutable
public data class GlassMaterialPhysics(
    val topSheenAlpha: Float,
    val sheetTopSheenAlpha: Float,
    val sheetRimHighlightAlpha: Float,
    val dialogWindowBlurDp: Float,
    val dialogFrostedAlpha: Float,
    val dialogOpaqueFallbackAlpha: Float,
)

/**
 * Single authoritative optical material recipe for the Liquid Glass skin, decomposed into:
 * 1. [physics]: shared glass optics across devices & palettes.
 * 2. Independent Day vs Night color schemes per palette (`mint` / `sky` / `cream`), so tuning
 *    any Night color (backdrop, cards, dialogs, AI/user bubbles, accent) NEVER leaks into Day mode,
 *    and every layer (outer wallpaper, modals, drawers, cards, pills, bubbles) stays inside ONE
 *    cohesive hue family with zero black-card-inside-blue-frame clash.
 */
@Immutable
public data class GlassMaterialRecipe(
    val night: Boolean,
    val palette: String,
    val physics: GlassMaterialPhysics,
    val accent: Color,
    val userBubbleAccent: Color,
    val bodyTop: Color,
    val bodyMid: Color,
    val bodyBottom: Color,
    val cardBg: Color,
    val insetBg: Color,
    val pillIdleBg: Color,
    val pillActiveBg: Color,
    val floatingIslandCore: Color,
    val sheetTop: Color,
    val sheetMid: Color,
    val sheetBottom: Color,
    val sheetSolid: Color,
    val assistantBubbleTop: Color,
    val assistantBubbleMid: Color,
    val assistantBubbleBottom: Color,
    val shellPaneBg: Color,
    val shellPaneElevatedBg: Color,
    val rimColor: Color,
    val borderColor: Color,
    val backdropBaseTop: Color,
    val backdropBaseMid: Color,
    val backdropBaseBottom: Color,
    val backdropOrbPrimary: Color,
    val backdropOrbSecondary: Color,
    val backdropOrbWarm: Color,
    val backdropOrbDeep: Color,
    val backdropSheen: Color,
) {
    public val topSheenAlpha: Float get() = physics.topSheenAlpha
    public val sheetTopSheenAlpha: Float get() = physics.sheetTopSheenAlpha
    public val sheetRimHighlightAlpha: Float get() = physics.sheetRimHighlightAlpha
}

public object GlassMaterialSource {
    private val nightPhysics = GlassMaterialPhysics(
        topSheenAlpha = 0.135f,
        sheetTopSheenAlpha = 0.145f,
        sheetRimHighlightAlpha = 0.48f,
        dialogWindowBlurDp = 22f,
        dialogFrostedAlpha = 0.80f,
        dialogOpaqueFallbackAlpha = 0.94f,
    )

    private val dayPhysics = GlassMaterialPhysics(
        topSheenAlpha = 0.14f,
        sheetTopSheenAlpha = 0.18f,
        sheetRimHighlightAlpha = 0.58f,
        dialogWindowBlurDp = 20f,
        dialogFrostedAlpha = 0.80f,
        dialogOpaqueFallbackAlpha = 0.94f,
    )

    public fun resolve(night: Boolean, palette: String = "mint"): GlassMaterialRecipe {
        val base = when {
            palette == GlassSkinManifest.RIVER && night -> resolveNight("sky").copy(
                palette = palette, accent = Color(0xFF95C8FF), userBubbleAccent = Color(0xFF293263),
                backdropBaseTop = Color(0xFF090E2A), backdropBaseMid = Color(0xFF171B44),
                backdropBaseBottom = Color(0xFF080F2B),
            )
            palette == GlassSkinManifest.RIVER -> resolveDay("sky").copy(
                palette = palette, accent = Color(0xFF4651BF), userBubbleAccent = Color(0xFF4651BF),
                backdropBaseTop = Color(0xFFE1E8FF), backdropBaseMid = Color(0xFFDBF0FF),
                backdropBaseBottom = Color(0xFFE8E3FF),
            )
            night -> resolveNight(palette)
            else -> resolveDay(palette)
        }
        return GlassLiveOverrides.applyRecipe(base)
    }

    /**
     * Calm, deep, low-saturation Carbon Obsidian night palette (P-2OL), with a brighter airy
     * sapphire-crystal recipe for the seasonal `snowglobe` palette so cards feel translucent and festive.
     */
    private fun resolveNight(palette: String): GlassMaterialRecipe {
        val snowglobe = palette == "snowglobe"
        val top = if (snowglobe) Color(0xFF1E3250) else Color(0xFF15181E)
        val mid = if (snowglobe) Color(0xFF14243D) else Color(0xFF0E1116)
        val bottom = if (snowglobe) Color(0xFF192B47) else Color(0xFF12151B)
        val rim = if (snowglobe) Color(0xFFEAF5FF) else Color(0xFFD4DAE4)
        val accent = when (palette) {
            "sky" -> Color(0xFF2B62C2)
            "cream" -> Color(0xFFA45542)
            "snowglobe" -> Color(0xFF56B8FF)
            else -> Color(0xFF1A7C62)
        }
        val userBubble = when (palette) {
            "sky" -> Color(0xFF1B2433)
            "cream" -> Color(0xFF261E1D)
            "snowglobe" -> Color(0xFF1C3B62)
            else -> Color(0xFF182422)
        }
        val baseTop = if (snowglobe) Color(0xFF0D2042) else Color(0xFF04060A)
        val baseMid = if (snowglobe) Color(0xFF163460) else Color(0xFF070A10)
        val baseBot = if (snowglobe) Color(0xFF192A4C) else Color(0xFF05070B)
        val orb1 = if (snowglobe) Color(0xFF3E88D4) else Color(0xFF20304C)
        val orb2 = if (snowglobe) Color(0xFF2E6CB8) else Color(0xFF18243B)
        val orb3 = if (snowglobe) Color(0xFFD4A458) else Color(0xFF262640)
        val orb4 = if (snowglobe) Color(0xFF8C4664) else Color(0xFF141D30)
        val sheen = if (snowglobe) Color(0xFFC8E6FF) else Color(0xFF5D7090)
        return GlassMaterialRecipe(
            night = true,
            palette = palette,
            physics = nightPhysics,
            accent = accent,
            userBubbleAccent = userBubble,
            bodyTop = top,
            bodyMid = mid,
            bodyBottom = bottom,
            cardBg = mid.copy(alpha = 0.62f),
            insetBg = baseTop.copy(alpha = 0.68f),
            pillIdleBg = top.copy(alpha = 0.60f),
            pillActiveBg = top.copy(alpha = 0.84f),
            floatingIslandCore = mid.copy(alpha = 0.80f),
            sheetTop = top.copy(alpha = 0.82f),
            sheetMid = mid.copy(alpha = 0.78f),
            sheetBottom = bottom.copy(alpha = 0.84f),
            sheetSolid = mid.copy(alpha = 0.92f),
            assistantBubbleTop = top,
            assistantBubbleMid = mid,
            assistantBubbleBottom = bottom,
            shellPaneBg = baseMid.copy(alpha = 0.64f),
            shellPaneElevatedBg = mid.copy(alpha = 0.94f),
            rimColor = rim,
            borderColor = rim.copy(alpha = 0.22f),
            backdropBaseTop = baseTop,
            backdropBaseMid = baseMid,
            backdropBaseBottom = baseBot,
            backdropOrbPrimary = orb1,
            backdropOrbSecondary = orb2,
            backdropOrbWarm = orb3,
            backdropOrbDeep = orb4,
            backdropSheen = sheen,
        )
    }

    /**
     * Independent Daylight Sculpted Crystal scheme per palette (`mint` / `sky` / `cream`).
     */
    private fun resolveDay(palette: String): GlassMaterialRecipe {
        val accent = when (palette) {
            "sky" -> Color(0xFF1A6CF0)
            "cream" -> Color(0xFFC86442)
            "snowglobe" -> Color(0xFFB43A48)
            else -> Color(0xFF188668)
        }
        val sheetTopRgb = when (palette) {
            "cream" -> Color(0xFFFFF7EC)
            "sky" -> Color(0xFFEDF6FF)
            "snowglobe" -> Color(0xFFEDF6FE)
            else -> Color(0xFFEAFBF5)
        }
        val sheetMidRgb = when (palette) {
            "cream" -> Color(0xFFFDF0DF)
            "sky" -> Color(0xFFE2F0FF)
            "snowglobe" -> Color(0xFFE4F0FC)
            else -> Color(0xFFDDF7EE)
        }
        val sheetBotRgb = when (palette) {
            "cream" -> Color(0xFFFFF4E6)
            "sky" -> Color(0xFFE9F4FF)
            "snowglobe" -> Color(0xFFF7EFE9)
            else -> Color(0xFFE7F9F3)
        }
        val sheetSolidRgb = when (palette) {
            "cream" -> Color(0xFFFFF8EE)
            "sky" -> Color(0xFFF0F8FF)
            "snowglobe" -> Color(0xFFF1F7FE)
            else -> Color(0xFFEDFCF7)
        }
        val (bgTop, bgMid, bgBot) = when (palette) {
            "sky" -> arrayOf(Color(0xFFABD0FA), Color(0xFFEAF2FF), Color(0xFFCFD6FA))
            "cream" -> arrayOf(Color(0xFFF6C6A0), Color(0xFFFFF5E8), Color(0xFFEDB69B))
            "snowglobe" -> arrayOf(Color(0xFF8EC6F0), Color(0xFFD6EBFA), Color(0xFFF2DEC9))
            else -> arrayOf(Color(0xFF95DFC8), Color(0xFFD6F6EB), Color(0xFF83C8DC))
        }
        return GlassMaterialRecipe(
            night = false,
            palette = palette,
            physics = dayPhysics,
            accent = accent,
            userBubbleAccent = accent,
            bodyTop = Color.White,
            bodyMid = Color.White,
            bodyBottom = Color(0xFFF8FAFC),
            cardBg = Color.White.copy(alpha = 0.42f),
            insetBg = Color.White.copy(alpha = 0.16f),
            pillIdleBg = Color.White.copy(alpha = 0.36f),
            pillActiveBg = Color.White.copy(alpha = 0.78f),
            floatingIslandCore = Color.White.copy(alpha = 0.82f),
            sheetTop = sheetTopRgb.copy(alpha = 0.81f),
            sheetMid = sheetMidRgb.copy(alpha = 0.79f),
            sheetBottom = sheetBotRgb.copy(alpha = 0.83f),
            sheetSolid = sheetSolidRgb.copy(alpha = 0.82f),
            assistantBubbleTop = Color.White,
            assistantBubbleMid = Color.White,
            assistantBubbleBottom = Color(0xFFF6FAFF),
            shellPaneBg = Color(0xFFF6FAFF).copy(alpha = 0.38f),
            shellPaneElevatedBg = Color(0xFFF6FAFF).copy(alpha = 0.94f),
            rimColor = Color.White,
            borderColor = lerp(Color.White, bgMid, 0.22f).copy(alpha = 0.38f),
            backdropBaseTop = bgTop,
            backdropBaseMid = bgMid,
            backdropBaseBottom = bgBot,
            backdropOrbPrimary = accent,
            backdropOrbSecondary = accent,
            backdropOrbWarm = sheetTopRgb,
            backdropOrbDeep = sheetBotRgb,
            backdropSheen = Color.White,
        )
    }
}

internal fun glassCardColor(night: Boolean): Color =
    GlassMaterialSource.resolve(night = night).cardBg

internal fun glassInsetColor(night: Boolean): Color =
    GlassMaterialSource.resolve(night = night).insetBg

internal fun glassPillIdleColor(night: Boolean): Color =
    GlassMaterialSource.resolve(night = night).pillIdleBg

internal fun glassBorderColor(night: Boolean): Color =
    GlassMaterialSource.resolve(night = night).borderColor

internal fun glassSheetColor(night: Boolean, palette: String): Color =
    GlassMaterialSource.resolve(night = night, palette = palette).sheetSolid

/**
 * Authoritative Liquid Glass skin token resolver.
 *
 * On API < 33, emits hardware analytic [RoundedCornerShape] / [CircleShape] instead of
 * [ContinuousRoundedRectangle] / [ContinuousCapsule] so HWUI stays on drawRRect/clipRRect
 * fast-paths and avoids CPU path tessellation.
 */
public fun resolveGlassUiSkinTokens(
    night: Boolean,
    palette: String,
    sdkInt: Int = Build.VERSION.SDK_INT,
): UiSkinTokens {
    val accent = glassThemeAccent(palette = palette, night = night)
    val useContinuousSquircle = sdkInt >= Build.VERSION_CODES.TIRAMISU
    val cardBg = glassCardColor(night)
    val pillIdleBg = glassPillIdleColor(night)
    return UiSkinTokens(
        skinId = GlassSkinManifest.SKIN_ID,
        night = night,
        palette = palette,
        colors = UiColorTokens(
            inkPrimary = glassInkPrimary(night = night, palette = palette),
            inkSecondary = glassInkSecondary(night = night, palette = palette),
            accent = accent,
            sealAccent = accent,
            warn = GlassWarnColor,
            live = GlassLiveColor,
            danger = GlassDangerColor,
            runningAccent = glassRunningAccent(palette = palette, night = night),
            divider = glassBorderColor(night),
            cardBg = cardBg,
            insetBg = glassInsetColor(night),
            badgeBacking = pillIdleBg,
            pillIdleBg = pillIdleBg,
            canvasBg = Color.Transparent,
            modalBg = cardBg,
            onAccent = Color.White,
            connectedAccent = glassConnectedAccent(palette = palette, night = night, live = GlassLiveColor),
            platforms = UiPlatformColorTokens(
                codex = Color(0xFF28344B),
                antigravity = Color(0xFF2B72E8),
                apm = Color(0xFFC47A2C),
                secondaryAccents = listOf(
                    Color(0xFFD85B84),
                    Color(0xFF3E689B),
                ),
            ),
        ),
        shapes = if (useContinuousSquircle) GlassSquircleShapes else GlassAnalyticShapes,
        typography = UiTypographyTokens(
            titleFont = FontFamily.Default,
            metaFont = FontFamily.Default,
            bodyFont = FontFamily.Default,
            topBarTitleSp = 13.5f,
        ),
        metrics = UiMetricsTokens(
            chromeHorizontalMargin = 12.dp,
            streamGutter = 12.dp,
            streamPureReadingGutter = 14.dp,
            streamItemSpacing = 12.dp,
            homeSectionSpacing = 14.dp,
            userBubbleMaxWidthFraction = 0.86f,
            sheetTopPadding = 4.dp,
        ),
        capabilities = UiSkinCapabilities(
            floatingChrome = true,
            supportsLiveBackdrop = true,
            alignTucksByRole = false,
            unboxedAssistantMessages = false,
            userMetadataInsideCard = false,
            showEditorialDateDividers = false,
            showEditorialDoubleRules = false,
            quotaLayout = QuotaLayoutMode.BENTO_RINGS,
        ),
    )
}
