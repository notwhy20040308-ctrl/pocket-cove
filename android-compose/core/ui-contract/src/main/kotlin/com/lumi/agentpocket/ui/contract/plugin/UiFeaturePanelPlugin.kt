package com.lumi.agentpocket.ui.contract.plugin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Standardized extension mounts where independent feature plugins (such as Diff Review,
 * Repo Explorer, Diagnostics, or Fridge) can register themselves without coupling to `:app` shell routing.
 */
public enum class UiPluginPlacement {
    HOME_ACTION,
    CHAT_TOOLBAR,
    WORKBENCH_TAB,
    SETTINGS_SECTION,
    MODAL_SHEET,
}

@Immutable
public data class UiFeaturePanelMeta(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val badge: String = "",
    val placement: UiPluginPlacement = UiPluginPlacement.MODAL_SHEET,
    val priority: Int = 100,
)

@Immutable
public data class UiPanelHostContext(
    val activeSessionKey: String? = null,
    val activeProjectKey: String? = null,
    val isCompactWidth: Boolean = true,
    val onClose: () -> Unit = {},
    val onOpenSession: (String) -> Unit = {},
)

/**
 * Authoritative contract for pluggable feature panels and standalone custom widgets.
 * Implementations render strictly through `LocalUiSurfaceProvider` + `LocalUiSkinTokens`
 * so they automatically inherit every installed skin pack (Liquid Glass, Paper Journal, Metal, etc.).
 */
public interface UiFeaturePanelPlugin {
    public val meta: UiFeaturePanelMeta
    public val id: String
        get() = meta.id

    public fun isAvailable(context: UiPanelHostContext): Boolean = true

    @Composable
    public fun Content(context: UiPanelHostContext)
}

public object UiFeaturePanelRegistry {
    private val plugins = CopyOnWriteArrayList<UiFeaturePanelPlugin>()

    public fun register(plugin: UiFeaturePanelPlugin) {
        plugins.removeAll { it.id == plugin.id }
        plugins.add(plugin)
    }

    public fun unregister(pluginId: String): Boolean =
        plugins.removeAll { it.id == pluginId }

    public fun resolve(pluginId: String): UiFeaturePanelPlugin? =
        plugins.firstOrNull { it.id == pluginId }

    public fun isRegistered(pluginId: String): Boolean =
        resolve(pluginId) != null

    public fun all(): List<UiFeaturePanelPlugin> =
        plugins.sortedWith(compareBy<UiFeaturePanelPlugin> { it.meta.priority }.thenBy { it.id })

    public fun byPlacement(
        placement: UiPluginPlacement,
        context: UiPanelHostContext? = null,
    ): List<UiFeaturePanelPlugin> = all().filter { plugin ->
        plugin.meta.placement == placement && (context == null || plugin.isAvailable(context))
    }

    public fun clearForTest() {
        plugins.clear()
    }
}
