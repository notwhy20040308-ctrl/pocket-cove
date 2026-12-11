package com.lumi.agentpocket.ui.contract.extension

import android.content.Context
import android.content.ContextWrapper
import com.lumi.agentpocket.ui.contract.plugin.UiPluginPlacement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketExtensionB0ContractTest {

    private fun stubContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    private class FakeExtensionHostServices(
        override val appContext: Context,
        hostId: String = "host-1",
    ) : ExtensionHostServices {
        override val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val kvData = LinkedHashMap<String, String>()
        val toasts = mutableListOf<String>()
        val mutatedSessions = mutableListOf<String?>()
        val registeredRoutes = mutableListOf<ExtensionDiagnosticRoute>()
        val httpCalls = mutableListOf<Triple<String, String, JSONObject?>>()

        override val kvStore: ExtensionKeyValueStore = object : ExtensionKeyValueStore {
            override val hostId: String = hostId

            override fun get(key: String, fallback: String): String = kvData[key] ?: fallback

            override fun put(key: String, value: String) {
                kvData[key] = value
            }
        }

        override val http: ExtensionHttpClient = object : ExtensionHttpClient {
            override fun request(method: String, path: String, body: JSONObject?): JSONObject {
                httpCalls.add(Triple(method, path, body))
                return JSONObject().put("ok", true)
            }

            override fun requestGuardedPost(
                path: String,
                body: JSONObject?,
                canWrite: () -> Boolean,
            ): JSONObject {
                if (!canWrite()) throw ExtensionWriteNotAuthorizedException()
                httpCalls.add(Triple("POST", path, body))
                return JSONObject().put("ok", true)
            }
        }

        override fun showToast(message: String) {
            toasts.add(message)
        }

        override fun localizedString(resId: Int, vararg args: Any): String =
            if (args.isEmpty()) "res:$resId" else "res:$resId:${args.joinToString(",")}"

        override fun formatError(error: Throwable?, scene: String): String =
            "$scene:${error?.message ?: "unknown"}"

        override fun notifySessionMutated(sessionId: String?) {
            mutatedSessions.add(sessionId)
        }

        override fun registerDiagnosticRoute(
            pathPrefix: String,
            action: String,
            uiLabelRes: Int,
            networkLabelRes: Int,
        ) {
            registeredRoutes.add(
                ExtensionDiagnosticRoute(
                    pathPrefix = pathPrefix,
                    action = action,
                    uiLabelRes = uiLabelRes,
                    networkLabelRes = networkLabelRes,
                ),
            )
        }
    }

    private fun testExtension(id: String, priority: Int): PocketFeatureExtension =
        object : PocketFeatureExtension {
            override val id: String = id
            override val priority: Int = priority

            override fun createRuntime(host: ExtensionHostServices): PocketFeatureRuntime =
                object : PocketFeatureRuntime {}
        }

    @Test
    fun featureExtensionSortOrdersByPriorityAscendingThenId() {
        val ordered = PocketFeatureExtensionLoader.sort(
            listOf(
                testExtension("z_late", priority = 200),
                testExtension("b_mid", priority = 50),
                testExtension("a_mid", priority = 50),
                testExtension("first", priority = 10),
            ),
        )
        assertEquals(listOf("first", "a_mid", "b_mid", "z_late"), ordered.map { it.id })
    }

    @Test
    fun extensionHostServicesContractsSupportKvStoreHttpRoutesAndGuardedWrites() {
        val host = FakeExtensionHostServices(stubContext(), hostId = "pc-home")
        assertEquals("pc-home", host.kvStore.hostId)
        assertEquals("fallback", host.kvStore.get("missing", "fallback"))
        host.kvStore.put("k1", "v1")
        assertEquals("v1", host.kvStore.get("k1", ""))

        val resp = host.http.request("GET", "/api/ext/sample/v1/status", null)
        assertTrue(resp.getBoolean("ok"))
        assertEquals(1, host.httpCalls.size)

        val guardedOk = host.http.requestGuardedPost("/api/ext/sample/v1/write", JSONObject().put("a", 1)) { true }
        assertTrue(guardedOk.getBoolean("ok"))

        var threwWriteAuth = false
        try {
            host.http.requestGuardedPost("/api/ext/sample/v1/write", null) { false }
        } catch (_: ExtensionWriteNotAuthorizedException) {
            threwWriteAuth = true
        }
        assertTrue(threwWriteAuth)

        host.registerDiagnosticRoute("/api/ext/sample/", "sample", uiLabelRes = 11, networkLabelRes = 22)
        assertEquals(1, host.registeredRoutes.size)
        assertEquals("/api/ext/sample/", host.registeredRoutes[0].pathPrefix)
        assertEquals("sample", host.registeredRoutes[0].action)
        assertEquals(11, host.registeredRoutes[0].uiLabelRes)
        assertEquals(22, host.registeredRoutes[0].networkLabelRes)

        host.showToast("saved")
        host.notifySessionMutated("codex:1")
        assertEquals(listOf("saved"), host.toasts)
        assertEquals(listOf("codex:1"), host.mutatedSessions)
        assertEquals("res:7:a,b", host.localizedString(7, "a", "b"))
    }

    @Test
    fun extensionHttpErrorPreservesFullTransportMetadata() {
        val detail = JSONObject().put("message", "Conflict").put("code", "OP_CONFLICT")
        val err = ExtensionHttpError(
            status = 409,
            code = "OP_CONFLICT",
            detail = detail,
            channel = "relay",
            hop = "gateway",
            upstreamStatus = 502,
            upstreamCode = "UPSTREAM_ERR",
            earlierRouteFailed = true,
            confirmedNotForwarded = false,
            beforeRequestStage = "PROBE",
            wasPreRequestRejected = false,
            wasNotForwarded = true,
            wasDefinitelyRejected = false,
        )
        assertEquals(409, err.status)
        assertEquals("OP_CONFLICT", err.code)
        assertEquals("Conflict", err.message)
        assertEquals("relay", err.channel)
        assertEquals("gateway", err.hop)
        assertEquals(502, err.upstreamStatus)
        assertEquals("UPSTREAM_ERR", err.upstreamCode)
        assertTrue(err.earlierRouteFailed)
        assertFalse(err.confirmedNotForwarded)
        assertEquals("PROBE", err.beforeRequestStage)
        assertFalse(err.wasPreRequestRejected)
        assertTrue(err.wasNotForwarded)
        assertFalse(err.wasDefinitelyRejected)
    }

    @Test
    fun pocketExtensionBootstrapRunsInstalledBackgroundRunnerAndClearsSafely() {
        PocketExtensionBootstrap.clearForTest()
        val ctx = stubContext()
        try {
            assertFalse(PocketExtensionBootstrap.isInstalled)
            assertNull(PocketExtensionBootstrap.runWithBackgroundHost(ctx) { it.kvStore.hostId })

            PocketExtensionBootstrap.install(
                object : PocketExtensionBootstrap.BackgroundHostRunner {
                    override fun <T> run(context: Context, block: (ExtensionHostServices) -> T): T =
                        block(FakeExtensionHostServices(context, hostId = "bg-host"))
                },
            )
            assertTrue(PocketExtensionBootstrap.isInstalled)
            val result = PocketExtensionBootstrap.runWithBackgroundHost(ctx) { it.kvStore.hostId }
            assertEquals("bg-host", result)
        } finally {
            PocketExtensionBootstrap.clearForTest()
        }
    }

    @Test
    fun uiPluginPlacementIncludesHomeBottomNavAndPadCommandBar() {
        val values = UiPluginPlacement.entries.toSet()
        assertTrue(UiPluginPlacement.HOME_BOTTOM_NAV in values)
        assertTrue(UiPluginPlacement.PAD_COMMAND_BAR in values)
    }

    @Test
    fun chatPlatformAndRunProgressExtensionDefaultsWorkCleanly() {
        val samplePlatform = object : ChatPlatformExtension {
            override val platformId: String = "sample_chat"
            override val aliases: Set<String> = setOf("sample_alias")
            override val displayName: String = "Sample Chat"
            override val opensRemoteModelControls: Boolean = true
            override val quickJumpPriority: Int = 10
        }
        assertTrue(samplePlatform.matchesSession("sample_chat", "sample_chat:1"))
        assertTrue(samplePlatform.matchesSession("SAMPLE_ALIAS", null))
        assertFalse(samplePlatform.matchesSession("other", "other:1"))
        assertEquals(10, samplePlatform.quickJumpPriority)
        assertEquals(0, samplePlatform.projectAssignHintRes("sample_chat:1"))
        assertNull(samplePlatform.shouldShowTelemetryStrip(emptyList(), false, false, false, false))
        assertNull(samplePlatform.remoteModelSummary("sample_chat:1"))

        val sampleProgress = object : RunProgressExtension {
            override val extensionKey: String = "sample_progress"

            @androidx.compose.runtime.Composable
            override fun InlineBlock(payload: Map<String, Any?>, nowMs: Long, onClick: () -> Unit) = Unit

            @androidx.compose.runtime.Composable
            override fun DetailBlock(payload: Map<String, Any?>, nowMs: Long) = Unit
        }
        val payload = mapOf<String, Any?>("stage" to "running")
        assertTrue(sampleProgress.matches("sample_chat", mapOf("sample_progress" to payload)))
        assertFalse(sampleProgress.matches("sample_chat", emptyMap()))
        assertTrue(sampleProgress.hasContent(payload))
        assertFalse(sampleProgress.hasContent(emptyMap()))
        assertNull(sampleProgress.resolveCompactHeadline(payload))
        assertNull(sampleProgress.formatArchivedTrace(payload))
        assertFalse(sampleProgress.needsLiveCountdownTicker(payload, 0L))
    }
}
