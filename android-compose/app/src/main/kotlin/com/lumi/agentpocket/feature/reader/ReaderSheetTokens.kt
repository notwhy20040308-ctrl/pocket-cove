package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Immutable
internal data class ReaderSheetVisualTokens(
    val paper: Boolean,
    val night: Boolean,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val accent: Color,
    val hairlineBorder: Color,
    val viewportBg: Color,
    val gutterBg: Color,
    val gutterInk: Color,
    val badgeBg: Color,
    val badgeBorder: Color,
    val addedBg: Color,
    val addedAccent: Color,
    val removedBg: Color,
    val removedAccent: Color,
    val hunkBg: Color,
    val hunkInk: Color,
    val segmentTrackBg: Color,
    val segmentTrackBorder: Color,
    val segmentActiveBg: Color,
    val segmentActiveBorder: Color,
    val segmentActiveInk: Color,
    val actionButtonBg: Color,
    val glassSheetContainer: Color
)

/**
 * Skin-driven token resolver for [FileAndDiffReaderSheet].
 * Derives all colors strictly from [UiSkinTokens] with zero hardcoded hex palettes
 * or per-skin raw white alpha tables.
 */
@Composable
internal fun rememberReaderSheetTokens(): ReaderSheetVisualTokens {
    val skinTokens = LocalUiSkinTokens.current
    return remember(skinTokens) { resolveReaderSheetTokens(skinTokens) }
}

internal fun resolveReaderSheetTokens(
    tokens: UiSkinTokens
): ReaderSheetVisualTokens {
    val night = tokens.night
    val floating = tokens.capabilities.floatingChrome
    val ink = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val border = tokens.colors.divider
    val opaqueCard = tokens.colors.cardBg.copy(alpha = 1f)
    val addedBg = tokens.colors.softTint(tokens.colors.live, strong = !floating || !night).compositeOver(opaqueCard)
    val removedBg = tokens.colors.softTint(tokens.colors.danger, strong = !floating || !night).compositeOver(opaqueCard)
    val hunkBg = if (floating) tokens.colors.softTint(accent, strong = false) else tokens.colors.insetBg
    val segmentActiveBg = if (floating) {
        tokens.colors.softTint(accent, strong = true).compositeOver(opaqueCard)
    } else {
        tokens.colors.cardBg
    }
    // Leave glassSheetContainer Unspecified so AdaptiveBottomSheet / StableGlassBottomSheet owns
    // 100% of Liquid Glass modal frost & translucency instead of overriding it with an opaque wall.
    val frostedContainer = Color.Unspecified
    return ReaderSheetVisualTokens(
        paper = !floating,
        night = night,
        inkPrimary = ink,
        inkSecondary = inkSub,
        accent = accent,
        hairlineBorder = border,
        viewportBg = tokens.colors.cardBg,
        gutterBg = tokens.colors.insetBg.copy(alpha = if (night) 0.72f else 0.56f),
        gutterInk = inkSub.copy(alpha = if (night) 0.90f else 0.94f),
        badgeBg = tokens.colors.insetBg,
        badgeBorder = border,
        addedBg = addedBg,
        addedAccent = tokens.colors.live,
        removedBg = removedBg,
        removedAccent = tokens.colors.danger,
        hunkBg = hunkBg,
        hunkInk = inkSub,
        segmentTrackBg = tokens.colors.insetBg,
        segmentTrackBorder = border,
        segmentActiveBg = segmentActiveBg,
        segmentActiveBorder = accent.copy(alpha = if (floating) (if (night) 0.56f else 0.44f) else 1f),
        segmentActiveInk = accent,
        actionButtonBg = tokens.colors.pillIdleBg,
        glassSheetContainer = frostedContainer,
    )
}

internal fun resolveReaderSheetTokens(
    paper: Boolean,
    night: Boolean,
    palette: String
): ReaderSheetVisualTokens = resolveReaderSheetTokens(
    BuiltInSkinsBootstrap.resolveSkinTokens(
        editorialSurface = paper,
        night = night,
        palette = palette
    )
)
