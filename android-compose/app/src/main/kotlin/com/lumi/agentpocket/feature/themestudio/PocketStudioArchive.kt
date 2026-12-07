package com.lumi.agentpocket

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal const val POCKET_STUDIO_MIME = "application/vnd.pocketcove.theme+zip"
internal const val POCKET_STUDIO_DOCUMENT_LIMIT = 12 * 1024 * 1024
internal const val POCKET_STUDIO_PASTE_LIMIT = 512 * 1024

private const val ASSETS_LIMIT = 8 * 1024 * 1024
private const val MEMBER_LIMIT = 64
private const val JSON_DEPTH_LIMIT = 64
private const val SIGNATURE_MEMBER = "signature.json"
private val studioProvenanceFields = setOf("origin", "signature", "signatureAlgorithm")
private val packageDocuments = listOf("manifest", "tokens", "layouts")
private val archiveDigest = Regex("[0-9a-f]{64}")
private val jsonFence = Regex("(?im)^ {0,3}```(?:json)?[ \\t]*\\r?\\n(.*?)^ {0,3}```[ \\t]*$", RegexOption.DOT_MATCHES_ALL)

internal class PocketStudioSizeException : IOException()
internal class PocketStudioSourceMissingException : IllegalArgumentException()

internal fun newPocketStudioPersonalId(): String = "personal-${UUID.randomUUID()}"

internal data class PocketStudioDraft(
    val base: PocketPack,
    val id: String,
    val name: String,
    val tokens: String,
    val layouts: String,
    val streamPolicy: StreamPolicy = base.streamPolicy
) {
    companion object {
        fun copyOf(pack: PocketPack, name: String) = PocketStudioDraft(
            base = pack,
            id = newPocketStudioPersonalId(),
            name = name.limitPackLabel(),
            tokens = pack.tokens.toString(2),
            layouts = pack.layouts.toString(2)
        )
    }

    fun archive(): ByteArray {
        require(name.isValidPackLabel()) { "manifest.name" }
        val manifest = JSONObject(base.manifest.toString()).apply {
            put("id", id)
            put("name", name.trim())
            studioProvenanceFields.forEach { remove(it) }
            writeStudioStreamPolicy(base.streamPolicy, streamPolicy)
        }
        val members = linkedMapOf(
            "manifest.json" to manifest.toString(2).encodeToByteArray(),
            "tokens.json" to parseObject(tokens, "tokens").toString().encodeToByteArray(),
            "layouts.json" to parseObject(layouts, "layouts").toString().encodeToByteArray()
        )
        members.putAll(base.archiveAssets())
        return writeArchive(members)
    }
}

/** Studio resolves an optional baseDigest against already inspected archives before normal package inspection. */
internal fun pocketStudioAiCandidate(text: String, sources: List<PocketPack> = emptyList()): ByteArray {
    val source = text.trim().removePrefix("\uFEFF").trimStart()
    val envelope = if (source.startsWith("{")) {
        parseObject(source, "manifest / tokens / layouts")
    } else {
        val candidates = jsonFence.findAll(source).mapNotNull { match ->
            runCatching { parseObject(match.groupValues[1], "JSON") }.getOrNull()
                ?.takeIf { json -> packageDocuments.all { json[it] is JsonObject } }
        }.take(2).toList()
        require(candidates.size == 1) { "manifest / tokens / layouts" }
        candidates.single()
    }
    // Signed candidates carry their signature in the original archive.
    require(SIGNATURE_MEMBER !in envelope && "signature" !in envelope) { SIGNATURE_MEMBER }
    val documents = packageDocuments.associateWith { key ->
        envelope[key] as? JsonObject ?: throw IllegalArgumentException(key)
    }
    val manifest = documents.getValue("manifest")
    val module = (manifest["host"] as? JsonObject)?.get("module") as? JsonPrimitive
    val base = envelope["baseDigest"]?.let { value ->
        val digest = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        require(digest != null && archiveDigest.matches(digest)) { "baseDigest" }
        val pack = sources.firstOrNull { it.digest == digest } ?: throw PocketStudioSourceMissingException()
        require(manifest["id"] != JsonPrimitive(pack.identity.id)) { "manifest.id" }
        pack
    }
    val members = linkedMapOf<String, ByteArray>()
    for ((key, document) in documents) {
        val json = if (base == null) document.toString() else restoreStudioAuthorFields(base, key, document)
        members["$key.json"] = json.encodeToByteArray()
    }
    val inherited = base?.archiveAssets()?.filterKeys { it == module?.content || !it.endsWith(".wasm") }.orEmpty()
    members.putAll(inherited)
    var assetBytes = inherited.values.sumOf { it.size }
    envelope["assets"]?.let { value ->
        val assets = value as? JsonObject ?: throw IllegalArgumentException("assets")
        require(assets.size <= MEMBER_LIMIT - packageDocuments.size) { "assets" }
        for ((path, content) in assets) {
            require(path.startsWith("assets/")) { path }
            val base64 = (content as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw IllegalArgumentException(path)
            require(base64.length <= ((ASSETS_LIMIT + 2) / 3) * 4) { path }
            val bytes = Base64.getDecoder().decode(base64)
            assetBytes += bytes.size - (inherited[path]?.size ?: 0)
            members[path] = bytes
        }
    }
    if (assetBytes > ASSETS_LIMIT || members.size > MEMBER_LIMIT) throw PocketStudioSizeException()
    return writeArchive(members)
}

// Revisions can reuse local fields the author request did not send with the share sheet.
private fun restoreStudioAuthorFields(base: PocketPack, key: String, response: JsonObject): String {
    val document = JSONObject(response.toString())
    when (key) {
        "manifest" -> {
            document.restoreOmittedFields(base.manifest, studioAuthorManifestFields + studioProvenanceFields + "host")
            document.optJSONObject("host")?.restoreOmittedFields(base.manifest.optJSONObject("host"), studioAuthorHostFields)
        }
        "tokens" -> document.restoreOmittedFields(base.tokens, studioAuthorTokenFields)
        "layouts" -> document.restoreOmittedFields(base.layouts, studioAuthorLayoutFields)
    }
    return document.toString()
}

private fun JSONObject.restoreOmittedFields(source: JSONObject?, excluded: Set<String>) {
    if (source == null) return
    for (key in source.keys()) {
        if (key !in excluded && !has(key)) put(key, source.get(key))
    }
}

internal fun pocketStudioDocumentCandidate(bytes: ByteArray, sources: List<PocketPack> = emptyList()): ByteArray {
    if (bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
        return bytes
    }
    return pocketStudioAiCandidate(bytes.decodeToString(throwOnInvalidSequence = true), sources)
}

// Inspected archives retain original Wasm bytes, even when the host only exposes decoded effects.
private fun PocketPack.archiveAssets(): Map<String, ByteArray> =
    ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
        buildMap {
            var total = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.name.startsWith("assets/") || entry.isDirectory) continue
                val bytes = pocketStudioReadBounded(zip, entry.size)
                total += bytes.size
                if (total > ASSETS_LIMIT || size >= MEMBER_LIMIT - packageDocuments.size) {
                    throw PocketStudioSizeException()
                }
                put(entry.name, bytes)
            }
        }
    }

internal fun pocketStudioReadBounded(
    input: InputStream,
    declaredLength: Long,
    checkActive: () -> Unit = {}
): ByteArray {
    if (declaredLength > POCKET_STUDIO_DOCUMENT_LIMIT) throw PocketStudioSizeException()
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    while (true) {
        checkActive()
        val count = input.read(buffer)
        if (count < 0) return output.toByteArray()
        if (count > POCKET_STUDIO_DOCUMENT_LIMIT - output.size()) throw PocketStudioSizeException()
        output.write(buffer, 0, count)
    }
}

internal fun pocketStudioFingerprint(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

private fun parseObject(text: String, document: String): JsonObject {
    var depth = 0
    var inString = false
    var escaped = false
    for (character in text) {
        if (inString) {
            if (escaped) escaped = false
            else if (character == '\\') escaped = true
            else if (character == '"') inString = false
        } else {
            when (character) {
                '"' -> inString = true
                '{', '[' -> require(++depth <= JSON_DEPTH_LIMIT) { document }
                '}', ']' -> require(--depth >= 0) { document }
            }
        }
    }
    return try {
        Json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException(document)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException(document, e)
    }
}

private fun writeArchive(members: Map<String, ByteArray>): ByteArray {
    val output = ByteArrayOutputStream()
    ZipOutputStream(output).use { archive ->
        for ((name, bytes) in members) {
            archive.putNextEntry(ZipEntry(name).apply { time = 0L })
            archive.write(bytes)
            archive.closeEntry()
        }
    }
    if (output.size() > POCKET_STUDIO_DOCUMENT_LIMIT) throw PocketStudioSizeException()
    return output.toByteArray()
}
