package com.lumi.agentpocket.core.theme

import androidx.compose.runtime.staticCompositionLocalOf

data class SessionNavigationController(
    val backStackDepth: Int = 0,
    val onBackToHome: () -> Unit = {},
    val onOpenSessionById: (String) -> Boolean = { false },
    val activeSessionId: String? = null,
    val activeSessionTitle: String = "",
    val activeProjectKey: String = "",
)

val LocalSessionNavigationController = staticCompositionLocalOf { SessionNavigationController() }
