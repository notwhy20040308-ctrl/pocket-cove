package com.lumi.agentpocket.skin.paper

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.tokens.QuotaLayoutMode
import com.lumi.agentpocket.ui.contract.tokens.UiColorTokens
import com.lumi.agentpocket.ui.contract.tokens.UiMetricsTokens
import com.lumi.agentpocket.ui.contract.tokens.UiPlatformColorTokens
import com.lumi.agentpocket.ui.contract.tokens.UiShapeTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinCapabilities
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiTypographyTokens

/**
 * Single authoritative material recipe for the Paper Journal skin.
 * Every stationery sheet, folio card, editorial note, rule, seal, and platform ink reads
 * directly from [PaperMaterialSource] so changing one color updates all controls in lockstep.
 */
@Immutable
public data class PaperMaterialRecipe(
    val page: Color,
    val card: Color,
    val note: Color,
    val noteEdge: Color,
    val noteHighlight: Color,
    val tape: Color,
    val inset: Color,
    val folderTabIdle: Color,
    val folio: Color,
    val ink: Color,
    val inkMuted: Color,
    val rule: Color,
    val ruleStrong: Color,
    val vermilion: Color,
    val warn: Color,
    val pine: Color,
    val blue: Color,
    val onSeal: Color,
    val shadowInk: Color,
    val shadow: Color,
    val cutLight: Color,
    val platforms: UiPlatformColorTokens,
) {
    public fun stamp(palette: String): Color = when (palette) {
        "sky" -> blue
        "cream" -> vermilion
        else -> pine
    }
}

public object PaperMaterialSource {
    private val dayRecipe = PaperMaterialRecipe(
        page = Color(0xFFF6F1E5),
        card = Color(0xFFFBF8F1),
        note = Color(0xFFF0E4CD),
        noteEdge = Color(0xFFC5A675),
        noteHighlight = Color(0xFFF8EED7),
        tape = Color(0xFFD5B176),
        inset = Color(0xFFEBE2CE),
        folderTabIdle = Color(0xFFE5DAC4),
        folio = Color(0xFFEFE9DD),
        ink = Color(0xFF231E19),
        inkMuted = Color(0xFF62574B),
        rule = Color(0xFFD5C8B3),
        ruleStrong = Color(0xFF3B3229),
        vermilion = Color(0xFF903A2A),
        warn = Color(0xFF77440F),
        pine = Color(0xFF1B5E42),
        blue = Color(0xFF27537A),
        onSeal = Color(0xFFFFFCF3),
        shadowInk = Color(0xFF4D3D28),
        shadow = Color(0xFF4D3D28).copy(alpha = 0.12f),
        cutLight = Color(0xFFFFFCF3).copy(alpha = 0.30f),
        platforms = UiPlatformColorTokens(
            codex = Color(0xFF343C4A),
            antigravity = Color(0xFF27537A),
            apm = Color(0xFF9C5D22),
            secondaryAccents = listOf(
                Color(0xFFA64362),
                Color(0xFF335B96),
            ),
        ),
    )

    private val nightRecipe = PaperMaterialRecipe(
        page = Color(0xFF1A1714),
        card = Color(0xFF231F1B),
        note = Color(0xFF332C24),
        noteEdge = Color(0xFF745A3E),
        noteHighlight = Color(0xFF423527),
        tape = Color(0xFFA67F52),
        inset = Color(0xFF201C18),
        folderTabIdle = Color(0xFF26211B),
        folio = Color(0xFF29241F),
        ink = Color(0xFFEFE7DA),
        inkMuted = Color(0xFFB6A998),
        rule = Color(0xFF3C342B),
        ruleStrong = Color(0xFFCBBBA4),
        vermilion = Color(0xFFEDA28B),
        warn = Color(0xFFE5BA83),
        pine = Color(0xFF7BC49F),
        blue = Color(0xFF94BDE1),
        onSeal = Color(0xFF231E19),
        shadowInk = Color(0xFF080706),
        shadow = Color(0xFF080706).copy(alpha = 0.55f),
        cutLight = Color(0xFFFFFCF3).copy(alpha = 0.09f),
        platforms = UiPlatformColorTokens(
            codex = Color(0xFFC8BEAE),
            antigravity = Color(0xFF94BDE1),
            apm = Color(0xFFE3B176),
            secondaryAccents = listOf(
                Color(0xFFE591AA),
                Color(0xFF8EB8F0),
            ),
        ),
    )

    public fun resolve(night: Boolean): PaperMaterialRecipe =
        if (night) nightRecipe else dayRecipe
}

internal object PaperPalette {
    fun page(night: Boolean): Color = PaperMaterialSource.resolve(night).page
    fun card(night: Boolean): Color = PaperMaterialSource.resolve(night).card
    fun inset(night: Boolean): Color = PaperMaterialSource.resolve(night).inset
    fun folio(night: Boolean): Color = PaperMaterialSource.resolve(night).folio
    fun ink(night: Boolean): Color = PaperMaterialSource.resolve(night).ink
    fun inkMuted(night: Boolean): Color = PaperMaterialSource.resolve(night).inkMuted
    fun rule(night: Boolean): Color = PaperMaterialSource.resolve(night).rule
    fun ruleStrong(night: Boolean): Color = PaperMaterialSource.resolve(night).ruleStrong
    fun vermilion(night: Boolean): Color = PaperMaterialSource.resolve(night).vermilion
    fun warn(night: Boolean): Color = PaperMaterialSource.resolve(night).warn
    fun pine(night: Boolean): Color = PaperMaterialSource.resolve(night).pine
    fun blue(night: Boolean): Color = PaperMaterialSource.resolve(night).blue
    fun onSeal(night: Boolean): Color = PaperMaterialSource.resolve(night).onSeal
    fun shadowInk(night: Boolean): Color = PaperMaterialSource.resolve(night).shadowInk
    fun shadow(night: Boolean): Color = PaperMaterialSource.resolve(night).shadow
    fun cutLight(night: Boolean): Color = PaperMaterialSource.resolve(night).cutLight

    fun stamp(palette: String, night: Boolean): Color = PaperMaterialSource.resolve(night).stamp(palette)

    fun hasGreenPalette(palette: String): Boolean = palette != "sky" && palette != "cream"

    fun runningAccent(palette: String, night: Boolean): Color =
        if (hasGreenPalette(palette)) {
            if (night) Color(0xFFFFCF93) else Color(0xFF253E78)
        } else {
            if (night) Color(0xFF8EE6C4) else Color(0xFF12563C)
        }

    fun connectedAccent(palette: String, night: Boolean, live: Color): Color =
        when {
            !hasGreenPalette(palette) -> live
            night -> Color(0xFFD8BDF3)
            else -> Color(0xFF604077)
        }
}

private val PaperShapes = UiShapeTokens(
    island = RoundedCornerShape(0.dp),
    card = RoundedCornerShape(6.dp),
    dialog = RoundedCornerShape(14.dp),
    sheetTopCorner = 14.dp,
    control = RoundedCornerShape(6.dp),
    chip = RoundedCornerShape(5.dp),
    badge = RoundedCornerShape(4.dp),
    input = RoundedCornerShape(6.dp),
)

/**
 * Authoritative Paper Journal skin token resolver.
 * Strictly zero live backdrop / zero optical glass dependency.
 */
public fun resolvePaperUiSkinTokens(
    night: Boolean,
    palette: String = "mint",
): UiSkinTokens {
    val cardBg = PaperPalette.card(night)
    val live = PaperPalette.pine(night)
    val vermilion = PaperPalette.vermilion(night)
    return UiSkinTokens(
        skinId = PaperSkinManifest.SKIN_ID,
        night = night,
        palette = palette,
        colors = UiColorTokens(
            inkPrimary = PaperPalette.ink(night),
            inkSecondary = PaperPalette.inkMuted(night),
            accent = PaperPalette.stamp(palette = palette, night = night),
            sealAccent = vermilion,
            warn = PaperPalette.warn(night),
            live = live,
            danger = vermilion,
            runningAccent = PaperPalette.runningAccent(palette = palette, night = night),
            divider = PaperPalette.rule(night),
            cardBg = cardBg,
            insetBg = PaperPalette.inset(night),
            badgeBacking = PaperPalette.folio(night),
            pillIdleBg = cardBg,
            canvasBg = PaperPalette.page(night),
            modalBg = cardBg,
            onAccent = PaperPalette.onSeal(night),
            connectedAccent = PaperPalette.connectedAccent(palette = palette, night = night, live = live),
            scrim = Color(0x5214110E),
            platforms = PaperMaterialSource.resolve(night).platforms,
        ),
        shapes = PaperShapes,
        typography = UiTypographyTokens(
            titleFont = FontFamily.Serif,
            metaFont = FontFamily.Monospace,
            bodyFont = FontFamily.Default,
            topBarTitleSp = 17f,
        ),
        metrics = UiMetricsTokens(
            chromeHorizontalMargin = 0.dp,
            streamGutter = 16.dp,
            streamPureReadingGutter = 18.dp,
            streamItemSpacing = 14.dp,
            homeSectionSpacing = 16.dp,
            userBubbleMaxWidthFraction = 1f,
            sheetTopPadding = 8.dp,
        ),
        capabilities = UiSkinCapabilities(
            floatingChrome = false,
            supportsLiveBackdrop = false,
            alignTucksByRole = true,
            unboxedAssistantMessages = true,
            userMetadataInsideCard = true,
            showEditorialDateDividers = true,
            showEditorialDoubleRules = true,
            quotaLayout = QuotaLayoutMode.EDITORIAL_LEDGER,
        ),
    )
}
