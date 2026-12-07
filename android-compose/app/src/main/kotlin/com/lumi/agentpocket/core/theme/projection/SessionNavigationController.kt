package com.lumi.agentpocket.core.theme

import androidx.compose.runtime.staticCompositionLocalOf

data class SessionNavigationController(
    val backStackDepth: Int = 0,
    val onBackToHome: () -> Unit = {}
)

val LocalSessionNavigationController = staticCompositionLocalOf { SessionNavigationController() }
