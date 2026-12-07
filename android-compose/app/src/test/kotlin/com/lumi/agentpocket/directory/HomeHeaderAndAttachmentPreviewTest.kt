package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeHeaderAndAttachmentPreviewTest {

    @Test
    fun homeHeaderMetricsKeepAsymmetricHierarchyAndFixedStatusSlot() {
        assertEquals(40, HomeHeaderMetrics.MASTHEAD_HEIGHT_DP)
        assertEquals(33, HomeHeaderMetrics.ORB_BUTTON_SIZE_DP)
        assertTrue(
            "Home masthead capsule should be taller than right-side orb buttons for clear visual hierarchy",
            HomeHeaderMetrics.MASTHEAD_HEIGHT_DP > HomeHeaderMetrics.ORB_BUTTON_SIZE_DP
        )
        assertEquals(40f, HomeHeaderMetrics.mastheadHeight.value, 0.001f)
        assertEquals(33f, HomeHeaderMetrics.orbButtonSize.value, 0.001f)
        assertTrue(
            "Fixed status slot should comfortably hold 999ms / 1.5s without horizontal jitter",
            HomeHeaderMetrics.HEADER_STATUS_SLOT_WIDTH_DP in 42..48
        )
        assertEquals(6, HomeHeaderMetrics.HEADER_TOP_PADDING_DP)
        assertEquals(12, HomeHeaderMetrics.HEADER_HORIZONTAL_PADDING_DP)
    }

    @Test
    fun chatTopBarSecondRowPillsShareStrictUniformHeight() {
        assertEquals(28, CHAT_TOP_BAR_SECOND_ROW_PILL_HEIGHT_DP)
        assertEquals(28, ChatTopBarMetrics.SECOND_ROW_PILL_HEIGHT_DP)
        assertEquals(28f, ChatTopBarMetrics.secondRowPillHeight.value, 0.001f)
    }

    @Test
    fun homeHeaderStatusFormatterHidesHealthyRttAndShowsDegradedOrNonLiveStatesWithoutOverflow() {
        val live = WorkbenchModels.FixtureScenario.LIVE
        assertEquals(1_500L, HomeHeaderMetrics.HIGH_LATENCY_THRESHOLD_MS)
        // Unmeasured RTT stays empty; measured healthy RTT displays consistently without blinking in/out
        assertEquals("", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 0L))
        assertEquals("", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = -1L))
        assertEquals("8ms", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 8L))
        assertEquals("42ms", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 42L))
        assertEquals("491ms", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 491L))
        assertEquals("999ms", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 999L))
        assertEquals("1.5s", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 1_499L))
        // High latency (>= 1500ms), offline, and demo modes show compact status pill
        assertEquals("1.5s", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 1_500L))
        assertEquals("1.8s", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 1_800L))
        assertEquals("12s", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 12_400L))
        assertEquals("99+s", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 120_000L))
        assertEquals("离线", HomeHeaderMetrics.formatTinyStatus(live, offline = true, rttMs = 274L))
        assertEquals("示例", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 42L, offlineDemoMode = true))
        assertEquals(
            "示例",
            HomeHeaderMetrics.formatTinyStatus(
                WorkbenchModels.FixtureScenario.entries.first { it != live },
                offline = false,
                rttMs = 42L
            )
        )
        // Every formatted label must stay compact (<= 5 chars) to never overflow the capsule pill
        val samples = listOf(0L, 8L, 491L, 999L, 1_499L, 1_500L, 1_800L, 12_000L, 150_000L).map {
            HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = it)
        } + listOf(
            HomeHeaderMetrics.formatTinyStatus(live, offline = true, rttMs = 0L),
            HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 0L, offlineDemoMode = true),
            HomeHeaderMetrics.formatTinyStatus(WorkbenchModels.FixtureScenario.entries.first { it != live }, offline = false, rttMs = 0L)
        )
        assertTrue(samples.all { it.length <= 5 })
    }

    @Test
    fun networkRttIgnoresHeavyApiSpikesAndDistinguishesTailscaleRoute() {
        PocketHttp.lastNetworkRttMs = -1L
        PocketHttp.lastRttMs = -1L
        PocketHttp.recordObservedRtt("/api/health", 48L, false)
        assertEquals(48L, PocketHttp.effectiveNetworkRttMs())
        // A slow 4.7s directory scan must NOT overwrite network link RTT with 4700ms
        PocketHttp.recordObservedRtt("/api/agents/sessions?limit=30", 4_700L, false)
        assertEquals(48L, PocketHttp.effectiveNetworkRttMs())
        // A transient >=1500ms wake/switch spike on health/304 MUST clear on the next fast healthy 200 OK
        PocketHttp.recordObservedRtt("/api/health", 2_150L, false)
        assertEquals(2_150L, PocketHttp.effectiveNetworkRttMs())
        PocketHttp.recordObservedRtt("/api/agents/sessions?limit=30", 360L, false)
        assertEquals(360L, PocketHttp.effectiveNetworkRttMs())
        // Tailscale CGNAT and *.ts.net endpoints are distinguished from Home LAN
        assertEquals("tailscale", PocketHttp.displayRouteKind(PocketHttp.Endpoint("http://100.101.20.5:8899", "lan"), null))
        assertEquals("tailscale", PocketHttp.displayRouteKind(PocketHttp.Endpoint("https://pc.tail1234.ts.net", "lan"), null))
        assertEquals("lan", PocketHttp.displayRouteKind(PocketHttp.Endpoint("http://192.168.1.6:8899", "lan"), null))
        assertEquals("relay", PocketHttp.displayRouteKind(PocketHttp.Endpoint("https://relay.example.test", "relay"), null))
    }

    @Test
    fun pendingAttachmentProjectionPreservesHighResPreviewMetadata() {
        val pendingImage = PendingAttachmentItem(
            localId = "att-img-1",
            name = "screenshot_2026.png",
            mimeType = "image/png",
            isImage = true,
            serverId = "srv_9981",
            state = "ready",
            uploadProgress = 100
        )
        val projected = pendingImage.toComposerAttachment(
            sourceUriOverride = "content://media/external/images/media/42"
        )
        assertEquals("att-img-1", projected.localId)
        assertEquals("screenshot_2026.png", projected.name)
        assertTrue(projected.isImage)
        assertEquals("image/png", projected.mimeType)
        assertEquals("content://media/external/images/media/42", projected.sourceUri)
        assertEquals("srv_9981", projected.serverId)
        assertTrue(projected.supportsImagePreview)
        assertTrue(projected.hasHighResSource)

        val pendingPdf = PendingAttachmentItem(
            localId = "att-doc-1",
            name = "report.pdf",
            mimeType = "application/pdf",
            isImage = false,
            serverId = "srv_doc_1",
            state = "ready",
            uploadProgress = 100
        )
        val projectedDoc = pendingPdf.toComposerAttachment()
        assertFalse(projectedDoc.isImage)
        assertFalse(projectedDoc.supportsImagePreview)
        assertTrue(projectedDoc.hasHighResSource)
    }

    @Test
    fun attachmentPreviewPolicyRecognizesImageTypesAndStatusBadges() {
        assertTrue(ComposerAttachmentPreviewPolicy.canPreviewImage(isImage = true, mimeType = "", name = "blob", hasThumb = false))
        assertTrue(ComposerAttachmentPreviewPolicy.canPreviewImage(isImage = false, mimeType = "image/webp", name = "blob", hasThumb = false))
        assertTrue(ComposerAttachmentPreviewPolicy.canPreviewImage(isImage = false, mimeType = "application/octet-stream", name = "photo.HEIC", hasThumb = false))
        assertTrue(ComposerAttachmentPreviewPolicy.canPreviewImage(isImage = false, mimeType = "", name = "unknown", hasThumb = true))
        assertFalse(ComposerAttachmentPreviewPolicy.canPreviewImage(isImage = false, mimeType = "text/plain", name = "trace.log", hasThumb = false))

        assertEquals("上传中 64%", ComposerAttachmentPreviewPolicy.statusBadgeText("uploading", 64, ""))
        assertEquals("上传中…", ComposerAttachmentPreviewPolicy.statusBadgeText("uploading", 0, ""))
        assertEquals("✓ 已就绪", ComposerAttachmentPreviewPolicy.statusBadgeText("ready", 100, ""))
        assertEquals("上传失败", ComposerAttachmentPreviewPolicy.statusBadgeText("error", 0, ""))
        assertEquals("网络超时", ComposerAttachmentPreviewPolicy.statusBadgeText("error", 0, "网络超时"))
    }
}
