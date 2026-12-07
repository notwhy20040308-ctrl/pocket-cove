package com.lumi.agentpocket.ui.contract

import androidx.compose.runtime.Composable
import com.lumi.agentpocket.ui.contract.plugin.FrozenUiFeaturePanelTable
import com.lumi.agentpocket.ui.contract.plugin.UiFeaturePanelMeta
import com.lumi.agentpocket.ui.contract.plugin.UiFeaturePanelPlugin
import com.lumi.agentpocket.ui.contract.plugin.UiFeaturePanelRegistry
import com.lumi.agentpocket.ui.contract.plugin.UiPanelHostContext
import com.lumi.agentpocket.ui.contract.plugin.UiPanelScopeKey
import com.lumi.agentpocket.ui.contract.plugin.UiPluginPlacement
import com.lumi.agentpocket.ui.contract.tokens.FallbackUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiColorBudgetPolicy
import com.lumi.agentpocket.ui.contract.tokens.UiMetricTone
import com.lumi.agentpocket.ui.contract.tokens.UiStatusTone
import com.lumi.agentpocket.ui.contract.tokens.UiVisualPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiPillarsB0ContractTest {

    private fun scopedPanel(
        id: String,
        titleRes: Int,
        placements: Set<UiPluginPlacement>,
        priority: Int = 100,
        preserveWrites: Boolean = false,
        available: (UiPanelHostContext) -> Boolean = { true },
    ): UiFeaturePanelPlugin = object : UiFeaturePanelPlugin {
        override val meta = UiFeaturePanelMeta(
            id = id,
            titleRes = titleRes,
            placement = placements.first(),
            supportedPlacements = placements,
            priority = priority,
        )

        override val preserveInFlightWritesOnClose: Boolean = preserveWrites

        override fun isAvailable(context: UiPanelHostContext): Boolean = available(context)

        @Composable
        override fun Content(context: UiPanelHostContext) {
            check(id.isNotBlank())
        }
    }

    @Test
    fun colorBudgetPolicyEnforcesNeutralMonochromeForMetricsAndReservesDangerForActionableErrors() {
        val tokens = FallbackUiSkinTokens
        assertEquals(tokens.colors.inkPrimary, UiColorBudgetPolicy.resolveMetricColor(UiMetricTone.NEUTRAL_PRIMARY, tokens))
        assertEquals(tokens.colors.inkSecondary, UiColorBudgetPolicy.resolveMetricColor(UiMetricTone.NEUTRAL_SECONDARY, tokens))

        assertEquals(tokens.colors.inkPrimary, UiColorBudgetPolicy.resolveStatusInk(UiStatusTone.NEUTRAL, tokens))
        assertEquals(tokens.colors.accent, UiColorBudgetPolicy.resolveStatusInk(UiStatusTone.SELECTED_ACCENT, tokens))
        assertEquals(tokens.colors.danger, UiColorBudgetPolicy.resolveStatusInk(UiStatusTone.ACTIONABLE_ERROR, tokens))

        val fill = UiColorBudgetPolicy.resolveContextProgressFill(tokens)
        assertEquals(tokens.colors.inkPrimary.red, fill.red, 1e-4f)
        assertEquals(tokens.colors.inkPrimary.green, fill.green, 1e-4f)
        assertEquals(tokens.colors.inkPrimary.blue, fill.blue, 1e-4f)

        assertTrue(UiVisualPolicy.DEFAULT.contextNeutralOnly)
        assertTrue(UiVisualPolicy.DEFAULT.monochromeTelemetryMetrics)
        assertTrue(UiVisualPolicy.DEFAULT.isAlertSuppressed("near_compaction"))
        assertTrue(UiVisualPolicy.DEFAULT.isAlertSuppressed("CACHE_DROP"))
        assertFalse(UiVisualPolicy.DEFAULT.isAlertSuppressed("turn_aborted"))
    }

    @Test
    fun frozenPanelTableRejectsDuplicateIdsAndEnforcesPlacementAndLateResponseFencing() {
        UiFeaturePanelRegistry.clearForTest()
        try {
            val recap = scopedPanel(
                id = "usage_recap",
                titleRes = 1001,
                placements = setOf(UiPluginPlacement.MODAL_SHEET, UiPluginPlacement.PAD_RIGHT_DOCK),
                priority = 10,
            )
            val telemetry = scopedPanel(
                id = "session_telemetry",
                titleRes = 1002,
                placements = setOf(UiPluginPlacement.MODAL_SHEET, UiPluginPlacement.PAD_RIGHT_DOCK),
                priority = 20,
                available = { it.activeScope is UiPanelScopeKey.Telemetry },
            )
            val permissions = scopedPanel(
                id = "session_permissions",
                titleRes = 1003,
                placements = setOf(UiPluginPlacement.MODAL_SHEET),
                priority = 30,
                preserveWrites = true,
                available = { it.activeScope is UiPanelScopeKey.Permissions },
            )

            // Duplicate ID MUST fail fast during static assembly
            val dupError = runCatching {
                FrozenUiFeaturePanelTable.assemble(listOf(recap, recap))
            }.exceptionOrNull()
            assertNotNull("Duplicate plugin id must throw during assembly", dupError)

            val frozen = UiFeaturePanelRegistry.freeze(listOf(permissions, telemetry, recap))
            assertTrue(UiFeaturePanelRegistry.isFrozen)
            assertEquals(listOf("usage_recap", "session_telemetry", "session_permissions"), frozen.all().map { it.id })

            // Mutating a frozen registry fails fast
            val mutateError = runCatching { UiFeaturePanelRegistry.register(recap) }.exceptionOrNull()
            assertNotNull("Frozen registry must reject late register", mutateError)

            // Placement + availability checks (Phone sheet vs Pad right dock)
            val padRecapCtx = UiPanelHostContext(
                gatewayId = "gw-1",
                activeScope = UiPanelScopeKey.Recap("gw-1", "Asia/Shanghai", "week", "2026-W49"),
                activePlacement = UiPluginPlacement.PAD_RIGHT_DOCK,
                isCompactWidth = false,
            )
            assertNotNull(UiFeaturePanelRegistry.resolveAvailable("usage_recap", padRecapCtx))
            assertNull(UiFeaturePanelRegistry.resolveAvailable("session_telemetry", padRecapCtx))
            assertNull(UiFeaturePanelRegistry.resolveAvailable("session_permissions", padRecapCtx))

            // Late-response fencing: old session / old gateway response rejected
            val activeTelScope = UiPanelScopeKey.Telemetry(gatewayId = "gw-1", sessionKey = "antigravity:new")
            val staleTelScope = UiPanelScopeKey.Telemetry(gatewayId = "gw-1", sessionKey = "antigravity:old")
            val otherGwScope = UiPanelScopeKey.Telemetry(gatewayId = "gw-2", sessionKey = "antigravity:new")
            assertTrue(telemetry.acceptsResponse(activeTelScope, activeTelScope))
            assertFalse(telemetry.acceptsResponse(activeTelScope, staleTelScope))
            assertFalse(telemetry.acceptsResponse(activeTelScope, otherGwScope))

            // Write lifecycle policy: closing permissions panel preserves in-flight mutations
            assertTrue(permissions.preserveInFlightWritesOnClose)
            assertFalse(recap.preserveInFlightWritesOnClose)
            assertFalse(telemetry.preserveInFlightWritesOnClose)
        } finally {
            UiFeaturePanelRegistry.clearForTest()
        }
    }
}
