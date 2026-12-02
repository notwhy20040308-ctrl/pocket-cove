package com.lumi.agentpocket

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun LazyListScope.globalChangeEntries(
    state: DirectoryProjection,
    tokens: AdaptiveSheetTokens? = null
) {
    if (state.globalChanges.isEmpty()) return
    val night = state.nightMode
    item(key = "global-change-heading") {
        val resolved = tokens ?: rememberAdaptiveSheetTokens(night, state.themePalette)
        Text("全局共享变更", color = resolved.inkMain, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
    items(state.globalChanges) { change ->
        val resolved = tokens ?: rememberAdaptiveSheetTokens(night, state.themePalette)
        Column(Modifier.padding(horizontal = 8.dp)) {
            Text("${change.resourceKey} · r${change.revision}", color = resolved.inkMain, fontSize = 13.sp)
            if (change.facts.isNotBlank()) Text(
                rememberPreviewMarkdown(change.facts, night, resolved.inkMain),
                color = resolved.inkSub, fontSize = 12.sp, maxLines = 2
            )
        }
    }
}
