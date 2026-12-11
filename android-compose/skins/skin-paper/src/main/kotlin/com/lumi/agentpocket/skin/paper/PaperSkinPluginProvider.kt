package com.lumi.agentpocket.skin.paper

import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.registry.UiSkinPluginProvider

public class PaperSkinPluginProvider : UiSkinPluginProvider {
    override val priority: Int = 20

    override fun createPlugin(): UiSkinPlugin = PaperSkinPlugin
}
