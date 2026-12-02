package com.lumi.agentpocket.core.theme

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf

object EngineeringHubStore {
    private const val PREFS_NAME = "agent_pocket_prefs"
    private const val KEY_ENGINEERING_HUB_ENABLED = "engineering_hub_enabled"

    fun load(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENGINEERING_HUB_ENABLED, false)

    fun save(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENGINEERING_HUB_ENABLED, enabled)
            .apply()
    }
}

data class EngineeringHubController(
    val enabled: Boolean = true,
    val onToggle: (Boolean) -> Unit = {}
)

val LocalEngineeringHubController = staticCompositionLocalOf { EngineeringHubController() }
