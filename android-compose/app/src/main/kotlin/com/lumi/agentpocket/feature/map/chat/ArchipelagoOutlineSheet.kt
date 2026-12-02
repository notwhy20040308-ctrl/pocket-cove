package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.lerp

@Composable
internal fun ArchipelagoOutlineSheet(
    state: ChatProjection,
    continuity: ChatContinuity,
    onToggleMapMode: () -> Unit,
    onJumpToUnloadedAnchor: (String, (Boolean) -> Unit) -> Unit,
    onLoadOlder: () -> Unit,
    onJump: (String?) -> Unit,
) {
    if (!continuity.showOutlineSheet.value) return
    val readingId = remember(continuity) { continuity.captureOutlinePosition() }
    val night = state.nightMode
    val palette = state.themePalette
    val dismiss = {
        continuity.outlineQuery.value = ""
        continuity.showOutlineSheet.value = false
    }
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val frostedBackdrop = if (tokens.paper) null else LocalContentBackdrop.current ?: LocalBgBackdrop.current
    StableGlassBottomSheet(
        onDismissRequest = dismiss,
        night = night,
        palette = palette,
        highLegibility = true,
        preset = GlassSheetPreset.DENSE_READER,
        frostedBackdrop = frostedBackdrop
    ) {
        OutlineContents(
            state = state, continuity = continuity, readingId = readingId, paper = false,
            ink = DreamColors.inkPrimary(night, palette),
            secondary = DreamColors.inkSecondary(night, palette),
            accent = lerp(DreamColors.themeAccent(palette, night), DreamColors.inkPrimary(night, palette), .42f),
            onDismiss = dismiss, onLoadOlder = onLoadOlder, onJumpToUnloadedAnchor = onJumpToUnloadedAnchor,
            onJump = { id ->
                if (state.useMapMode) onToggleMapMode()
                onJump(id)
            },
        )
    }
}
