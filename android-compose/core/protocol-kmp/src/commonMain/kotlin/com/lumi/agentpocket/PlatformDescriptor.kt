package com.lumi.agentpocket

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class PlatformDescriptor(
    val id: String,
    val label: String,
    val iconKey: String,
    val accentColor: String?,
    val quotaModel: String,
    val accountRef: String?,
    val ready: Boolean,
    val capabilities: Set<String>,
    val requiresInitialMessage: Boolean = false,
    val createPolicySupported: Boolean = false,
    val attachmentMode: String = "none",
    val browserBridgeSupported: Boolean = false,
    val browserBridgeConfigured: Boolean = false,
    val browserBridgeConnected: Boolean = false,
    val browserBridgeLaunchable: Boolean = false,
) {
    companion object {
        fun parseCatalogue(rawJson: String): Map<String, PlatformDescriptor> =
            parseCatalogue(Json.parseToJsonElement(rawJson).jsonObject)

        internal fun parseCatalogue(body: JsonObject): Map<String, PlatformDescriptor> =
            body.getValue("platforms").jsonArray.associate { row ->
                val item = row.jsonObject
                val id = item.getValue("id").jsonPrimitive.content
                val caps = item.getValue("capabilities").jsonObject
                val account = item["accountQuota"] as? JsonObject
                val meta = item["platformMeta"] as? JsonObject
                val bridge = item["browserBridge"] as? JsonObject
                id to PlatformDescriptor(
                    id = id,
                    label = item.getValue("label").jsonPrimitive.content,
                    iconKey = item.text("iconKey") ?: "agent",
                    accentColor = item.text("accentColor")?.takeIf { it.isNotBlank() },
                    quotaModel = item.text("quotaModel") ?: "none",
                    accountRef = account?.text("accountRef")?.takeIf { it.isNotBlank() },
                    ready = (item["ready"] as? JsonPrimitive)?.booleanOrNull == true,
                    capabilities = caps.filterValues { it == JsonPrimitive(true) }.keys.toSet(),
                    requiresInitialMessage = (meta?.get("requiresInitialMessage") as? JsonPrimitive)?.booleanOrNull == true,
                    createPolicySupported = (meta?.get("createPolicySupported") as? JsonPrimitive)?.booleanOrNull == true,
                    attachmentMode = caps.text("attachmentMode") ?: "none",
                    browserBridgeSupported = (bridge?.get("supported") as? JsonPrimitive)?.booleanOrNull == true,
                    browserBridgeConfigured = (bridge?.get("configured") as? JsonPrimitive)?.booleanOrNull == true,
                    browserBridgeConnected = (bridge?.get("connected") as? JsonPrimitive)?.booleanOrNull == true,
                    browserBridgeLaunchable = (bridge?.get("launchable") as? JsonPrimitive)?.booleanOrNull == true,
                )
            }
    }
}

internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
