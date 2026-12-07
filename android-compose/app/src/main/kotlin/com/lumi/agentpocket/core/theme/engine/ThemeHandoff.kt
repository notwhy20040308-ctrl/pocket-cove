package com.lumi.agentpocket

import androidx.compose.ui.text.TextRange

internal data class ThemeRoute(val sessionId: String?, val processId: String?, val settingsOpen: Boolean)

internal data class ThemeHandoff(
    val route: ThemeRoute,
    val reading: ReadingAnchor?,
    val draft: WorkbenchModels.SessionDraft,
    val selection: TextRange,
    val operations: Map<String, String>
)
