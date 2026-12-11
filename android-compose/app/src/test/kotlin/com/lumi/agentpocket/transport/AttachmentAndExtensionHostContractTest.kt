package com.lumi.agentpocket

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.lumi.agentpocket.AppExtensionHttpClient.Companion.toExtensionHttpError
import com.lumi.agentpocket.ui.contract.extension.ChatPlatformExtension
import com.lumi.agentpocket.ui.contract.extension.ExtensionDiagnosticRoute
import com.lumi.agentpocket.ui.contract.extension.ExtensionRoleIcon
import com.lumi.agentpocket.ui.contract.extension.RunProgressExtension
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AttachmentAndExtensionHostContractTest {

    @Before
    fun setUp() {
        PocketExtensionRegistry.clearForTest()
    }

    @After
    fun tearDown() {
        PocketExtensionRegistry.clearForTest()
    }

    @Test
    fun extractAttachmentIdHandlesRelativeUrlsQueriesAndRawIds() {
        assertEquals(
            "att-abc123",
            PocketAttachmentClient.extractAttachmentId("/api/attachments/att-abc123"),
        )
        assertEquals(
            "att-abc123",
            PocketAttachmentClient.extractAttachmentId("/api/attachments/att-abc123?download=1"),
        )
        assertEquals(
            "att-xyz",
            PocketAttachmentClient.extractAttachmentId("https://example.invalid/api/attachments/att-xyz"),
        )
        assertEquals(
            "att-raw",
            PocketAttachmentClient.extractAttachmentId("att-raw"),
        )
        assertNull(PocketAttachmentClient.extractAttachmentId("   "))
        assertNull(PocketAttachmentClient.extractAttachmentId("/api/attachments/bad/id"))
    }

    @Test
    fun cleanUrlAndBuiltInDiagnosticActionsRemainStable() {
        assertEquals("https://example.invalid:8899", PocketHttp.cleanUrl("  https://example.invalid:8899///  "))
        assertEquals("", PocketHttp.cleanUrl(null))
        assertEquals("update", PocketHttp.diagnosticAction("/api/app/updates/current"))
        assertEquals("receipt", PocketHttp.diagnosticAction("/api/operations/op-1"))
        assertEquals("request", PocketHttp.diagnosticAction("/api/ext/unregistered/status"))
    }

    @Test
    fun extensionRegistryRoutesDiagnosticsByLongestPrefixAndResolvesRoleIcons() {
        PocketExtensionRegistry.registerDiagnosticRoute(
            ExtensionDiagnosticRoute(
                pathPrefix = "/api/ext/sample/",
                action = "sample_base",
                uiLabelRes = 101,
                networkLabelRes = 102,
            ),
        )
        PocketExtensionRegistry.registerDiagnosticRoute(
            ExtensionDiagnosticRoute(
                pathPrefix = "/api/ext/sample/v2/",
                action = "sample_v2",
                uiLabelRes = 201,
                networkLabelRes = 202,
            ),
        )

        assertEquals("sample_base", PocketHttp.diagnosticAction("/api/ext/sample/state"))
        assertEquals("sample_v2", PocketHttp.diagnosticAction("/api/ext/sample/v2/commands"))
        assertTrue(PocketExtensionRegistry.isRegisteredDiagnosticAction("sample_v2"))
        assertFalse(PocketExtensionRegistry.isRegisteredDiagnosticAction("unknown_action"))
        assertEquals(201, PocketExtensionRegistry.diagnosticLabelRes("sample_v2", "ui"))
        assertEquals(202, PocketExtensionRegistry.diagnosticLabelRes("sample_v2", "network"))
        assertEquals(0, PocketExtensionRegistry.diagnosticLabelRes("unknown_action", "ui"))

        val sampleIcon = object : ExtensionRoleIcon {
            override fun matches(iconKeyOrRole: String): Boolean =
                iconKeyOrRole.equals("sample_ext", ignoreCase = true)

            override fun fallbackAccent(nightMode: Boolean): Color =
                if (nightMode) Color(0xFF44AA88) else Color(0xFF226644)

            override fun drawTile(
                scope: DrawScope,
                w: Float,
                h: Float,
                cr: CornerRadius,
                nightMode: Boolean,
            ) = Unit
        }
        PocketExtensionRegistry.registerRoleIcon(sampleIcon)

        assertNotNull(PocketExtensionRegistry.resolveRoleIcon("sample_ext"))
        assertNull(PocketExtensionRegistry.resolveRoleIcon("other_ext"))
        assertEquals(0xFF44AA88.toInt(), PocketExtensionRegistry.resolveRoleAccentArgb("sample_ext", true))
        assertEquals(0xFF226644.toInt(), PocketExtensionRegistry.resolveRoleAccentArgb("sample_ext", false))
    }

    @Test
    fun apiErrorMapsAllTransportAndDeliveryFlagsToExtensionHttpError() {
        val detail = JSONObject()
            .put("code", "EPOCH_MISMATCH")
            .put("message", "Stale epoch")
            .put("hop", "gateway")
            .put("upstreamStatus", 409)
            .put("upstreamCode", "CONFLICT")
        val apiError = PocketHttp.ApiError(409, detail, false, "relay").apply {
            confirmedNotForwarded = true
        }

        val mapped = apiError.toExtensionHttpError()

        assertEquals(409, mapped.status)
        assertEquals("EPOCH_MISMATCH", mapped.code)
        assertEquals("relay", mapped.channel)
        assertEquals("gateway", mapped.hop)
        assertEquals(409, mapped.upstreamStatus)
        assertEquals("CONFLICT", mapped.upstreamCode)
        assertFalse(mapped.earlierRouteFailed)
        assertTrue(mapped.confirmedNotForwarded)
        assertTrue(mapped.wasNotForwarded)
        assertTrue(mapped.wasDefinitelyRejected)
        assertEquals("Stale epoch", mapped.message)
    }

    @Test
    fun registryCoordinatesChatPlatformsRunProgressPluginsAndDiagnosticCodesWithoutPrivateExtensions() {
        val fakePlatform = object : ChatPlatformExtension {
            override val platformId: String = "sample_chat"
            override val aliases: Set<String> = setOf("sample-alias")
            override val displayName: String = "Sample Chat"
            override val defaultAccentHex: String = "#123456"
            override val quickJumpPriority: Int = 5
            override val opensRemoteModelControls: Boolean = true
            override val optimisticMessageIdSkipPrefix: String = "sample-"
            override val defaultAccountRef: String = "sample_chat:local"
            override val remoteTurnPolicy = FakeRemoteTurnPolicy()
        }
        val fakeProgress = object : RunProgressExtension {
            override val extensionKey: String = "sample_chat"
            override fun hasContent(payload: Map<String, Any?>): Boolean = payload.containsKey("stage")
            override fun resolveCompactHeadline(payload: Map<String, Any?>): String? = payload["stage"]?.toString()
            override fun formatArchivedTrace(payload: Map<String, Any?>, context: Context?): String? =
                payload["stage"]?.let { "Stage: $it" }
            override fun needsLiveCountdownTicker(payload: Map<String, Any?>, nowMs: Long): Boolean = payload["tick"] == true
            @Composable override fun InlineBlock(payload: Map<String, Any?>, nowMs: Long, onClick: () -> Unit) = Unit
            @Composable override fun DetailBlock(payload: Map<String, Any?>, nowMs: Long) = Unit
        }

        PocketExtensionRegistry.registerChatPlatform(fakePlatform)
        PocketExtensionRegistry.registerRunProgressPlugin(fakeProgress)
        PocketExtensionRegistry.registerDiagnosticCode("SAMPLE_CUSTOM_CODE")

        assertEquals("sample_chat", PocketExtensionRegistry.normalizePlatformAlias("sample-alias"))
        assertEquals("Sample Chat", PocketExtensionRegistry.resolvePlatformDisplayName("sample-alias"))
        assertEquals(Color(0xFF123456), PocketExtensionRegistry.resolvePlatformAccentColor("sample_chat", nightMode = false))
        assertEquals("sample_chat", PocketExtensionRegistry.preferredQuickJumpPlatform()?.platformId)
        assertEquals(listOf("sample_chat:local"), PocketExtensionRegistry.defaultExtensionAccountRefs())
        assertEquals("sample-", PocketExtensionRegistry.optimisticMessageIdSkipPrefix("sample-alias", "sample_chat:1"))
        assertTrue(PocketExtensionRegistry.isRegisteredDiagnosticCode("SAMPLE_CUSTOM_CODE"))
        assertFalse(PocketExtensionRegistry.isRegisteredDiagnosticCode("UNREGISTERED_CODE_XYZ"))

        // ChatPlatformRegistry.Native resolves the registered extension cleanly with stable policy identity.
        val policy1 = ChatPlatformRegistry.Native.resolve("sample_chat")
        val policy2 = ChatPlatformRegistry.Native.resolve("sample-alias")
        assertTrue(policy1.opensRemoteModelControls)
        assertNotNull(policy1.remoteTurns)
        assertEquals(policy1.remoteTurns, policy2.remoteTurns)
        assertTrue(SessionCapabilities.canSwitchModelSelector(null, "sample_chat"))

        // RunProgressSnapshot.extensions delegates rich-content, headline, countdown ticker & archived trace.
        val snap = RunProgressModels.parseProgressJson(
            JSONObject("""{"platform":"sample_chat","turnId":"t-1","sample_chat":{"stage":"Drafting","tick":true}}"""),
        )
        assertTrue(snap.hasRichContent)
        assertEquals("Drafting", RunProgressModels.resolveCompactHeadline(snap, "running"))
        val matched = PocketExtensionRegistry.matchingRunProgressBlocks(snap.platform, snap.extensions)
        assertEquals(1, matched.size)
        assertTrue(matched.single().first.needsLiveCountdownTicker(matched.single().second, 0L))
        val archived = PocketExtensionRegistry.formatArchivedRunTrace(
            res = JSONObject("""{"sample_chat":{"stage":"Saved"}}"""),
        )
        assertEquals("Stage: Saved", archived)
    }
}
