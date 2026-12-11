package com.lumi.agentpocket

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import com.lumi.agentpocket.ui.contract.extension.ChatPlatformExtension
import com.lumi.agentpocket.ui.contract.extension.ExtensionDiagnosticRoute
import com.lumi.agentpocket.ui.contract.extension.ExtensionHomeEntry
import com.lumi.agentpocket.ui.contract.extension.ExtensionHostServices
import com.lumi.agentpocket.ui.contract.extension.ExtensionHttpClient
import com.lumi.agentpocket.ui.contract.extension.ExtensionKeyValueStore
import com.lumi.agentpocket.ui.contract.extension.ExtensionRoleIcon
import com.lumi.agentpocket.ui.contract.extension.PocketExtensionBootstrap
import com.lumi.agentpocket.ui.contract.extension.PocketFeatureExtension
import com.lumi.agentpocket.ui.contract.extension.PocketFeatureExtensionLoader
import com.lumi.agentpocket.ui.contract.extension.PocketFeatureRuntime
import com.lumi.agentpocket.ui.contract.extension.RunProgressExtension
import com.lumi.agentpocket.ui.contract.plugin.UiFeaturePanelPlugin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

internal val LocalPocketExtensionHost = staticCompositionLocalOf<PocketExtensionHost?> { null }

/**
 * Host runtime container discovering optional `:extensions:ext-*` modules via [ServiceLoader]
 * (`PocketFeatureExtension`), wiring [ExtensionHostServices], and exposing their UI/lifecycle hooks
 * cleanly to `:app` shells without compile-time coupling.
 */
internal class PocketExtensionHost(
    appContext: Context,
    scope: CoroutineScope,
    store: PocketStore,
    showToast: (String) -> Unit,
    notifySessionMutated: (String?) -> Unit = {},
    extensions: List<PocketFeatureExtension> = PocketFeatureExtensionLoader.discover(
        PocketExtensionHost::class.java.classLoader,
    ),
) {
    private val hostServices: ExtensionHostServices = AppExtensionHostServices(
        appContext = appContext.applicationContext,
        scope = scope,
        http = AppExtensionHttpClient(appContext.applicationContext) { store },
        kvStore = AppExtensionKvStore { store },
        showToastFn = showToast,
        notifySessionMutatedFn = notifySessionMutated,
    )

    val runtimes: List<PocketFeatureRuntime>
    val homeEntries: List<ExtensionHomeEntry>
    val featurePanels: List<UiFeaturePanelPlugin>
    val roleIcons: List<ExtensionRoleIcon>
    val chatPlatforms: List<ChatPlatformExtension>
    val runProgressPlugins: List<RunProgressExtension>
    val anyOverlayOpen: StateFlow<Boolean>

    init {
        ensureBackgroundBootstrapInstalled()
        runtimes = PocketFeatureExtensionLoader.sort(extensions).map { ext ->
            ext.createRuntime(hostServices)
        }
        homeEntries = runtimes.flatMap { it.homeEntries }
        featurePanels = runtimes.flatMap { it.featurePanels }
        roleIcons = runtimes.flatMap { it.roleIcons }
        chatPlatforms = runtimes.flatMap { it.chatPlatforms }
        runProgressPlugins = runtimes.flatMap { it.runProgressPlugins }
        for (icon in roleIcons) {
            PocketExtensionRegistry.registerRoleIcon(icon)
        }
        for (platform in chatPlatforms) {
            PocketExtensionRegistry.registerChatPlatform(platform)
        }
        for (progressPlugin in runProgressPlugins) {
            PocketExtensionRegistry.registerRunProgressPlugin(progressPlugin)
        }
        val openFlows = homeEntries.map { it.isOpen }
        anyOverlayOpen = if (openFlows.isEmpty()) {
            MutableStateFlow(false)
        } else {
            combine(openFlows) { states -> states.any { it } }
                .stateIn(scope, SharingStarted.Eagerly, openFlows.any { it.value })
        }
    }

    fun onAppStartup() {
        for (runtime in runtimes) {
            runtime.onAppStartup()
        }
    }

    fun onHostChanged(hostId: String) {
        for (runtime in runtimes) {
            runtime.onHostChanged(hostId)
        }
    }

    fun closeAllOverlays() {
        for (runtime in runtimes) {
            runtime.onCloseAllOverlays()
        }
    }

    private class AppExtensionHostServices(
        override val appContext: Context,
        override val scope: CoroutineScope,
        override val http: ExtensionHttpClient,
        override val kvStore: ExtensionKeyValueStore,
        private val showToastFn: (String) -> Unit,
        private val notifySessionMutatedFn: (String?) -> Unit,
    ) : ExtensionHostServices {
        override fun showToast(message: String) {
            showToastFn(message)
        }

        override fun localizedString(resId: Int, vararg args: Any): String =
            appContext.localizedString(resId, *args)

        override fun formatError(error: Throwable?, scene: String): String =
            PocketErrorHumanizer.format(error = error, scene = scene, context = appContext)

        override fun notifySessionMutated(sessionId: String?) {
            notifySessionMutatedFn(sessionId)
        }

        override fun registerDiagnosticRoute(
            pathPrefix: String,
            action: String,
            uiLabelRes: Int,
            networkLabelRes: Int,
        ) {
            PocketExtensionRegistry.registerDiagnosticRoute(
                ExtensionDiagnosticRoute(
                    pathPrefix = pathPrefix,
                    action = action,
                    uiLabelRes = uiLabelRes,
                    networkLabelRes = networkLabelRes,
                ),
            )
        }

        override fun registerDiagnosticCode(code: String) {
            PocketExtensionRegistry.registerDiagnosticCode(code)
        }
    }

    internal companion object {
        fun ensureBackgroundBootstrapInstalled() {
            if (PocketExtensionBootstrap.isInstalled) return
            PocketExtensionBootstrap.install(
                object : PocketExtensionBootstrap.BackgroundHostRunner {
                    override fun <T> run(context: Context, block: (ExtensionHostServices) -> T): T {
                        val appCtx = context.applicationContext
                        val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                        return PocketStore(appCtx).use { bgStore ->
                            val services = AppExtensionHostServices(
                                appContext = appCtx,
                                scope = bgScope,
                                http = AppExtensionHttpClient(appCtx) { bgStore },
                                kvStore = AppExtensionKvStore { bgStore },
                                showToastFn = {},
                                notifySessionMutatedFn = {},
                            )
                            block(services)
                        }
                    }
                },
            )
        }
    }
}
