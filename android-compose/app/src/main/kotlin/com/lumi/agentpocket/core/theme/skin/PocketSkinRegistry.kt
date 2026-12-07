package com.lumi.agentpocket

import com.lumi.agentpocket.skin.glass.GlassSkinManifest
import com.lumi.agentpocket.skin.paper.PaperSkinManifest
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

internal data class PocketSkinDescriptor(
    val id: String,
    val provider: PocketSurfaceProvider,
)

internal object PocketSkinRegistry {
    private val lock = Any()
    private val descriptors = ConcurrentHashMap<String, PocketSkinDescriptor>()
    private val order = CopyOnWriteArrayList<String>()
    private val pluginAdapters = ConcurrentHashMap<String, UiSurfaceToPocketAdapter>()

    init {
        GlassSkinManifest.register()
        PaperSkinManifest.register()
        register(PocketSkinDescriptor(id = GlassSurfaceProvider.skinId, provider = GlassSurfaceProvider))
        register(PocketSkinDescriptor(id = PaperSurfaceProvider.skinId, provider = PaperSurfaceProvider))
    }

    fun register(descriptor: PocketSkinDescriptor) {
        synchronized(lock) {
            descriptors[descriptor.id] = descriptor
            pluginAdapters.remove(descriptor.id)
            if (!order.contains(descriptor.id)) {
                order.add(descriptor.id)
            }
        }
    }

    fun unregister(id: String) {
        synchronized(lock) {
            descriptors.remove(id)
            order.remove(id)
            pluginAdapters.remove(id)
        }
    }

    fun hasNativeDescriptor(id: String): Boolean = descriptors.containsKey(id)

    fun isRegistered(id: String): Boolean =
        descriptors.containsKey(id) || UiSkinRegistry.isRegistered(id)

    fun resolve(skinId: String): PocketSurfaceProvider {
        descriptors[skinId]?.provider?.let { return it }
        val plugin = UiSkinRegistry.resolve(skinId)
        if (plugin != null) {
            return cachedAdapterFor(plugin)
        }
        pluginAdapters.remove(skinId)
        return GlassSurfaceProvider
    }

    fun resolveTokens(
        skinId: String,
        night: Boolean,
        palette: String = "mint",
    ): PocketSkinTokens = resolve(skinId).resolveTokens(night = night, palette = palette)

    fun resolveLegacySkinTokens(
        editorialSurface: Boolean,
        night: Boolean,
        palette: String = "mint",
    ): PocketSkinTokens = resolveTokens(
        skinId = if (editorialSurface) "paper_journal" else "liquid_glass",
        night = night,
        palette = palette,
    )

    fun registeredIds(): List<String> {
        val result = LinkedHashSet<String>(order)
        result.addAll(UiSkinRegistry.registeredIds())
        return result.toList()
    }

    private fun cachedAdapterFor(plugin: UiSkinPlugin): UiSurfaceToPocketAdapter {
        val existing = pluginAdapters[plugin.id]
        if (existing != null && existing.plugin === plugin) {
            return existing
        }
        val created = UiSurfaceToPocketAdapter(plugin)
        pluginAdapters[plugin.id] = created
        return created
    }
}
