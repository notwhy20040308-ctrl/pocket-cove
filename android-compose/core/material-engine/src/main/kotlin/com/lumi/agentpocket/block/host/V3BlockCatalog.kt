package com.lumi.agentpocket.block.host

import androidx.compose.runtime.Immutable
import com.lumi.agentpocket.material.engine.V3ThemeCatalog
import org.json.JSONArray
import org.json.JSONObject

/**
 * A single hot-swappable DivKit building-block definition pushed from the gateway
 * (e.g. `slot = "home"`, `"project_hub"`, `"telemetry"`, `"settings"`).
 */
@Immutable
public data class V3BlockDescriptor(
    val id: String,
    val slot: String,
    val version: String,
    val divCardJson: String,
    val templatesJson: String? = null,
) {
    public companion object {
        private val SLOT_REGEX = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")

        public fun fromJson(raw: JSONObject?): V3BlockDescriptor? {
            if (raw == null) return null
            val id = raw.optString("id", "").trim().lowercase()
            val slot = raw.optString("slot", id).trim().lowercase()
            if (!SLOT_REGEX.matches(id) || !SLOT_REGEX.matches(slot)) return null
            val version = raw.optString("version", "1.0.0").trim().ifBlank { "1.0.0" }
            val cardObj = raw.optJSONObject("card")
                ?: raw.optJSONObject("div")?.optJSONObject("card")
                ?: return null
            val templatesObj = raw.optJSONObject("templates")
                ?: raw.optJSONObject("div")?.optJSONObject("templates")
            return V3BlockDescriptor(
                id = id,
                slot = slot,
                version = version,
                divCardJson = cardObj.toString(),
                templatesJson = templatesObj?.toString(),
            )
        }
    }
}

/**
 * Unified dynamic v3 catalog pushed from `GET /api/app/v3/catalog` & SSE `event: v3Catalog`.
 * Carries BOTH dynamic material themes (unified v3 Tokens + `.frag` GLES 3.0 shaders)
 * AND dynamic DivKit building blocks so adding/modifying/deleting themes OR layouts requires ZERO APK updates.
 */
@Immutable
public data class V3DynamicCatalog(
    val revision: String = "builtin",
    val themeCatalog: V3ThemeCatalog = V3ThemeCatalog(),
    val blocks: Map<String, V3BlockDescriptor> = emptyMap(),
) {
    public fun blockForSlot(slot: String): V3BlockDescriptor? =
        blocks[slot.trim().lowercase()]

    public companion object {
        public fun fromJson(raw: JSONObject?): V3DynamicCatalog {
            if (raw == null) return V3DynamicCatalog()
            val revision = raw.optString("revision", "").trim().ifBlank { "unknown" }
            val themeCatalog = V3ThemeCatalog.fromJson(raw)
            val blocksMap = LinkedHashMap<String, V3BlockDescriptor>()
            val blocksArr: JSONArray? = raw.optJSONArray("blocks")
            if (blocksArr != null) {
                for (i in 0 until blocksArr.length()) {
                    val block = V3BlockDescriptor.fromJson(blocksArr.optJSONObject(i)) ?: continue
                    blocksMap[block.slot] = block
                }
            }
            return V3DynamicCatalog(
                revision = revision,
                themeCatalog = themeCatalog,
                blocks = blocksMap,
            )
        }
    }
}
