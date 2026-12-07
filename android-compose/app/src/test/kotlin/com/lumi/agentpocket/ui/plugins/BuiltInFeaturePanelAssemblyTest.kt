package com.lumi.agentpocket.ui.plugins

import com.lumi.agentpocket.BuiltInFeaturePanelAssembly
import com.lumi.agentpocket.ScopedPanelResponseFence
import com.lumi.agentpocket.SessionPermissionsFeaturePanelPlugin
import com.lumi.agentpocket.SessionTelemetryFeaturePanelPlugin
import com.lumi.agentpocket.UsageRecapFeaturePanelPlugin
import com.lumi.agentpocket.ui.contract.plugin.UiFeaturePanelRegistry
import com.lumi.agentpocket.ui.contract.plugin.UiPanelHostContext
import com.lumi.agentpocket.ui.contract.plugin.UiPanelScopeKey
import com.lumi.agentpocket.ui.contract.plugin.UiPluginPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltInFeaturePanelAssemblyTest {

    @Test
    fun assemblyFreezesThreeBuiltInPanelsInOrderWithLocalizedTitlesAndPlacementGuards() {
        UiFeaturePanelRegistry.clearForTest()
        try {
            val table = BuiltInFeaturePanelAssembly.ensureFrozen()
            assertTrue(UiFeaturePanelRegistry.isFrozen)
            assertEquals(
                listOf("usage_recap", "session_telemetry", "session_permissions"),
                table.all().map { it.id },
            )
            assertTrue(table.all().all { it.meta.titleRes != 0 })

            val padCtx = UiPanelHostContext(
                gatewayId = "gw-local",
                activeSessionKey = "antigravity:s1",
                activeScope = UiPanelScopeKey.Telemetry("gw-local", "antigravity:s1"),
                activePlacement = UiPluginPlacement.PAD_RIGHT_DOCK,
                isCompactWidth = false,
            )
            assertNotNull(UiFeaturePanelRegistry.resolveAvailable(SessionTelemetryFeaturePanelPlugin.PANEL_ID, padCtx))
            assertNull(
                "Permissions panel is sheet-only and must not resolve into PAD_RIGHT_DOCK",
                UiFeaturePanelRegistry.resolveAvailable(SessionPermissionsFeaturePanelPlugin.PANEL_ID, padCtx),
            )

            val noSessionCtx = UiPanelHostContext(
                gatewayId = "gw-local",
                activeSessionKey = null,
                activePlacement = UiPluginPlacement.MODAL_SHEET,
            )
            assertNull(
                "Telemetry panel must not resolve without an active session",
                UiFeaturePanelRegistry.resolveAvailable(SessionTelemetryFeaturePanelPlugin.PANEL_ID, noSessionCtx),
            )
            assertNotNull(
                UiFeaturePanelRegistry.resolveAvailable(UsageRecapFeaturePanelPlugin.PANEL_ID, noSessionCtx),
            )
            assertTrue(SessionPermissionsFeaturePanelPlugin.preserveInFlightWritesOnClose)
        } finally {
            UiFeaturePanelRegistry.clearForTest()
        }
    }

    @Test
    fun scopedResponseFenceDropsStaleSessionAndGatewayResponsesAcrossHostSwitches() {
        val s1 = UiPanelScopeKey.Telemetry(gatewayId = "gw-1", sessionKey = "antigravity:old", agentScope = "all")
        val s2 = UiPanelScopeKey.Telemetry(gatewayId = "gw-1", sessionKey = "antigravity:new", agentScope = "all")
        val gw2 = UiPanelScopeKey.Telemetry(gatewayId = "gw-2", sessionKey = "antigravity:new", agentScope = "all")

        val fence = ScopedPanelResponseFence(s1)
        assertTrue(fence.accepts(s1))
        assertFalse(fence.accepts(s2))

        fence.switchScope(s2)
        assertFalse("Late response from previous session must be dropped", fence.accepts(s1))
        assertTrue("Active session response must be accepted", fence.accepts(s2))
        assertFalse("Response from another gateway must be dropped", fence.accepts(gw2))

        fence.switchScope(null)
        assertFalse("Closed panel drops late read responses", fence.accepts(s2))
    }
}
