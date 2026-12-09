package com.lumi.agentpocket

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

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
        HttpClient(CIO) { configure(timeoutMillis) }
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

    private suspend inline fun <reified Wire, Domain> get(
        route: String,
        etag: String?,
        decode: (Wire) -> Domain,
    ): GatewayRead<Domain> {
        val response = http.get(origin + route) {
            header(HttpHeaders.Accept, "application/json")
            when (credential) {
                is PocketCredential.AppKey -> header("X-Pocket-App-Key", credential.value)
                is PocketCredential.Bearer -> header(HttpHeaders.Authorization, "Bearer ${credential.value}")
            }
            if (etag != null) header(HttpHeaders.IfNoneMatch, etag)
        }
        val receivedEtag = response.headers[HttpHeaders.ETag]
        return when (response.status) {
            HttpStatusCode.OK -> GatewayRead.Found(decode(response.body<Wire>()), receivedEtag)
            HttpStatusCode.NotModified -> GatewayRead.NotModified(receivedEtag ?: etag)
            else -> GatewayRead.Failed(response.status.value)
        }
    }

    override fun close() = http.close()
}

private fun io.ktor.client.HttpClientConfig<*>.configure(timeoutMillis: Long) {
    followRedirects = false
    install(HttpTimeout) {
        requestTimeoutMillis = timeoutMillis
        connectTimeoutMillis = timeoutMillis
        socketTimeoutMillis = timeoutMillis
    }
    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
}
