package com.lumi.agentpocket.skin.glass

import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.registry.UiSkinPluginProvider

public class GlassSkinPluginProvider : UiSkinPluginProvider {
    override val priority: Int = 10

    override fun createPlugin(): UiSkinPlugin = GlassSkinPlugin
}
