package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuotaPlanLocalizationTest {
    @Test fun normalizesGatewayChinesePlanLabelsForEnglishUi() {
        assertEquals(NormalizedQuotaPlanKind.AI_PLAN, normalizeQuotaPlanKind("AI 订阅"))
        assertEquals(NormalizedQuotaPlanKind.AI_PLAN, normalizeQuotaPlanKind("AI订阅"))
        assertEquals(NormalizedQuotaPlanKind.AI_PLAN, normalizeQuotaPlanKind("AI 套餐"))
        assertEquals(NormalizedQuotaPlanKind.AI_PLAN, normalizeQuotaPlanKind("AI套餐"))
        assertEquals(NormalizedQuotaPlanKind.UNLIMITED, normalizeQuotaPlanKind("不限次"))
        assertEquals(NormalizedQuotaPlanKind.UNLIMITED, normalizeQuotaPlanKind("不限"))
        assertEquals(NormalizedQuotaPlanKind.UNLIMITED, normalizeQuotaPlanKind("无限"))
        assertNull(normalizeQuotaPlanKind("Pro"))
        assertNull(normalizeQuotaPlanKind(""))
    }
}
