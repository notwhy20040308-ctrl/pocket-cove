package com.lumi.agentpocket

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.JsonConvertException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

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
            assertEquals(true, platform.requiresInitialMessage)
            assertNull(platform.accentColor)
            assertEquals(listOf("gateway"), assertIs<GatewayRead.Found<TransportCapabilities>>(client.transportCapabilities()).value.hops)
            val update = assertIs<GatewayRead.Found<ReleaseManifest>>(client.currentUpdate()).value
            assertEquals(21L, update.versionCode)
            assertEquals("发布说明", update.notes)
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
