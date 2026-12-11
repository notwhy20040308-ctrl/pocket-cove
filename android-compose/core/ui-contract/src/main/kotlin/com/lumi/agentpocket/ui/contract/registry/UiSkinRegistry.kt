package com.lumi.agentpocket.ui.contract.registry

import com.lumi.agentpocket.ui.contract.surface.FallbackUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import java.util.ServiceLoader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

public object UiSkinRegistry {
    private val lock = Any()
    private val plugins = ConcurrentHashMap<String, UiSkinPlugin>()
    private val order = CopyOnWriteArrayList<String>()

    public fun register(plugin: UiSkinPlugin) {
        synchronized(lock) {
            plugins[plugin.id] = plugin
            if (!order.contains(plugin.id)) {
                order.add(plugin.id)
            }
        }
    }

    public fun discoverProviders(
        classLoader: ClassLoader? = UiSkinPluginProvider::class.java.classLoader,
    ): List<UiSkinPluginProvider> {
        val loader = classLoader ?: ClassLoader.getSystemClassLoader()
        return ServiceLoader.load(UiSkinPluginProvider::class.java, loader)
            .toList()
            .sortedWith(compareBy<UiSkinPluginProvider> { it.priority }.thenBy { it::class.java.name })
    }

    public fun registerDiscovered(
        classLoader: ClassLoader? = UiSkinPluginProvider::class.java.classLoader,
    ): List<String> {
        val discoveredIds = mutableListOf<String>()
        for (provider in discoverProviders(classLoader)) {
            val plugin = provider.createPlugin()
            if (!isRegistered(plugin.id)) {
                register(plugin)
            }
            discoveredIds.add(plugin.id)
        }
        return discoveredIds
    }

    public fun unregister(skinId: String) {
        synchronized(lock) {
            plugins.remove(skinId)
            order.remove(skinId)
        }
    }

    public fun isRegistered(skinId: String): Boolean = plugins.containsKey(skinId)

    public fun resolve(skinId: String): UiSkinPlugin? = plugins[skinId]

    public fun resolveProvider(skinId: String, fallbackId: String = "liquid_glass"): UiSurfaceProvider =
        plugins[skinId]?.surfaceProvider
            ?: plugins[fallbackId]?.surfaceProvider
            ?: order.firstOrNull()?.let { plugins[it]?.surfaceProvider }
            ?: FallbackUiSurfaceProvider

    public fun registeredIds(): List<String> = order.toList()

    public fun allMetas(): List<UiSkinMeta> = order.mapNotNull { plugins[it]?.meta }
}
