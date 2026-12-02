package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
internal fun JournalOutlineSheet(
    state: ChatProjection,
    continuity: ChatContinuity,
    onJump: (String?) -> Unit,
    onJumpToUnloadedAnchor: (String, (Boolean) -> Unit) -> Unit,
    onLoadOlder: () -> Unit,
) {
    if (!continuity.showOutlineSheet.value) return
    val readingId = remember(continuity) { continuity.captureOutlinePosition() }
    val night = state.nightMode
    val palette = state.themePalette
    val dismiss = {
        continuity.outlineQuery.value = ""
        continuity.showOutlineSheet.value = false
    }
    JournalBottomSheet(onDismissRequest = dismiss, night = night, palette = palette) {
        OutlineContents(
            state = state, continuity = continuity, readingId = readingId, paper = true,
            ink = JournalPaper.ink(night),
            secondary = JournalPaper.inkMuted(night),
            accent = JournalPaper.stamp(palette, night),
            onDismiss = dismiss, onLoadOlder = onLoadOlder, onJumpToUnloadedAnchor = onJumpToUnloadedAnchor,
            onJump = onJump,
        )
    }
}
