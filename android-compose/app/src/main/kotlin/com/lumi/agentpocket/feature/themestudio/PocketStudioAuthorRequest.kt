package com.lumi.agentpocket

import org.json.JSONObject

internal const val POCKET_STUDIO_STYLE_LIMIT = 2_000
internal val studioAuthorManifestFields =
    setOf("schemaVersion", "id", "name", "version", "author", "baseSkin", "minHostVersionCode", "description", "streamPolicy")
internal val studioAuthorHostFields = setOf("abi", "required", "optional", "module")
internal val studioAuthorTokenFields =
    setOf("material", "motion", "radiusDp", "light", "dark", "materials", "surfaces", "nativeDefaults")
internal val studioAuthorLayoutFields = PocketSlot.entries.mapTo(mutableSetOf()) { it.wire } + "edgeDock"
private const val AUTHOR_REQUEST_LIMIT = 256 * 1024

internal data class PocketStudioAuthorDraft(
    val source: PocketPack,
    val personalId: String = newPocketStudioPersonalId(),
    val style: String = ""
) {
    fun request(instructions: String): String {
        require(style.isNotBlank() && style.length <= POCKET_STUDIO_STYLE_LIMIT)
        val manifest = source.manifest.publicFields(studioAuthorManifestFields).put("id", personalId)
        source.manifest.optJSONObject("host")?.let { host ->
            manifest.put("host", host.publicFields(studioAuthorHostFields))
        }
        val contract = JSONObject()
            .put("baseDigest", source.digest)
            .put("manifest", manifest)
            .put("tokens", source.tokens.publicFields(studioAuthorTokenFields))
            .put("layouts", source.layouts.publicFields(studioAuthorLayoutFields))

        val request = buildString {
            appendLine(instructions)
            appendLine()
            appendLine(style.trim())
            appendLine()
            appendLine("```json")
            appendLine(contract)
            append("```")
        }
        if (request.length > AUTHOR_REQUEST_LIMIT) throw PocketStudioSizeException()
        return request
    }
}

private fun JSONObject.publicFields(fields: Set<String>): JSONObject = JSONObject().also { result ->
    fields.forEach { key ->
        if (has(key)) result.put(key, get(key))
    }
}
