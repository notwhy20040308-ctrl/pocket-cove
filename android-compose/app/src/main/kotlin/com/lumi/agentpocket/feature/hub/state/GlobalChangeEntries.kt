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
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal fun LazyListScope.globalChangeEntries(
    state: DirectoryProjection,
    tokens: UiSkinTokens? = null
) {
    if (state.globalChanges.isEmpty()) return
    val night = state.nightMode
    item(key = "global-change-heading") {
        val resolved = tokens ?: rememberUiSkinTokens(night, state.themePalette)
        Text("全局共享变更", color = resolved.colors.inkPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
    items(state.globalChanges) { change ->
        val resolved = tokens ?: rememberUiSkinTokens(night, state.themePalette)
        Column(Modifier.padding(horizontal = 8.dp)) {
            Text("${change.resourceKey} · r${change.revision}", color = resolved.colors.inkPrimary, fontSize = 13.sp)
            if (change.facts.isNotBlank()) Text(
                rememberPreviewMarkdown(change.facts, night, resolved.colors.inkPrimary),
                color = resolved.colors.inkSecondary, fontSize = 12.sp, maxLines = 2
            )
        }
    }
}
