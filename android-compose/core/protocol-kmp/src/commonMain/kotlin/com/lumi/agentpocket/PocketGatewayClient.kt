package com.lumi.agentpocket

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.random.Random

sealed interface PocketCredential {
    class AppKey(val value: String) : PocketCredential
    class Bearer(val value: String) : PocketCredential
}

sealed interface GatewayRead<out T> {
    data class Found<T>(val value: T, val etag: String?) : GatewayRead<T>
    data class NotModified(val etag: String?) : GatewayRead<Nothing>
    data class Failed(val status: Int) : GatewayRead<Nothing>
}

class PocketGatewayClient(
    gatewayOrigin: String,
    private val credential: PocketCredential,
    timeoutMillis: Long = 15_000,
    engine: HttpClientEngine? = null,
) : AutoCloseable {
    private val origin = gatewayOrigin.trimEnd('/')
    private val http = if (engine == null) {
        HttpClient(createPlatformHttpClientEngine()) { configure(timeoutMillis) }
    } else {
        HttpClient(engine) { configure(timeoutMillis) }
    }

    suspend fun health(etag: String? = null): GatewayRead<GatewayHealth> =
        get<GatewayHealth, GatewayHealth>(MobileWireRoutes.HEALTH, etag) { it }

    suspend fun platforms(etag: String? = null): GatewayRead<Map<String, PlatformDescriptor>> =
        get<JsonObject, Map<String, PlatformDescriptor>>(MobileWireRoutes.PLATFORMS, etag, PlatformDescriptor::parseCatalogue)

    suspend fun transportCapabilities(etag: String? = null): GatewayRead<TransportCapabilities> =
        get<TransportCapabilities, TransportCapabilities>(MobileWireRoutes.TRANSPORT_CAPABILITIES, etag) { it }

    suspend fun currentUpdate(etag: String? = null): GatewayRead<ReleaseManifest> =
        get<ReleaseManifest, ReleaseManifest>(MobileWireRoutes.CURRENT_UPDATE, etag) { it }

    suspend fun listSessions(
        limit: Int = 60,
        agent: String = "all",
        query: String? = null,
        etag: String? = null,
        archivedOnly: Boolean = false,
        offset: Int = 0,
        scope: String? = null,
    ): GatewayRead<SessionListResponse> =
        get<SessionListResponse, SessionListResponse>(
            MobileWireRoutes.sessions(
                limit = limit,
                agent = agent,
                query = query,
                archivedOnly = archivedOnly,
                offset = offset,
                scope = scope,
            ),
            etag,
        ) { it }

    suspend fun listArchivedSessions(
        limit: Int = 60,
        offset: Int = 0,
        agent: String = "all",
        query: String? = null,
        scope: String? = "directory",
        etag: String? = null,
    ): GatewayRead<SessionListResponse> =
        listSessions(
            limit = limit,
            agent = agent,
            query = query,
            etag = etag,
            archivedOnly = true,
            offset = offset,
            scope = scope,
        )

    suspend fun archiveSession(
        sessionId: String,
        operationId: String = generateOperationId("archive"),
    ): GatewayRead<SessionArchiveReceipt> =
        post<SessionArchiveRequest, SessionArchiveReceipt>(
            route = MobileWireRoutes.sessionArchivePath(sessionId),
            payload = SessionArchiveRequest(operationId = operationId),
        )

    suspend fun unarchiveSession(
        sessionId: String,
        operationId: String = generateOperationId("unarchive"),
    ): GatewayRead<SessionArchiveReceipt> =
        post<SessionArchiveRequest, SessionArchiveReceipt>(
            route = MobileWireRoutes.sessionUnarchivePath(sessionId),
            payload = SessionArchiveRequest(operationId = operationId),
        )

    suspend fun fetchMessages(
        sessionId: String,
        limit: Int = 50,
        before: String? = null,
        etag: String? = null,
    ): GatewayRead<SessionMessagesResponse> =
        get<SessionMessagesResponse, SessionMessagesResponse>(
            MobileWireRoutes.sessionMessages(sessionId = sessionId, limit = limit, before = before),
            etag,
        ) { it }

    suspend fun sendMessage(
        sessionId: String,
        text: String,
        operationId: String = generateOperationId(),
    ): GatewayRead<SendMessageReceipt> =
        post<SendMessageRequest, SendMessageReceipt>(
            route = MobileWireRoutes.sessionMessagesPath(sessionId),
            payload = SendMessageRequest(text = text, operationId = operationId),
        )

    suspend fun fetchMarkdownDocument(
        sessionId: String,
        messageId: String,
        refIndex: Int,
        rev: String = "",
        etag: String? = null,
    ): GatewayRead<MarkdownDocumentPayload> =
        get<MarkdownDocumentWireResponse, MarkdownDocumentPayload>(
            MobileWireRoutes.markdownDocument(
                sessionId = sessionId,
                messageId = messageId,
                refIndex = refIndex,
                rev = rev,
            ),
            etag,
        ) { wire ->
            wire.toPayload(
                fallbackSessionId = sessionId,
                fallbackMessageId = messageId,
                fallbackRefIndex = refIndex,
            )
        }

    private suspend inline fun <reified Wire, Domain> get(
        route: String,
        etag: String?,
        decode: (Wire) -> Domain,
    ): GatewayRead<Domain> {
        val response = http.get(origin + route) {
            applyAuthHeaders()
            if (etag != null) header(HttpHeaders.IfNoneMatch, etag)
        }
        val receivedEtag = response.headers[HttpHeaders.ETag]
        return when (response.status) {
            HttpStatusCode.OK -> GatewayRead.Found(decode(response.body<Wire>()), receivedEtag)
            HttpStatusCode.NotModified -> GatewayRead.NotModified(receivedEtag ?: etag)
            else -> GatewayRead.Failed(response.status.value)
        }
    }

    private suspend inline fun <reified Body, reified Response> post(
        route: String,
        payload: Body,
    ): GatewayRead<Response> {
        val response = http.post(origin + route) {
            applyAuthHeaders()
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
        val receivedEtag = response.headers[HttpHeaders.ETag]
        return if (response.status.value in 200..299) {
            GatewayRead.Found(response.body<Response>(), receivedEtag)
        } else {
            GatewayRead.Failed(response.status.value)
        }
    }

    private fun HttpRequestBuilder.applyAuthHeaders() {
        header(HttpHeaders.Accept, "application/json")
        when (credential) {
            is PocketCredential.AppKey -> header("X-Pocket-App-Key", credential.value)
            is PocketCredential.Bearer -> header(HttpHeaders.Authorization, "Bearer ${credential.value}")
        }
    }

    override fun close() = http.close()

    companion object {
        fun createWithAppKey(
            gatewayOrigin: String,
            appKey: String,
            timeoutMillis: Long = 15_000,
        ): PocketGatewayClient = PocketGatewayClient(
            gatewayOrigin = gatewayOrigin,
            credential = PocketCredential.AppKey(appKey),
            timeoutMillis = timeoutMillis,
            engine = null,
        )

        fun createWithBearer(
            gatewayOrigin: String,
            bearerToken: String,
            timeoutMillis: Long = 15_000,
        ): PocketGatewayClient = PocketGatewayClient(
            gatewayOrigin = gatewayOrigin,
            credential = PocketCredential.Bearer(bearerToken),
            timeoutMillis = timeoutMillis,
            engine = null,
        )

        fun generateOperationId(prefix: String = "pocket"): String {
            val hex = "0123456789abcdef"
            val suffix = CharArray(24) { hex[Random.nextInt(hex.length)] }.concatToString()
            return "${prefix}_$suffix"
        }
    }
}

private fun io.ktor.client.HttpClientConfig<*>.configure(timeoutMillis: Long) {
    followRedirects = false
    install(HttpTimeout) {
        requestTimeoutMillis = timeoutMillis
        connectTimeoutMillis = timeoutMillis
        socketTimeoutMillis = timeoutMillis
    }
    install(ContentNegotiation) {
        json(
            Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
            },
        )
    }
}
