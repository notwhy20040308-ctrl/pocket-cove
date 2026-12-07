package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformRendererTest {

    private fun makeTurn(text: String, status: String = "final", meta: JSONObject? = null): PocketModels.TurnNode {
        val node = PocketModels.TurnNode()
        node.id = "m-1"
        node.role = "assistant"
        node.fullText = text
        node.status = status
        node.raw = JSONObject().apply {
            put("id", "m-1")
            put("role", "assistant")
            put("text", text)
            if (meta != null) put("meta", meta)
        }
        return node
    }

    @Test
    fun codexRendererDetectsCommentaryPhaseApprovalAndHidesUnsupportedBucketsTab() {
        val r = PlatformRendererRegistry.resolve("codex")
        assertTrue(r.allowsAttachments)
        assertTrue(r.hideBucketsTabWhenUnsupported)

        val longCommentary = makeTurn(
            text = "正在检查网关目录结构与测试用例，".repeat(18),
            status = "final",
            meta = JSONObject().put("phase", "commentary").put("approval", "pending")
        )
        val pres = r.inspectMessage(longCommentary, isUser = false)
        assertTrue(pres.isCommentaryPhase)
        assertTrue(pres.collapseCommentaryByDefault)
        assertEquals(listOf("过程播报", "待审批"), pres.badges.map { it.label })

        val unsupportedTelemetry = SessionTelemetryModels.SessionTelemetrySnapshot(
            sessionId = "codex:test",
            platform = "codex",
            status = WorkbenchModels.ObservationStatus.AVAILABLE,
            source = "codex-rollout",
            observedAt = "2026-11-26T00:00:00Z",
            telemetryRevision = "rev-1",
            buckets = SessionTelemetryModels.ContextBucketsSection(
                status = WorkbenchModels.ObservationStatus.UNSUPPORTED,
                source = "codex-rollout",
                observedAt = "2026-11-26T00:00:00Z"
            )
        )
        assertFalse(r.shouldShowBucketsTab(unsupportedTelemetry))
    }

    @Test
    fun completedCommentaryCollapsesAtAnyLengthAndStreamingRemainsExpanded() {
        val meta = JSONObject().put("phase", "commentary")
        for (platform in listOf("codex", "antigravity", "lumi", "aistudio", "generic")) {
            val renderer = PlatformRendererRegistry.resolve(platform)
            assertTrue(renderer.inspectMessage(makeTurn("收到", meta = meta), false).collapseCommentaryByDefault)
            assertTrue(renderer.inspectMessage(makeTurn("", meta = meta), false).collapseCommentaryByDefault)
            val streaming = renderer.inspectMessage(makeTurn("正在处理", status = "streaming", meta = meta), false)
            assertTrue(streaming.isCommentaryPhase)
            assertFalse(streaming.collapseCommentaryByDefault)
            assertFalse(renderer.inspectMessage(makeTurn("终稿", meta = JSONObject().put("phase", "final_answer")),
                false).collapseCommentaryByDefault)
        }
    }

    @Test
    fun antigravityRendererUsesConciseSessionScopeAndShowsArtifactBadge() {
        val r = PlatformRendererRegistry.resolve("antigravity")
        val hint = r.modelScopeHint("gateway")
        assertEquals("应用于当前会话", hint)
        assertFalse(hint.contains("不改电脑"))
        assertFalse(hint.contains("仅手机端"))
        assertFalse(r.hideBucketsTabWhenUnsupported)

        val node = makeTurn("已生成设计文档", meta = JSONObject().put("artifactRef", "design-v1.md"))
        val pres = r.inspectMessage(node, isUser = false)
        assertEquals(1, pres.badges.size)
        assertTrue(pres.badges.first().label.contains("design-v1.md"))
    }

    @Test
    fun lumiRendererParsesSourceChannelSegmentsAndRuntimeScope() {
        val r = PlatformRendererRegistry.resolve("lumi")
        assertTrue(r.companionBubbleStyle)
        assertTrue(r.modelScopeHint("runtime").contains("QQ"))

        val node = makeTurn(
            text = "早安呀～",
            meta = JSONObject()
                .put("sourceChannel", "qq")
                .put("segmentIndex", 0)
                .put("segmentTotal", 3)
        )
        val pres = r.inspectMessage(node, isUser = false)
        assertEquals(listOf("QQ 私信", "1/3 段"), pres.badges.map { it.label })
    }

    @Test
    fun aiStudioRendererDisablesAttachmentsAndHidesEmptyTelemetryStrip() {
        val r = PlatformRendererRegistry.resolve("aistudio")
        assertFalse(r.allowsAttachments)
        assertFalse(
            r.shouldShowTelemetryStrip(
                capabilities = listOf("read", "send"),
                hasModelSettings = false,
                hasContextData = false,
                hasModelId = false,
                isFixture = false
            )
        )
    }

    @Test
    fun unknownFuturePlatformFallsBackSafely() {
        val r = PlatformRendererRegistry.resolve("future-agent-x")
        assertEquals("generic", r.platformId)
        assertTrue(r.allowsAttachments)
        assertTrue(r.modelScopeHint("session").isNotBlank())
    }
}
