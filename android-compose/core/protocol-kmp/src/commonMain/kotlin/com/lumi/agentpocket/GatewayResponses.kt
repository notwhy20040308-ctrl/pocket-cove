package com.lumi.agentpocket

import kotlinx.serialization.Serializable

@Serializable
data class GatewayHealth(
    val ok: Boolean,
    val app: String,
    val version: String,
    val time: String,
    val gatewayId: String,
    val sessionWritesHeld: Boolean = false,
    val hostMode: String? = null,
    val adapters: Map<String, AdapterHealth> = emptyMap(),
)

@Serializable
data class AdapterHealth(val ready: Boolean = false, val detail: String = "")

@Serializable
data class TransportCapabilities(
    val version: String,
    val gatewayId: String,
    val entry: String,
    val hops: List<String>,
)

@Serializable
data class ReleaseManifest(
    val channel: String = "stable",
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val bytes: Long,
    val sha256: String,
    val signerSha256: String,
    val publishedAt: String,
    val downloadPath: String,
    val notes: String = "",
)
