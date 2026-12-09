package com.lumi.agentpocket

import org.json.JSONObject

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
) {
    companion object {
        fun parseCatalogue(body: JSONObject): Map<String, PlatformDescriptor> {
            val platforms = body.getJSONArray("platforms")
            return buildMap {
                for (index in 0 until platforms.length()) {
                    val item = platforms.getJSONObject(index)
                    val id = item.getString("id")
                    val caps = item.getJSONObject("capabilities")
                    val account = item.optJSONObject("accountQuota")
                    val meta = item.optJSONObject("platformMeta")
                    put(id, PlatformDescriptor(
                        id = id,
                        label = item.getString("label"),
                        iconKey = item.optString("iconKey", "agent"),
                        accentColor = item.optString("accentColor", "").takeIf { it.isNotBlank() },
                        quotaModel = item.optString("quotaModel", "none"),
                        accountRef = account?.optString("accountRef", "")?.takeIf { it.isNotBlank() },
                        ready = item.optBoolean("ready"),
                        capabilities = caps.keys().asSequence().filter { caps.opt(it) == true }.toSet(),
                        requiresInitialMessage = meta?.optBoolean("requiresInitialMessage") == true,
                        createPolicySupported = meta?.optBoolean("createPolicySupported") == true,
                        attachmentMode = caps.optString("attachmentMode", "none"),
                    ))
                }
            }
        }
    }
}
