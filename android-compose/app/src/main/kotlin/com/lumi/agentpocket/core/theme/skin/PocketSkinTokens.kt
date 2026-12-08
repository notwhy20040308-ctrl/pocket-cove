package com.lumi.agentpocket

import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiPlatformColorTokens

internal enum class QuotaPresentation {
    BENTO_RINGS,
    EDITORIAL_LEDGER,
}

@Immutable
internal data class PocketSkinTokens(
    val skinId: String,
    val night: Boolean,
    val palette: String,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val accent: Color,
    val sealAccent: Color,
    val warn: Color,
    val live: Color,
    val danger: Color = Color(0xFFD94A54),
    val runningAccent: Color,
    val divider: Color,
    val cardBg: Color,
    val insetBg: Color,
    val badgeBacking: Color,
    val pillIdleBg: Color = badgeBacking,
    val canvasBg: Color = Color.Transparent,
    val modalBg: Color = cardBg,
    val onAccent: Color,
    val titleFont: FontFamily,
    val metaFont: FontFamily,
    val bodyFont: FontFamily,
    val topBarTitleSp: Float,
    val islandShape: Shape,
    val cardShape: Shape,
    val dialogShape: Shape = cardShape,
    val sheetTopCorner: Dp,
    val controlShape: Shape,
    val chipShape: Shape,
    val badgeShape: Shape,
    val inputShape: Shape,
    val floatingChrome: Boolean,
    val supportsLiveBackdrop: Boolean = floatingChrome,
    val chromeHorizontalMargin: Dp,
    val streamGutter: Dp,
    val streamPureReadingGutter: Dp,
    val streamItemSpacing: Dp,
    val homeSectionSpacing: Dp,
    val userBubbleMaxWidthFraction: Float = if (!floatingChrome) 1f else 0.86f,
    val sheetTopPaddingDp: Dp = if (!floatingChrome) 8.dp else 4.dp,
    val alignTucksByRole: Boolean,
    val userBubbleUnboxedAi: Boolean,
    val userMetadataInsideCard: Boolean,
    val showEditorialDateDividers: Boolean,
    val showEditorialDoubleRules: Boolean,
    val quotaLayout: QuotaPresentation,
    val connectedAccentOverride: Color? = null,
    val platforms: UiPlatformColorTokens = UiPlatformColorTokens(),
) {
    val connectedAccent: Color
        get() = connectedAccentOverride ?: run {
            val hue = GlassMaterialSource.resolve(night = false, palette = palette).accent
            val hasGreenPalette = hue.green > hue.red && hue.green > hue.blue
            when {
                !hasGreenPalette -> live
                night -> Color(0xFFD8BDF3)
                else -> Color(0xFF604077)
            }
        }

    fun platformAccent(agent: String): Color = platforms.forPlatform(agent)

    val scrimColor: Color
        get() = if (!floatingChrome) Color(0xFF14110E) else Color.Black

    fun softTint(tone: Color, strong: Boolean = false): Color {
        val alpha = when {
            strong && night -> 0.24f
            strong -> 0.16f
            night -> 0.18f
            else -> 0.11f
        }
        return tone.copy(alpha = alpha)
    }

    val accentSoftBg: Color get() = softTint(accent)
    val warnSoftBg: Color get() = softTint(warn)
    val liveSoftBg: Color get() = softTint(live)
    val dangerSoftBg: Color get() = softTint(danger)
}

internal val LocalPocketSkinTokens = staticCompositionLocalOf<PocketSkinTokens> {
    resolveGlassSkinTokens(night = false, palette = "mint")
}

internal fun resolveGlassSkinTokens(
    night: Boolean,
    palette: String,
    sdkInt: Int = Build.VERSION.SDK_INT,
): PocketSkinTokens = resolveGlassUiSkinTokens(
    night = night,
    palette = palette,
    sdkInt = sdkInt,
).toPocketSkinTokens()

internal fun resolvePaperSkinTokens(
    night: Boolean,
    palette: String = "mint",
): PocketSkinTokens = resolvePaperUiSkinTokens(
    night = night,
    palette = palette,
).toPocketSkinTokens()
