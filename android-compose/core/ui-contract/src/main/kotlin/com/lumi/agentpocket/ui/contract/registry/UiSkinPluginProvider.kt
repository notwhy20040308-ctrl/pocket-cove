package com.lumi.agentpocket.ui.contract.registry

/**
 * ServiceLoader SPI contract implemented by `:skins:skin-*` modules so `:app` can discover
 * built-in and optional skins dynamically without compile-time module references.
 */
public interface UiSkinPluginProvider {
    public val priority: Int
        get() = 100

    public fun createPlugin(): UiSkinPlugin
}
