package com.lumi.agentpocket

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.content.TextContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.JsonConvertException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PocketGatewayClientTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    @Test
    fun decodesTheFourGatewayReadsUsingTheAppKey() = runTest {
        val engine = MockEngine { request ->
            assertEquals("sample-key", request.headers["X-Pocket-App-Key"])
            assertNull(request.headers[HttpHeaders.Authorization])
            val body = when (request.url.encodedPath) {
                "/api/health" -> """
                    {"ok":true,"app":"agent-pocket-gateway","version":"0.1.0","time":"2026-12-09T00:00:00Z",
                     "gatewayId":"pocket","adapters":{"demo":{"ready":true,"detail":"ready","newField":5}}}
                """
                "/api/agents/platforms" -> """
                    {"ok":true,"schemaVersion":1,"platforms":[{"id":"demo","label":"Demo","iconKey":"agent",
                     "ready":true,"quotaModel":"windowed","accentColor":null,"accountQuota":{"accountRef":"demo:1"},
                     "platformMeta":{"requiresInitialMessage":true},
                     "browserBridge":{"supported":true,"configured":true,"connected":false,"launchable":true},
                     "capabilities":{"canCreate":true,"canArchive":false,"canSteer":"true","attachmentMode":"local_path"}}]}
                """
                "/m/v1/json/_transport/capabilities" -> """
                    {"version":"m-v1","gatewayId":"pocket","entry":"lan","hops":["gateway"]}
                """
                "/api/app/updates/current" -> """
                    {"channel":"stable","packageName":"com.lumi.agentpocket","versionName":"1.0.1","versionCode":21,
                     "bytes":100,"sha256":"fixture","signerSha256":"fixture","publishedAt":"2026-12-09T00:00:00Z",
                     "downloadPath":"/api/app/updates/21/apk","notes":"发布说明"}
                """
                else -> error("Unexpected request: ${request.url}")
            }
            respond(body, headers = json)
        }
        withClient(engine) { client ->
            assertEquals(AdapterHealth(true, "ready"), assertIs<GatewayRead.Found<GatewayHealth>>(client.health()).value.adapters["demo"])
            val platform = assertIs<GatewayRead.Found<Map<String, PlatformDescriptor>>>(client.platforms()).value.getValue("demo")
            assertEquals("demo:1", platform.accountRef)
            assertEquals("local_path", platform.attachmentMode)
            assertEquals(setOf("canCreate"), platform.capabilities)
            assertTrue(platform.browserBridgeSupported)
            assertTrue(platform.browserBridgeConfigured)
            assertEquals(false, platform.browserBridgeConnected)
            assertTrue(platform.browserBridgeLaunchable)
            assertEquals(true, platform.requiresInitialMessage)
            assertNull(platform.accentColor)
            assertEquals(listOf("gateway"), assertIs<GatewayRead.Found<TransportCapabilities>>(client.transportCapabilities()).value.hops)
            val update = assertIs<GatewayRead.Found<ReleaseManifest>>(client.currentUpdate()).value
            assertEquals(21L, update.versionCode)
            assertEquals("发布说明", update.notes)
        }
    }

    @Test
    fun listsSessionsWithQueryEncodingAndDeserializesProjects() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("sample-key", request.headers["X-Pocket-App-Key"])
            assertEquals("/api/agents/sessions", request.url.encodedPath)
            assertEquals("25", request.url.parameters["limit"])
            assertEquals("codex", request.url.parameters["agent"])
            assertEquals("ios mvp", request.url.parameters["q"])
            respond(
                """
                {
                  "ok": true,
                  "gatewayId": "gw-local",
                  "updatedAt": "2026-12-10T06:00:00Z",
                  "hasMore": false,
                  "total": 2,
                  "sessions": [
                    {
                      "id": "codex:sess-1",
                      "agent": "codex",
                      "displayTitle": "iOS SwiftUI MVP",
                      "preview": "Enable KMP XCFramework",
                      "status": "running",
                      "writable": true,
                      "updatedAt": "2026-12-10T06:00:00Z",
                      "timestampMs": 1796882400000,
                      "turnCount": 8,
                      "project": { "id": "proj-1", "name": "AgentPocket" },
                      "capabilities": ["read", "send"]
                    },
                    {
                      "id": "antigravity:conv-2",
                      "agent": "antigravity",
                      "displayTitle": null,
                      "preview": "Fallback preview title",
                      "status": "idle",
                      "writable": false
                    }
                  ]
                }
                """,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf("application/json"),
                    HttpHeaders.ETag to listOf("\"sessions-v1\""),
                ),
            )
        }
        withClient(engine) { client ->
            val found = assertIs<GatewayRead.Found<SessionListResponse>>(
                client.listSessions(limit = 25, agent = "codex", query = "ios mvp"),
            )
            assertEquals("\"sessions-v1\"", found.etag)
            assertEquals("gw-local", found.value.gatewayId)
            assertEquals(2, found.value.sessions.size)
            val first = found.value.sessions[0]
            assertEquals("codex:sess-1", first.id)
            assertEquals("iOS SwiftUI MVP", first.resolvedTitle)
            assertEquals("AgentPocket", first.resolvedProjectName)
            assertEquals("running", first.status)
            assertEquals(listOf("read", "send"), first.capabilities)
            val second = found.value.sessions[1]
            assertEquals("Fallback preview title", second.resolvedTitle)
            assertEquals(false, second.writable)
        }
    }

    @Test
    fun fetchesMessagesWithEncodedSessionIdAndDocumentRefs() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("sample-key", request.headers["X-Pocket-App-Key"])
            assertEquals("/api/agents/sessions/codex%3Asess-1/messages", request.url.encodedPath)
            assertEquals("30", request.url.parameters["limit"])
            assertEquals("cursor:9", request.url.parameters["before"])
            respond(
                """
                {
                  "ok": true,
                  "session": {
                    "id": "codex:sess-1",
                    "agent": "codex",
                    "displayTitle": "Design Review",
                    "status": "idle",
                    "writable": true
                  },
                  "nextBefore": "cursor:8",
                  "latestEventId": "ev-42",
                  "messages": [
                    {
                      "id": "msg-1",
                      "role": "user",
                      "text": "Please draft the architecture ADR.",
                      "createdAt": "2026-12-10T06:01:00Z",
                      "status": "final"
                    },
                    {
                      "id": "msg-2",
                      "role": "assistant",
                      "text": "Draft ready: [ADR 0002](pocket-doc://ref/0)",
                      "createdAt": "2026-12-10T06:02:00Z",
                      "status": "final",
                      "documentRefs": [
                        { "refIndex": 0, "label": "docs/adr/0002-ios.md", "ext": ".md", "rev": "rev-abc" }
                      ]
                    }
                  ]
                }
                """,
                headers = json,
            )
        }
        withClient(engine) { client ->
            val found = assertIs<GatewayRead.Found<SessionMessagesResponse>>(
                client.fetchMessages(sessionId = "codex:sess-1", limit = 30, before = "cursor:9"),
            )
            assertEquals("Design Review", found.value.session?.resolvedTitle)
            assertEquals("cursor:8", found.value.nextBefore)
            assertEquals(2, found.value.messages.size)
            val assistantMsg = found.value.messages[1]
            assertEquals(1, assistantMsg.documentRefs.size)
            assertEquals(
                DocumentRef(refIndex = 0, label = "docs/adr/0002-ios.md", ext = ".md", rev = "rev-abc"),
                assistantMsg.documentRefs.single(),
            )
        }
    }

    @Test
    fun sendsMessageWithValidOperationIdAndHandles202AndErrors() = runTest {
        var callCount = 0
        val engine = MockEngine { request ->
            callCount++
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("sample-key", request.headers["X-Pocket-App-Key"])
            assertEquals("/api/agents/sessions/codex%3Asess-1/messages", request.url.encodedPath)
            val bodyText = assertIs<TextContent>(request.body).text
            val parsed = Json.parseToJsonElement(bodyText).jsonObject
            assertEquals("通过此方案", parsed["text"]?.jsonPrimitive?.content)
            val opId = parsed["operationId"]?.jsonPrimitive?.content.orEmpty()
            assertTrue(opId.matches(Regex("^[A-Za-z0-9_-]{1,128}$")), "Invalid operationId: $opId")
            if (callCount == 1) {
                respond(
                    """
                    {
                      "ok": true,
                      "operationId": "$opId",
                      "sessionId": "codex:sess-1",
                      "receiptState": "accepted",
                      "queued": false
                    }
                    """,
                    status = HttpStatusCode.Accepted,
                    headers = json,
                )
            } else {
                respond("""{"ok":false,"code":"SESSION_READ_ONLY"}""", status = HttpStatusCode.ServiceUnavailable, headers = json)
            }
        }
        withClient(engine) { client ->
            val ok = assertIs<GatewayRead.Found<SendMessageReceipt>>(
                client.sendMessage(sessionId = "codex:sess-1", text = "通过此方案", operationId = "ios_op_001"),
            )
            assertEquals("ios_op_001", ok.value.operationId)
            assertEquals("accepted", ok.value.resolvedState)

            val failed = assertIs<GatewayRead.Failed>(
                client.sendMessage(sessionId = "codex:sess-1", text = "通过此方案"),
            )
            assertEquals(503, failed.status)
        }
    }

    @Test
    fun fetchesMarkdownDocumentWithQueryParamsEtag304AndNestedFallback() = runTest {
        var calls = 0
        val engine = MockEngine { request ->
            calls++
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("sample-key", request.headers["X-Pocket-App-Key"])
            assertEquals("/api/agents/sessions/codex%3Asess-1/messages", request.url.encodedPath)
            assertEquals("document", request.url.parameters["view"])
            assertEquals("msg:1/a", request.url.parameters["messageId"])
            assertEquals("2", request.url.parameters["refIndex"])
            when (calls) {
                1 -> {
                    assertEquals("rev-9", request.url.parameters["rev"])
                    respond(
                        """
                        {
                          "ok": true,
                          "sessionId": "codex:sess-1",
                          "messageId": "msg:1/a",
                          "refIndex": 2,
                          "title": "0002-ios.md",
                          "displayPath": "docs/adr/0002-ios.md",
                          "sourceKind": "current_file",
                          "content": "# Architecture\n\nShared KMP protocol.",
                          "truncated": false,
                          "byteLength": 36,
                          "mtimeMs": 1796882400000
                        }
                        """,
                        headers = headersOf(
                            HttpHeaders.ContentType to listOf("application/json"),
                            HttpHeaders.ETag to listOf("\"doc-etag-1\""),
                        ),
                    )
                }
                2 -> {
                    assertEquals("\"doc-etag-1\"", request.headers[HttpHeaders.IfNoneMatch])
                    respond("", HttpStatusCode.NotModified)
                }
                3 -> {
                    assertNull(request.url.parameters["rev"])
                    respond(
                        """
                        {
                          "ok": true,
                          "document": {
                            "file": "plan.md",
                            "displayPath": "docs/plan.md",
                            "content": "## Plan\n- Ship iOS MVP",
                            "rev": "rev-nested"
                          }
                        }
                        """,
                        headers = json,
                    )
                }
                else -> respond("not found", HttpStatusCode.NotFound)
            }
        }
        withClient(engine) { client ->
            val first = assertIs<GatewayRead.Found<MarkdownDocumentPayload>>(
                client.fetchMarkdownDocument(
                    sessionId = "codex:sess-1",
                    messageId = "msg:1/a",
                    refIndex = 2,
                    rev = "rev-9",
                ),
            )
            assertEquals("\"doc-etag-1\"", first.etag)
            assertEquals("0002-ios.md", first.value.resolvedTitle)
            assertEquals("docs/adr/0002-ios.md", first.value.displayPath)
            assertTrue(first.value.content.contains("Shared KMP protocol."))

            val notModified = assertIs<GatewayRead.NotModified>(
                client.fetchMarkdownDocument(
                    sessionId = "codex:sess-1",
                    messageId = "msg:1/a",
                    refIndex = 2,
                    rev = "rev-9",
                    etag = "\"doc-etag-1\"",
                ),
            )
            assertEquals("\"doc-etag-1\"", notModified.etag)

            val nested = assertIs<GatewayRead.Found<MarkdownDocumentPayload>>(
                client.fetchMarkdownDocument(
                    sessionId = "codex:sess-1",
                    messageId = "msg:1/a",
                    refIndex = 2,
                ),
            )
            assertEquals("plan.md", nested.value.resolvedTitle)
            assertEquals("rev-nested", nested.value.revision)
            assertEquals("## Plan\n- Ship iOS MVP", nested.value.content)

            val missing = assertIs<GatewayRead.Failed>(
                client.fetchMarkdownDocument(
                    sessionId = "codex:sess-1",
                    messageId = "msg:1/a",
                    refIndex = 2,
                ),
            )
            assertEquals(404, missing.status)
        }
    }

    @Test
    fun preservesTheValidatorAndDoesNotDecode304Or401Bodies() = runTest {
        val etag = "\"revision-2\""
        val engine = MockEngine { request ->
            assertEquals("Bearer sample-bearer", request.headers[HttpHeaders.Authorization])
            assertNull(request.headers["X-Pocket-App-Key"])
            when (request.url.encodedPath) {
                "/api/agents/platforms" -> {
                    if (request.headers[HttpHeaders.IfNoneMatch] == null) {
                        respond(
                            """{"platforms":[]}""",
                            headers = headersOf(
                                HttpHeaders.ContentType to listOf("application/json"),
                                HttpHeaders.ETag to listOf(etag),
                            ),
                        )
                    } else {
                        assertEquals(etag, request.headers[HttpHeaders.IfNoneMatch])
                        respond("", HttpStatusCode.NotModified)
                    }
                }
                "/api/health" -> respond("not a JSON error body", HttpStatusCode.Unauthorized)
                else -> error("Unexpected request: ${request.url}")
            }
        }
        withClient(engine, PocketCredential.Bearer("sample-bearer")) { client ->
            assertEquals(GatewayRead.Found(emptyMap<String, PlatformDescriptor>(), etag), client.platforms())
            assertEquals(GatewayRead.NotModified(etag), client.platforms(etag))
            assertEquals(GatewayRead.Failed(401), client.health())
        }
    }

    @Test
    fun abortsARequestThatExceedsItsTimeout() = runTest {
        val engine = MockEngine { awaitCancellation() }
        withClient(engine, timeoutMillis = 100) { client ->
            assertFailsWith<HttpRequestTimeoutException> { client.health() }
        }
    }

    @Test
    fun listsArchivedSessionsAndArchivesOrUnarchivesWithGatewayIdentity() = runTest {
        var step = 0
        val engine = MockEngine { request ->
            step++
            when (step) {
                1 -> {
                    assertEquals(HttpMethod.Get, request.method)
                    assertEquals("/api/agents/sessions", request.url.encodedPath)
                    assertEquals("only", request.url.parameters["archived"])
                    assertEquals("directory", request.url.parameters["scope"])
                    assertEquals("release", request.url.parameters["q"])
                    assertEquals("20", request.url.parameters["offset"])
                    respond(
                        """
                        {
                          "ok": true,
                          "gatewayId": "gw-alpha",
                          "hasMore": false,
                          "total": 1,
                          "sessions": [
                            {
                              "id": "codex:arch-1",
                              "agent": "codex",
                              "displayTitle": "Release Checklist",
                              "status": "idle",
                              "writable": false,
                              "archived": true,
                              "archivedAt": "2026-12-10T07:30:00Z",
                              "capabilities": ["read", "observe", "unarchive"]
                            }
                          ]
                        }
                        """,
                        headers = json,
                    )
                }
                2 -> {
                    assertEquals(HttpMethod.Post, request.method)
                    assertEquals("/api/agents/sessions/codex%3Aarch-1/unarchive", request.url.encodedPath)
                    val parsed = Json.parseToJsonElement(assertIs<TextContent>(request.body).text).jsonObject
                    assertEquals("op_unarch_01", parsed["operationId"]?.jsonPrimitive?.content)
                    respond(
                        """{"ok":true,"gatewayId":"gw-alpha","sessionId":"codex:arch-1","archived":false}""",
                        headers = json,
                    )
                }
                3 -> {
                    assertEquals(HttpMethod.Post, request.method)
                    assertEquals("/api/agents/sessions/antigravity%3Aconv-9/archive", request.url.encodedPath)
                    respond("""{"ok":false,"error":"ARCHIVE_UNSUPPORTED"}""", HttpStatusCode.Conflict, headers = json)
                }
                else -> error("Unexpected step $step")
            }
        }
        withClient(engine) { client ->
            val listed = assertIs<GatewayRead.Found<SessionListResponse>>(
                client.listArchivedSessions(limit = 40, offset = 20, query = "release"),
            )
            assertEquals("gw-alpha", listed.value.gatewayId)
            val row = listed.value.sessions.single()
            assertEquals(true, row.archived)
            assertEquals("2026-12-10T07:30:00Z", row.archivedAt)
            assertEquals(false, row.writable)
            assertTrue("unarchive" in row.capabilities)

            val restored = assertIs<GatewayRead.Found<SessionArchiveReceipt>>(
                client.unarchiveSession("codex:arch-1", operationId = "op_unarch_01"),
            )
            assertEquals("gw-alpha", restored.value.gatewayId)
            assertEquals(false, restored.value.archived)

            val conflict = assertIs<GatewayRead.Failed>(
                client.archiveSession("antigravity:conv-9", operationId = "op_arch_02"),
            )
            assertEquals(409, conflict.status)
        }
    }

    @Test
    fun surfacesInvalidJsonFromASuccessfulResponse() = runTest {
        val engine = MockEngine { respond("{broken", headers = json) }
        withClient(engine) { client ->
            assertFailsWith<JsonConvertException> { client.health() }
        }
    }

    private suspend fun withClient(
        engine: MockEngine,
        credential: PocketCredential = PocketCredential.AppKey("sample-key"),
        timeoutMillis: Long = 15_000,
        block: suspend (PocketGatewayClient) -> Unit,
    ) {
        try {
            PocketGatewayClient("http://fixture.invalid/", credential, timeoutMillis, engine).use { block(it) }
        } finally {
            engine.close()
        }
    }
}
