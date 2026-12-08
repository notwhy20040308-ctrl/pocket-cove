package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import java.util.TimeZone
import com.lumi.agentpocket.ui.contract.plugin.FrozenUiFeaturePanelTable
import com.lumi.agentpocket.ui.contract.plugin.UiFeaturePanelMeta
import com.lumi.agentpocket.ui.contract.plugin.UiFeaturePanelPlugin
import com.lumi.agentpocket.ui.contract.plugin.UiFeaturePanelRegistry
import com.lumi.agentpocket.ui.contract.plugin.UiPanelHostContext
import com.lumi.agentpocket.ui.contract.plugin.UiPanelScopeKey
import com.lumi.agentpocket.ui.contract.plugin.UiPluginPlacement

/**
 * Deterministic scope fence ensuring late responses from a previous session, gateway, or period
 * are dropped before mutating active panel state (v3.1 Phase 3).
 */
internal class ScopedPanelResponseFence<T : UiPanelScopeKey>(
    initialScope: T? = null,
) {
    @Volatile
    var activeScope: T? = initialScope
        private set

    fun switchScope(next: T?) {
        activeScope = next
    }

    fun accepts(responseScope: T): Boolean = activeScope != null && activeScope == responseScope
}

@Immutable
internal data class RecapPanelBinding(
    val snapshot: UsageHeatmapSnapshot?,
    val loading: Boolean,
    val error: String?,
    val recap: UsageRecapSnapshot?,
    val recapPeriod: String,
    val recapLoading: Boolean,
    val recapError: String?,
    val recapUnsupported: Boolean,
    val initialAgent: String?,
    val night: Boolean,
    val palette: String,
    val onRefresh: () -> Unit,
    val onFetchRecap: (String, String?, Boolean) -> Unit,
    val onOpenSession: (String) -> Unit,
    val onDismiss: () -> Unit,
)

@Immutable
internal data class TelemetryPanelBinding(
    val state: ChatProjection,
    val hasModelSettings: Boolean,
    val night: Boolean,
    val palette: String,
    val onFetchModelSettings: () -> Unit,
    val onSaveModelSettings: (String, String, (Boolean) -> Unit) -> Unit,
    val onRefreshStatus: () -> Unit,
    val onFetchSessionTelemetry: (String, Boolean) -> Unit,
    val onLoadMoreTelemetrySteps: () -> Unit,
    val onSelectFixtureScenario: (WorkbenchModels.FixtureScenario) -> Unit,
    val onToast: (String) -> Unit,
    val onDismiss: () -> Unit,
)

@Immutable
internal data class PermissionsPanelBinding(
    val night: Boolean,
    val palette: String,
    val onPermissionsUpdated: (AntigravityPlatformPermissionsSnapshot) -> Unit,
    val onToast: (String) -> Unit,
    val onDismiss: () -> Unit,
)

internal val LocalRecapPanelBinding = compositionLocalOf<RecapPanelBinding?> { null }
internal val LocalTelemetryPanelBinding = compositionLocalOf<TelemetryPanelBinding?> { null }
internal val LocalPermissionsPanelBinding = compositionLocalOf<PermissionsPanelBinding?> { null }

internal object UsageRecapFeaturePanelPlugin : UiFeaturePanelPlugin {
    const val PANEL_ID: String = "usage_recap"

    override val meta: UiFeaturePanelMeta = UiFeaturePanelMeta(
        id = PANEL_ID,
        titleRes = R.string.heatmap_title_recap,
        placement = UiPluginPlacement.MODAL_SHEET,
        supportedPlacements = setOf(UiPluginPlacement.MODAL_SHEET, UiPluginPlacement.PAD_RIGHT_DOCK),
        priority = 10,
    )

    override val preserveInFlightWritesOnClose: Boolean = false

    override fun isAvailable(context: UiPanelHostContext): Boolean =
        context.activeScope == null || context.activeScope is UiPanelScopeKey.Recap

    @Composable
    override fun Content(context: UiPanelHostContext) {
        val b = LocalRecapPanelBinding.current ?: return
        UsageHeatmapSheet(
            snapshot = b.snapshot,
            loading = b.loading,
            error = b.error,
            recap = b.recap,
            recapPeriod = b.recapPeriod,
            recapLoading = b.recapLoading,
            recapError = b.recapError,
            recapUnsupported = b.recapUnsupported,
            initialAgent = b.initialAgent,
            night = b.night,
            palette = b.palette,
            onRefresh = b.onRefresh,
            onFetchRecap = b.onFetchRecap,
            onOpenSession = b.onOpenSession,
            onDismiss = b.onDismiss,
        )
    }
}

internal object SessionTelemetryFeaturePanelPlugin : UiFeaturePanelPlugin {
    const val PANEL_ID: String = "session_telemetry"

    override val meta: UiFeaturePanelMeta = UiFeaturePanelMeta(
        id = PANEL_ID,
        titleRes = R.string.chat_topbar_session_status,
        placement = UiPluginPlacement.MODAL_SHEET,
        supportedPlacements = setOf(UiPluginPlacement.MODAL_SHEET, UiPluginPlacement.PAD_RIGHT_DOCK),
        priority = 20,
    )

    override val preserveInFlightWritesOnClose: Boolean = false

    override fun isAvailable(context: UiPanelHostContext): Boolean =
        !context.activeSessionKey.isNullOrBlank() &&
            (context.activeScope == null || context.activeScope is UiPanelScopeKey.Telemetry)

    @Composable
    override fun Content(context: UiPanelHostContext) {
        val b = LocalTelemetryPanelBinding.current ?: return
        UnifiedModelQuotaContextSheet(
            state = b.state,
            hasModelSettings = b.hasModelSettings,
            night = b.night,
            palette = b.palette,
            onFetchModelSettings = b.onFetchModelSettings,
            onSaveModelSettings = b.onSaveModelSettings,
            onRefreshStatus = b.onRefreshStatus,
            onFetchSessionTelemetry = b.onFetchSessionTelemetry,
            onLoadMoreTelemetrySteps = b.onLoadMoreTelemetrySteps,
            onSelectFixtureScenario = b.onSelectFixtureScenario,
            onToast = b.onToast,
            onDismiss = b.onDismiss,
        )
    }
}

internal object SessionPermissionsFeaturePanelPlugin : UiFeaturePanelPlugin {
    const val PANEL_ID: String = "session_permissions"

    override val meta: UiFeaturePanelMeta = UiFeaturePanelMeta(
        id = PANEL_ID,
        titleRes = R.string.chat_agy_perm_sheet_title,
        placement = UiPluginPlacement.MODAL_SHEET,
        supportedPlacements = setOf(UiPluginPlacement.MODAL_SHEET),
        priority = 30,
    )

    /** Closing permissions UI MUST NOT cancel an already-dispatched permission mutation. */
    override val preserveInFlightWritesOnClose: Boolean = true

    override fun isAvailable(context: UiPanelHostContext): Boolean =
        context.activeScope == null || context.activeScope is UiPanelScopeKey.Permissions

    @Composable
    override fun Content(context: UiPanelHostContext) {
        val b = LocalPermissionsPanelBinding.current ?: return
        AntigravityPermissionsSheet(
            night = b.night,
            palette = b.palette,
            onPermissionsUpdated = b.onPermissionsUpdated,
            onToast = b.onToast,
            onDismiss = b.onDismiss,
        )
    }
}

/**
 * Static one-shot assembly that freezes the built-in feature panels into an immutable table
 * (order: Recap -> Telemetry -> Permissions; duplicate IDs fail fast during assembly tests).
 */
internal object BuiltInFeaturePanelAssembly {
    val builtInPlugins: List<UiFeaturePanelPlugin> = listOf(
        UsageRecapFeaturePanelPlugin,
        SessionTelemetryFeaturePanelPlugin,
        SessionPermissionsFeaturePanelPlugin,
    )

    @Volatile
    private var table: FrozenUiFeaturePanelTable? = null

    fun ensureFrozen(): FrozenUiFeaturePanelTable {
        table?.let { existing ->
            if (UiFeaturePanelRegistry.isFrozen) return existing
        }
        return synchronized(this) {
            if (!UiFeaturePanelRegistry.isFrozen) {
                UiFeaturePanelRegistry.freeze(builtInPlugins).also { table = it }
            } else {
                table ?: FrozenUiFeaturePanelTable.assemble(builtInPlugins).also { table = it }
            }
        }
    }
}

@Composable
internal fun RenderRecapPanelPlugin(
    binding: RecapPanelBinding,
    gatewayId: String,
    placement: UiPluginPlacement = UiPluginPlacement.MODAL_SHEET,
    isCompactWidth: Boolean = true,
) {
    BuiltInFeaturePanelAssembly.ensureFrozen()
    val scopeKey = UiPanelScopeKey.Recap(
        gatewayId = gatewayId,
        timeZone = TimeZone.getDefault().id,
        period = binding.recapPeriod,
        periodKey = binding.recap?.key.orEmpty(),
    )
    val fence = remember { ScopedPanelResponseFence<UiPanelScopeKey.Recap>(scopeKey) }
    SideEffect { fence.switchScope(scopeKey) }
    DisposableEffect(fence) {
        onDispose {
            if (!UsageRecapFeaturePanelPlugin.preserveInFlightWritesOnClose) {
                fence.switchScope(null)
            }
        }
    }
    val ctx = UiPanelHostContext(
        gatewayId = gatewayId,
        activeScope = scopeKey,
        activePlacement = placement,
        isCompactWidth = isCompactWidth,
        onClose = binding.onDismiss,
        onOpenSession = binding.onOpenSession,
    )
    val plugin = UiFeaturePanelRegistry.resolveAvailable(UsageRecapFeaturePanelPlugin.PANEL_ID, ctx) ?: return
    val gatedBinding = binding.copy(
        onRefresh = { if (fence.accepts(scopeKey)) binding.onRefresh() },
        onFetchRecap = { period, key, refresh -> if (fence.accepts(scopeKey)) binding.onFetchRecap(period, key, refresh) },
    )
    CompositionLocalProvider(LocalRecapPanelBinding provides gatedBinding) {
        plugin.Content(ctx)
    }
}

@Composable
internal fun RenderTelemetryPanelPlugin(
    binding: TelemetryPanelBinding,
    gatewayId: String,
    placement: UiPluginPlacement = UiPluginPlacement.MODAL_SHEET,
    isCompactWidth: Boolean = true,
) {
    BuiltInFeaturePanelAssembly.ensureFrozen()
    val sessionKey = binding.state.activeSession?.id ?: return
    val scopeKey = UiPanelScopeKey.Telemetry(
        gatewayId = gatewayId,
        sessionKey = sessionKey,
        agentScope = binding.state.sessionTelemetryAgentScope,
        revision = binding.state.sessionTelemetry?.telemetryRevision,
    )
    val fence = remember { ScopedPanelResponseFence<UiPanelScopeKey.Telemetry>(scopeKey) }
    SideEffect { fence.switchScope(scopeKey) }
    DisposableEffect(fence) {
        onDispose {
            if (!SessionTelemetryFeaturePanelPlugin.preserveInFlightWritesOnClose) {
                fence.switchScope(null)
            }
        }
    }
    val ctx = UiPanelHostContext(
        gatewayId = gatewayId,
        activeSessionKey = sessionKey,
        activeScope = scopeKey,
        activePlacement = placement,
        isCompactWidth = isCompactWidth,
        onClose = binding.onDismiss,
    )
    val plugin = UiFeaturePanelRegistry.resolveAvailable(SessionTelemetryFeaturePanelPlugin.PANEL_ID, ctx) ?: return
    val gatedBinding = binding.copy(
        onFetchSessionTelemetry = { agent, force -> if (fence.accepts(scopeKey)) binding.onFetchSessionTelemetry(agent, force) },
        onLoadMoreTelemetrySteps = { if (fence.accepts(scopeKey)) binding.onLoadMoreTelemetrySteps() },
    )
    CompositionLocalProvider(LocalTelemetryPanelBinding provides gatedBinding) {
        plugin.Content(ctx)
    }
}

@Composable
internal fun RenderPermissionsPanelPlugin(
    binding: PermissionsPanelBinding,
    gatewayId: String,
    platform: String = "antigravity",
    permissionScope: String = "global",
    canWrite: Boolean = true,
    placement: UiPluginPlacement = UiPluginPlacement.MODAL_SHEET,
) {
    BuiltInFeaturePanelAssembly.ensureFrozen()
    val ctx = UiPanelHostContext(
        gatewayId = gatewayId,
        activeScope = UiPanelScopeKey.Permissions(
            gatewayId = gatewayId,
            platform = platform,
            permissionScope = permissionScope,
            canWrite = canWrite,
        ),
        activePlacement = placement,
        onClose = binding.onDismiss,
    )
    val plugin = UiFeaturePanelRegistry.resolveAvailable(SessionPermissionsFeaturePanelPlugin.PANEL_ID, ctx) ?: return
    CompositionLocalProvider(LocalPermissionsPanelBinding provides binding) {
        plugin.Content(ctx)
    }
}
