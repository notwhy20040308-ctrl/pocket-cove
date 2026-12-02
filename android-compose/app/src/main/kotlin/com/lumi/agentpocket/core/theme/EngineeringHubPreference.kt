package com.lumi.agentpocket.core.theme

import com.lumi.agentpocket.R
import androidx.compose.runtime.staticCompositionLocalOf

data class EngineeringHubController(
    val enabled: Boolean = false,
    val checked: Boolean = enabled,
    val localLedger: Boolean = false,
    val interactive: Boolean = true,
    val subtitle: Int = R.string.hub_enable_status,
    val onToggle: (Boolean) -> Unit = {}
)

val LocalEngineeringHubController = staticCompositionLocalOf { EngineeringHubController() }
