package com.lumi.agentpocket.core.theme

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Persistent preference for Fullscreen Immersive Mode (hiding the Android system status bar on demand).
 * Defaults to `false` so the transparent status bar remains visible until explicitly toggled.
 */
object FullscreenModeStore {
    internal const val PREFS_NAME = "agent_pocket_prefs"
    internal const val KEY_FULLSCREEN_IMMERSIVE_ENABLED = "fullscreen_immersive_enabled"
    internal const val DEFAULT_ENABLED = false

    fun load(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FULLSCREEN_IMMERSIVE_ENABLED, DEFAULT_ENABLED)

    fun save(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FULLSCREEN_IMMERSIVE_ENABLED, enabled)
            .apply()
    }
}

data class FullscreenModeController(
    val enabled: Boolean = FullscreenModeStore.DEFAULT_ENABLED,
    val onToggle: (Boolean) -> Unit = {}
)

val LocalFullscreenModeController = staticCompositionLocalOf { FullscreenModeController() }
