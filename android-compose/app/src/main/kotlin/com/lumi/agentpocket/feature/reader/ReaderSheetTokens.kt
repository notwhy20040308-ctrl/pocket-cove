package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver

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
 * Derives all colors strictly from [PocketSkinTokens] with zero hardcoded hex palettes
 * or per-skin raw white alpha tables.
 */
@Composable
internal fun rememberReaderSheetTokens(): ReaderSheetVisualTokens {
    val skinTokens = LocalPocketSkinTokens.current
    return remember(skinTokens) { resolveReaderSheetTokens(skinTokens) }
}

internal fun resolveReaderSheetTokens(
    tokens: PocketSkinTokens
): ReaderSheetVisualTokens {
    val night = tokens.night
    val floating = tokens.floatingChrome
    val ink = tokens.inkPrimary
    val inkSub = tokens.inkSecondary
    val accent = tokens.accent
    val border = tokens.divider
    val opaqueCard = tokens.cardBg.copy(alpha = 1f)
    val opaqueModal = tokens.modalBg.copy(alpha = 1f)
    val addedBg = tokens.softTint(tokens.live, strong = !floating || !night).compositeOver(opaqueCard)
    val removedBg = tokens.softTint(tokens.danger, strong = !floating || !night).compositeOver(opaqueCard)
    val hunkBg = if (floating) tokens.softTint(accent, strong = false) else tokens.insetBg
    val segmentActiveBg = if (floating) {
        tokens.softTint(accent, strong = true).compositeOver(opaqueCard)
    } else {
        tokens.cardBg
    }
    val frostedContainer = if (floating) {
        accent.copy(alpha = if (night) 0.04f else 0.05f)
            .compositeOver(opaqueModal)
            .copy(alpha = if (night) 0.95f else 0.96f)
    } else {
        Color.Unspecified
    }
    return ReaderSheetVisualTokens(
        paper = !floating,
        night = night,
        inkPrimary = ink,
        inkSecondary = inkSub,
        accent = accent,
        hairlineBorder = border,
        viewportBg = tokens.cardBg,
        gutterBg = tokens.insetBg.copy(alpha = if (night) 0.72f else 0.56f),
        gutterInk = inkSub.copy(alpha = if (night) 0.90f else 0.94f),
        badgeBg = tokens.insetBg,
        badgeBorder = border,
        addedBg = addedBg,
        addedAccent = tokens.live,
        removedBg = removedBg,
        removedAccent = tokens.danger,
        hunkBg = hunkBg,
        hunkInk = inkSub,
        segmentTrackBg = tokens.insetBg,
        segmentTrackBorder = border,
        segmentActiveBg = segmentActiveBg,
        segmentActiveBorder = accent.copy(alpha = if (floating) (if (night) 0.56f else 0.44f) else 1f),
        segmentActiveInk = accent,
        actionButtonBg = tokens.pillIdleBg,
        glassSheetContainer = frostedContainer,
    )
}

internal fun resolveReaderSheetTokens(
    paper: Boolean,
    night: Boolean,
    palette: String
): ReaderSheetVisualTokens = resolveReaderSheetTokens(
    PocketSkinRegistry.resolveLegacySkinTokens(
        editorialSurface = paper,
        night = night,
        palette = palette
    )
)
