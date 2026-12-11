package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketBrandTest {

    @Test
    fun formatTemplateAppliesBrandAndFallsBackWhenBlank() {
        assertEquals(
            "Journal · AgentPocket",
            PocketBrand.formatTemplate("Journal · %1\$s", "AgentPocket")
        )
        assertEquals(
            "手账 · AgentPocket",
            PocketBrand.formatTemplate("手账 · %1\$s", "  AgentPocket  ")
        )
        assertEquals(
            "Pocket Cove completed a task",
            PocketBrand.formatTemplate("%1\$s completed a task", "   ")
        )
        assertEquals(
            "掌湾 有一项任务已完成",
            PocketBrand.formatTemplate("%1\$s 有一项任务已完成", "掌湾")
        )
        assertEquals(
            "Pocket Cove is waiting for you",
            PocketBrand.formatTemplate("%1\$s is waiting for you", "Pocket Cove")
        )
    }

    @Test
    fun antigravitySourceFormattingInjectsBrandOnlyForGatewayGlobal() {
        assertTrue(antigravitySourceUsesBrandPlaceholder("gateway_global"))
        assertTrue(antigravitySourceUsesBrandPlaceholder(" GATEWAY_GLOBAL "))
        assertFalse(antigravitySourceUsesBrandPlaceholder("ide_global"))
        assertFalse(antigravitySourceUsesBrandPlaceholder(null))

        val enTemplates = mapOf(
            R.string.chat_agy_perm_source_gateway_global to "%1\$s Global Override",
            R.string.chat_agy_perm_source_override_short to "%1\$s",
            R.string.chat_agy_perm_source_ide_global to "Follow IDE Global",
            R.string.chat_agy_perm_source_ide_short to "Follow IDE",
            R.string.chat_agy_perm_source_unknown to "Unavailable"
        )
        val zhTemplates = mapOf(
            R.string.chat_agy_perm_source_gateway_global to "%1\$s 全局覆盖",
            R.string.chat_agy_perm_source_override_short to "%1\$s 覆盖",
            R.string.chat_agy_perm_source_ide_global to "跟随 IDE 全局配置",
            R.string.chat_agy_perm_source_ide_short to "跟随 IDE",
            R.string.chat_agy_perm_source_unknown to "暂不可用"
        )

        assertEquals(
            "Pocket Cove Global Override",
            formatAntigravitySourceLabel("gateway_global", "Pocket Cove") { enTemplates.getValue(it) }
        )
        assertEquals(
            "Pocket Cove",
            formatAntigravitySourceShortLabel("gateway_global", "Pocket Cove") { enTemplates.getValue(it) }
        )
        assertEquals(
            "掌湾 全局覆盖",
            formatAntigravitySourceLabel("gateway_global", "掌湾") { zhTemplates.getValue(it) }
        )
        assertEquals(
            "掌湾 覆盖",
            formatAntigravitySourceShortLabel("gateway_global", "掌湾") { zhTemplates.getValue(it) }
        )
        assertEquals(
            "Follow IDE Global",
            formatAntigravitySourceLabel("ide_global", "Pocket Cove") { enTemplates.getValue(it) }
        )
        assertEquals(
            "跟随 IDE",
            formatAntigravitySourceShortLabel("ide_global", "掌湾") { zhTemplates.getValue(it) }
        )
        assertEquals(
            "Unavailable",
            formatAntigravitySourceLabel("other", "Pocket Cove") { enTemplates.getValue(it) }
        )
    }
}
