package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.lumi.agentpocket.skin.glass.GlassSkinManifest
import com.lumi.agentpocket.skin.paper.PaperSkinManifest
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Single lightweight bootstrap discovering and registering all `:skins:skin-*` modules via
 * `ServiceLoader` (`UiSkinPluginProvider`), with fallback registration for the core glass and
 * paper skins if a test ClassLoader omits `META-INF/services`.
 */
internal object BuiltInSkinsBootstrap {
    private val discoveredPlugins: List<UiSkinPlugin> by lazy {
        UiSkinRegistry
            .discoverProviders(BuiltInSkinsBootstrap::class.java.classLoader)
            .map { it.createPlugin() }
    }

    fun ensureRegistered() {
        for (plugin in discoveredPlugins) {
            if (!UiSkinRegistry.isRegistered(plugin.id)) {
                UiSkinRegistry.register(plugin)
            }
        }
        if (!UiSkinRegistry.isRegistered(GlassSkinManifest.SKIN_ID)) {
            GlassSkinManifest.register()
        }
        if (!UiSkinRegistry.isRegistered(PaperSkinManifest.SKIN_ID)) {
            PaperSkinManifest.register()
        }
    }

    fun resolveProvider(skinId: String): UiSurfaceProvider {
        ensureRegistered()
        return UiSkinRegistry.resolveProvider(skinId)
    }

    fun resolveTokens(
        skinId: String,
        night: Boolean,
        palette: String = "mint",
    ): UiSkinTokens = resolveProvider(skinId).resolveTokens(night = night, palette = palette)

    fun resolveSkinTokens(
        editorialSurface: Boolean,
        night: Boolean,
        palette: String = "mint",
    ): UiSkinTokens = resolveTokens(
        skinId = if (editorialSurface) PaperSkinManifest.SKIN_ID else GlassSkinManifest.SKIN_ID,
        night = night,
        palette = palette,
    )
}

/**
 * Fast-path token lookup returning [LocalUiSkinTokens.current] when [night] and [palette] already
 * match the active composition, or resolving via [LocalUiSurfaceProvider.current] when overridden
 * (e.g. previews, dual-mode swatches, or tests).
 */
@Composable
internal fun rememberUiSkinTokens(
    night: Boolean,
    palette: String,
): UiSkinTokens {
    val activeTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    return if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(provider, night, palette) {
            provider.resolveTokens(night = night, palette = palette)
        }
    }
}
