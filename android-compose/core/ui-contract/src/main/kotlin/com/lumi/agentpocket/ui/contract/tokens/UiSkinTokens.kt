package com.lumi.agentpocket.ui.contract.tokens

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale

public enum class QuotaLayoutMode {
    BENTO_RINGS,
    EDITORIAL_LEDGER,
}

@Immutable
public data class UiPlatformColorTokens(
    val codex: Color = Color(0xFF28344B),
    val antigravity: Color = Color(0xFF2B72E8),
    val apm: Color = Color(0xFFC47A2C),
    val secondaryAccents: List<Color> = listOf(
        Color(0xFFD85B84),
        Color(0xFF3E689B),
    ),
) {
    public fun forPlatform(agent: String): Color {
        val key = agent.trim().lowercase(Locale.ROOT)
        return when (key) {
            "antigravity" -> antigravity
            "apm" -> apm
            "codex", "" -> codex
            else -> {
                if (secondaryAccents.isEmpty()) {
                    codex
                } else {
                    val idx = (key.hashCode() and 0x7FFFFFFF) % secondaryAccents.size
                    secondaryAccents[idx]
                }
            }
        }
    }
}

@Immutable
public data class UiColorTokens(
    val inkPrimary: Color,
    val inkSecondary: Color,
    val accent: Color,
    val sealAccent: Color,
    val warn: Color,
    val live: Color,
    val danger: Color,
    val runningAccent: Color,
    val divider: Color,
    val cardBg: Color,
    val insetBg: Color,
    val badgeBacking: Color,
    val pillIdleBg: Color,
    val canvasBg: Color,
    val modalBg: Color,
    val onAccent: Color,
    val connectedAccent: Color = live,
    val scrim: Color = Color(0x52000000),
    val platforms: UiPlatformColorTokens = UiPlatformColorTokens(),
) {
    public fun platformAccent(agent: String): Color = platforms.forPlatform(agent)

    public val scrimColor: Color get() = scrim.copy(alpha = 1f)

    public fun softTint(tone: Color, strong: Boolean = false): Color {
        val isDark = if (canvasBg.alpha > 0.01f) {
            (0.2126f * canvasBg.red + 0.7152f * canvasBg.green + 0.0722f * canvasBg.blue) < 0.35f
        } else {
            (0.2126f * inkPrimary.red + 0.7152f * inkPrimary.green + 0.0722f * inkPrimary.blue) > 0.5f
        }
        val alpha = when {
            strong && isDark -> 0.24f
            strong -> 0.16f
            isDark -> 0.18f
            else -> 0.11f
        }
        return tone.copy(alpha = alpha)
    }

    public val accentSoftBg: Color get() = softTint(accent)
    public val warnSoftBg: Color get() = softTint(warn)
    public val liveSoftBg: Color get() = softTint(live)
    public val dangerSoftBg: Color get() = softTint(danger)
}

@Immutable
public data class UiShapeTokens(
    val island: Shape,
    val card: Shape,
    val dialog: Shape,
    val sheetTopCorner: Dp,
    val control: Shape,
    val chip: Shape,
    val badge: Shape,
    val input: Shape,
)

@Immutable
public data class UiTypographyTokens(
    val titleFont: FontFamily,
    val metaFont: FontFamily,
    val bodyFont: FontFamily,
    val topBarTitleSp: Float,
)

@Immutable
public data class UiMetricsTokens(
    val chromeHorizontalMargin: Dp,
    val streamGutter: Dp,
    val streamPureReadingGutter: Dp,
    val streamItemSpacing: Dp,
    val homeSectionSpacing: Dp,
    val userBubbleMaxWidthFraction: Float,
    val sheetTopPadding: Dp,
)

@Immutable
public data class UiSkinCapabilities(
    val floatingChrome: Boolean,
    val supportsLiveBackdrop: Boolean,
    val alignTucksByRole: Boolean,
    val unboxedAssistantMessages: Boolean,
    val userMetadataInsideCard: Boolean,
    val showEditorialDateDividers: Boolean,
    val showEditorialDoubleRules: Boolean,
    val quotaLayout: QuotaLayoutMode,
)

@Immutable
public data class UiSkinTokens(
    val skinId: String,
    val night: Boolean,
    val palette: String,
    val colors: UiColorTokens,
    val shapes: UiShapeTokens,
    val typography: UiTypographyTokens,
    val metrics: UiMetricsTokens,
    val capabilities: UiSkinCapabilities,
)

public val FallbackUiSkinTokens: UiSkinTokens = UiSkinTokens(
    skinId = "default",
    night = false,
    palette = "mint",
    colors = UiColorTokens(
        inkPrimary = Color(0xFF0E1B24),
        inkSecondary = Color(0xFF4A5B68),
        accent = Color(0xFF137A5E),
        sealAccent = Color(0xFF137A5E),
        warn = Color(0xFFC8740A),
        live = Color(0xFF178B5E),
        danger = Color(0xFFC73838),
        runningAccent = Color(0xFF137A5E),
        divider = Color(0x260E1B24),
        cardBg = Color(0xF0FFFFFF),
        insetBg = Color(0x140E1B24),
        badgeBacking = Color(0x140E1B24),
        pillIdleBg = Color(0x140E1B24),
        canvasBg = Color(0xFFF6F8FA),
        modalBg = Color(0xFFFFFFFF),
        onAccent = Color.White,
        connectedAccent = Color(0xFF178B5E),
    ),
    shapes = UiShapeTokens(
        island = RoundedCornerShape(24.dp),
        card = RoundedCornerShape(16.dp),
        dialog = RoundedCornerShape(20.dp),
        sheetTopCorner = 24.dp,
        control = CircleShape,
        chip = RoundedCornerShape(999.dp),
        badge = RoundedCornerShape(999.dp),
        input = RoundedCornerShape(16.dp),
    ),
    typography = UiTypographyTokens(
        titleFont = FontFamily.Default,
        metaFont = FontFamily.Default,
        bodyFont = FontFamily.Default,
        topBarTitleSp = 14f,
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
        supportsLiveBackdrop = false,
        alignTucksByRole = false,
        unboxedAssistantMessages = false,
        userMetadataInsideCard = false,
        showEditorialDateDividers = false,
        showEditorialDoubleRules = false,
        quotaLayout = QuotaLayoutMode.BENTO_RINGS,
    ),
)

public val LocalUiSkinTokens = staticCompositionLocalOf { FallbackUiSkinTokens }
