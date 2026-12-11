package com.lumi.agentpocket.ui.contract.plugin

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Standardized extension mounts where independent feature plugins (such as Recap, Telemetry,
 * Permissions, Diff Review, or Diagnostics) register without coupling to `:app` shell routing.
 */
public enum class UiPluginPlacement {
    HOME_ACTION,
    HOME_BOTTOM_NAV,
    PAD_COMMAND_BAR,
    CHAT_TOOLBAR,
    WORKBENCH_TAB,
    SETTINGS_SECTION,
    MODAL_SHEET,
    PAD_RIGHT_DOCK,
}

/**
 * Explicit typed scope identity for feature panel stores (v3.1 B0).
 * Ensures Phone <-> Pad host continuity shares the exact same store instance and fences
 * late responses from a previous session, gateway, or scope from leaking into the active panel.
 */
@Immutable
public sealed interface UiPanelScopeKey {
    public val gatewayId: String

    @Immutable
    public data class Recap(
        override val gatewayId: String,
        val timeZone: String,
        val period: String,
        val periodKey: String,
    ) : UiPanelScopeKey

    @Immutable
    public data class Telemetry(
        override val gatewayId: String,
        val sessionKey: String,
        val agentScope: String = "all",
        val revision: String? = null,
        val cursor: String? = null,
    ) : UiPanelScopeKey

    @Immutable
    public data class Permissions(
        override val gatewayId: String,
        val platform: String,
        val permissionScope: String,
        val canWrite: Boolean,
        val pendingCommitReceiptId: String? = null,
    ) : UiPanelScopeKey
}

/**
 * Lifecycle & fencing contract for feature panel stores injected into plugins (v3.1 B0).
 * Feature stores are injected directly rather than passing the root ViewModel.
 */
public interface UiPanelLifecyclePolicy {
    /**
     * When true, closing the panel UI MUST NOT cancel an already-dispatched write mutation
     * (e.g. a permission change commit continues to settle and refresh receipts).
     */
    public val preserveInFlightWritesOnClose: Boolean
        get() = false

    /**
     * Returns true only if a response stamped with [responseScope] still belongs to [activeScope].
     * Prevents late responses from a previously viewed session or gateway from mutating active state.
     */
    public fun acceptsResponse(activeScope: UiPanelScopeKey?, responseScope: UiPanelScopeKey): Boolean =
        activeScope != null && activeScope == responseScope
}

@Immutable
public data class UiFeaturePanelMeta(
    val id: String,
    val title: String = "",
    @StringRes val titleRes: Int = 0,
    val subtitle: String = "",
    val badge: String = "",
    val placement: UiPluginPlacement = UiPluginPlacement.MODAL_SHEET,
    val supportedPlacements: Set<UiPluginPlacement> = setOf(placement),
    val priority: Int = 100,
) {
    init {
        require(id.isNotBlank()) { "UiFeaturePanelMeta.id must not be blank" }
        require(supportedPlacements.isNotEmpty()) { "UiFeaturePanelMeta.supportedPlacements must not be empty" }
    }

    public fun supports(target: UiPluginPlacement): Boolean = target in supportedPlacements
}

@Immutable
public data class UiPanelHostContext(
    val gatewayId: String = "",
    val activeSessionKey: String? = null,
    val activeProjectKey: String? = null,
    val activeScope: UiPanelScopeKey? = null,
    val activePlacement: UiPluginPlacement = UiPluginPlacement.MODAL_SHEET,
    val isCompactWidth: Boolean = true,
    val onClose: () -> Unit = {},
    val onOpenSession: (String) -> Unit = {},
)

/**
 * Authoritative contract for pluggable feature panels (Recap, Telemetry, Permissions, etc.).
 * Implementations render strictly through `LocalUiSurfaceProvider` + `LocalUiSkinTokens`
 * and receive their own scoped feature store rather than the root ViewModel.
 */
public interface UiFeaturePanelPlugin : UiPanelLifecyclePolicy {
    public val meta: UiFeaturePanelMeta
    public val id: String
        get() = meta.id

    public fun isAvailable(context: UiPanelHostContext): Boolean = true

    @Composable
    public fun Content(context: UiPanelHostContext)
}

/**
 * Immutable snapshot produced once static assembly finishes (v3.1 B0).
 * Rejects duplicate IDs at assembly time so conflicting panel registrations fail fast in tests.
 */
public class FrozenUiFeaturePanelTable private constructor(
    private val ordered: List<UiFeaturePanelPlugin>,
    private val byId: Map<String, UiFeaturePanelPlugin>,
) {
    public fun all(): List<UiFeaturePanelPlugin> = ordered

    public fun resolve(pluginId: String): UiFeaturePanelPlugin? = byId[pluginId]

    public fun resolveAvailable(pluginId: String, context: UiPanelHostContext): UiFeaturePanelPlugin? {
        val plugin = byId[pluginId] ?: return null
        return plugin.takeIf { it.meta.supports(context.activePlacement) && it.isAvailable(context) }
    }

    public fun byPlacement(
        placement: UiPluginPlacement,
        context: UiPanelHostContext? = null,
    ): List<UiFeaturePanelPlugin> = ordered.filter { plugin ->
        plugin.meta.supports(placement) && (context == null || plugin.isAvailable(context))
    }

    public companion object {
        public fun assemble(plugins: Iterable<UiFeaturePanelPlugin>): FrozenUiFeaturePanelTable {
            val map = LinkedHashMap<String, UiFeaturePanelPlugin>()
            for (plugin in plugins) {
                val previous = map.put(plugin.id, plugin)
                require(previous == null) {
                    "Duplicate UiFeaturePanelPlugin id during assembly: '${plugin.id}'"
                }
            }
            val sorted = map.values.sortedWith(compareBy<UiFeaturePanelPlugin> { it.meta.priority }.thenBy { it.id })
            return FrozenUiFeaturePanelTable(ordered = sorted, byId = map.toMap())
        }
    }
}

public object UiFeaturePanelRegistry {
    private val plugins = CopyOnWriteArrayList<UiFeaturePanelPlugin>()
    @Volatile
    private var frozenTable: FrozenUiFeaturePanelTable? = null

    public val isFrozen: Boolean
        get() = frozenTable != null

    public fun register(plugin: UiFeaturePanelPlugin) {
        check(frozenTable == null) { "UiFeaturePanelRegistry is frozen; cannot register '${plugin.id}'" }
        plugins.removeAll { it.id == plugin.id }
        plugins.add(plugin)
    }

    public fun unregister(pluginId: String): Boolean {
        check(frozenTable == null) { "UiFeaturePanelRegistry is frozen; cannot unregister '$pluginId'" }
        return plugins.removeAll { it.id == pluginId }
    }

    /**
     * Freezes registered plugins into an immutable table after app assembly.
     * Passing explicit [assembled] verifies zero duplicate IDs and installs the immutable snapshot.
     */
    public fun freeze(assembled: Iterable<UiFeaturePanelPlugin> = plugins): FrozenUiFeaturePanelTable {
        val table = FrozenUiFeaturePanelTable.assemble(assembled)
        frozenTable = table
        return table
    }

    public fun resolve(pluginId: String): UiFeaturePanelPlugin? =
        frozenTable?.resolve(pluginId) ?: plugins.firstOrNull { it.id == pluginId }

    public fun resolveAvailable(pluginId: String, context: UiPanelHostContext): UiFeaturePanelPlugin? =
        frozenTable?.resolveAvailable(pluginId, context)
            ?: resolve(pluginId)?.takeIf { it.meta.supports(context.activePlacement) && it.isAvailable(context) }

    public fun isRegistered(pluginId: String): Boolean =
        resolve(pluginId) != null

    public fun all(): List<UiFeaturePanelPlugin> =
        frozenTable?.all() ?: plugins.sortedWith(compareBy<UiFeaturePanelPlugin> { it.meta.priority }.thenBy { it.id })

    public fun byPlacement(
        placement: UiPluginPlacement,
        context: UiPanelHostContext? = null,
    ): List<UiFeaturePanelPlugin> =
        frozenTable?.byPlacement(placement, context) ?: all().filter { plugin ->
            plugin.meta.supports(placement) && (context == null || plugin.isAvailable(context))
        }

    public fun clearForTest() {
        frozenTable = null
        plugins.clear()
    }
}
