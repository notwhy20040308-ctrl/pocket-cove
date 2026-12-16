package com.lumi.agentpocket

import android.content.Context
import androidx.compose.runtime.Immutable
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

internal object DeviceFilesWireRoutes {
    const val ROOTS = "/api/device/files/roots"
    const val LIST = "/api/device/files/list"
    const val PREVIEW = "/api/device/files/preview"
}

@Immutable
internal data class RemoteFileRoot(
    val id: String,
    val label: String,
    val path: String,
    val permission: String = "read_only",
    val writable: Boolean = false,
    val independentOfDelegation: Boolean = true,
) {
    val isReadOnly: Boolean
        get() = permission == "read_only" && !writable
}

@Immutable
internal data class RemoteFileRootsResponse(
    val gatewayId: String,
    val permission: String,
    val writable: Boolean,
    val independentOfDelegation: Boolean,
    val maxPreviewBytes: Int,
    val roots: List<RemoteFileRoot>,
) {
    val isReadOnly: Boolean
        get() = permission == "read_only" && !writable
}

@Immutable
internal data class RemoteFileEntry(
    val name: String,
    val relativePath: String,
    val isDir: Boolean,
    val size: Long,
    val mtimeMs: Long,
)

@Immutable
internal data class RemoteDirectoryListing(
    val gatewayId: String,
    val rootId: String,
    val rootLabel: String,
    val relativePath: String,
    val permission: String,
    val independentOfDelegation: Boolean,
    val truncated: Boolean,
    val entries: List<RemoteFileEntry>,
)

@Immutable
internal data class RemoteFilePreview(
    val gatewayId: String,
    val rootId: String,
    val rootLabel: String,
    val relativePath: String,
    val name: String,
    val permission: String,
    val independentOfDelegation: Boolean,
    val content: String,
    val truncated: Boolean,
    val byteLength: Long,
    val previewByteLength: Int,
    val sha256: String,
    val sha256Scope: String,
    val mtimeMs: Long,
)

@Immutable
internal data class DirectoryBreadcrumb(
    val label: String,
    val relativePath: String,
)

internal object RemoteDirectoryPath {
    private val ROOT_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
    private val WINDOWS_DRIVE_REGEX = Regex("^[A-Za-z]:")
    private val FORBIDDEN_CHARS_REGEX = Regex("[<>|?*\"%:]")
    private val FORBIDDEN_SEGMENTS = setOf(
        ".git",
        ".ssh",
        ".aws",
        ".system_generated",
        "keys",
        "secrets",
        "secret",
        "credentials",
        "credential",
        "node_modules",
    )

    fun isValidRootId(rootId: String): Boolean = ROOT_ID_REGEX.matches(rootId)

    fun isForbiddenSegment(segment: String): Boolean {
        if (segment.isEmpty() || segment == "." || segment == "..") return true
        if (segment.any { it.code < 0x20 || it.code == 0x7F }) return true
        if (FORBIDDEN_CHARS_REGEX.containsMatchIn(segment)) return true
        if (segment.endsWith('.') || segment.endsWith(' ')) return true
        val lower = segment.lowercase(Locale.ROOT)
        if (lower in FORBIDDEN_SEGMENTS) return true
        if (lower == ".env" || lower.startsWith(".env.")) return true
        return false
    }

    /**
     * Validates and normalizes a relative path within an allowed root.
     * Returns `null` for any traversal (`..`), absolute path, backslash, control char, or protected segment.
     */
    fun normalizeRelativePath(raw: String): String? {
        if (raw.isEmpty()) return ""
        if (raw.length > 1024 || raw.any { it.code < 0x20 || it.code == 0x7F }) return null
        if (raw.startsWith("/") || raw.startsWith("\\") || raw.startsWith("~") || WINDOWS_DRIVE_REGEX.containsMatchIn(raw)) {
            return null
        }
        if (raw.contains('\\')) return null
        val segments = raw.split('/')
        if (segments.any { isForbiddenSegment(it) }) return null
        return segments.joinToString("/")
    }

    fun parentRelativePath(relativePath: String): String {
        val clean = normalizeRelativePath(relativePath) ?: return ""
        val idx = clean.lastIndexOf('/')
        return if (idx < 0) "" else clean.substring(0, idx)
    }

    fun breadcrumbs(rootLabel: String, relativePath: String): List<DirectoryBreadcrumb> {
        val safeRoot = rootLabel.ifBlank { "/" }
        val clean = normalizeRelativePath(relativePath).orEmpty()
        if (clean.isEmpty()) return listOf(DirectoryBreadcrumb(label = safeRoot, relativePath = ""))
        val crumbs = mutableListOf(DirectoryBreadcrumb(label = safeRoot, relativePath = ""))
        val parts = clean.split('/')
        val acc = StringBuilder()
        for (part in parts) {
            if (acc.isNotEmpty()) acc.append('/')
            acc.append(part)
            crumbs.add(DirectoryBreadcrumb(label = part, relativePath = acc.toString()))
        }
        return crumbs
    }

    fun buildListPath(rootId: String, relativePath: String = ""): String {
        require(isValidRootId(rootId)) { "Invalid root id" }
        val cleanRel = requireNotNull(normalizeRelativePath(relativePath)) { "Unsafe relative path" }
        val encodedRoot = URLEncoder.encode(rootId, StandardCharsets.UTF_8.name())
        if (cleanRel.isEmpty()) return "${DeviceFilesWireRoutes.LIST}?root=$encodedRoot"
        val encodedRel = URLEncoder.encode(cleanRel, StandardCharsets.UTF_8.name())
        return "${DeviceFilesWireRoutes.LIST}?root=$encodedRoot&path=$encodedRel"
    }

    fun buildPreviewPath(rootId: String, relativePath: String): String {
        require(isValidRootId(rootId)) { "Invalid root id" }
        val cleanRel = requireNotNull(normalizeRelativePath(relativePath)) { "Unsafe relative path" }
        require(cleanRel.isNotEmpty()) { "Preview path must not be empty" }
        val encodedRoot = URLEncoder.encode(rootId, StandardCharsets.UTF_8.name())
        val encodedRel = URLEncoder.encode(cleanRel, StandardCharsets.UTF_8.name())
        return "${DeviceFilesWireRoutes.PREVIEW}?root=$encodedRoot&path=$encodedRel"
    }

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KiB", safe / 1024.0)
            else -> String.format(Locale.US, "%.2f MiB", safe / (1024.0 * 1024.0))
        }
    }
}

internal object RemoteDirectoryBrowserParser {
    private const val DEFAULT_MAX_PREVIEW_BYTES = 64 * 1024

    fun parseRoots(json: JSONObject): RemoteFileRootsResponse {
        val permission = normalizePermission(json.optString("permission", "read_only"))
        val writable = permission != "read_only" && json.optBoolean("writable", false)
        val independent = json.optBoolean("independentOfDelegation", true)
        val maxPreview = json.optInt("maxPreviewBytes", DEFAULT_MAX_PREVIEW_BYTES).coerceAtLeast(1024)
        val gatewayId = json.optString("gatewayId", "").trim()
        val array = json.optJSONArray("roots")
        val roots = buildList {
            if (array != null) {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optString("id", "").trim()
                    if (!RemoteDirectoryPath.isValidRootId(id)) continue
                    val itemPerm = normalizePermission(item.optString("permission", permission))
                    val itemWritable = itemPerm != "read_only" && item.optBoolean("writable", false)
                    add(
                        RemoteFileRoot(
                            id = id,
                            label = item.optString("label", "").trim().ifEmpty { id },
                            path = item.optString("path", "").trim(),
                            permission = itemPerm,
                            writable = itemWritable,
                            independentOfDelegation = item.optBoolean("independentOfDelegation", independent),
                        ),
                    )
                }
            }
        }
        return RemoteFileRootsResponse(
            gatewayId = gatewayId,
            permission = permission,
            writable = writable,
            independentOfDelegation = independent,
            maxPreviewBytes = maxPreview,
            roots = roots,
        )
    }

    fun parseListing(json: JSONObject): RemoteDirectoryListing {
        val rootObj = json.optJSONObject("root")
        val rootId = rootObj?.optString("id", "")?.trim().orEmpty()
        val rootLabel = rootObj?.optString("label", "")?.trim().orEmpty().ifEmpty { rootId }
        val permission = normalizePermission(json.optString("permission", "read_only"))
        val independent = json.optBoolean("independentOfDelegation", true)
        val rawPath = json.optString("path", "").trim()
        val cleanPath = RemoteDirectoryPath.normalizeRelativePath(rawPath) ?: ""
        val array = json.optJSONArray("entries")
        val entries = buildList {
            if (array != null) {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val name = item.optString("name", "").trim()
                    val rel = item.optString("relativePath", "").trim()
                    val safeRel = RemoteDirectoryPath.normalizeRelativePath(rel)
                    if (name.isEmpty() || safeRel.isNullOrEmpty() || RemoteDirectoryPath.isForbiddenSegment(name)) {
                        continue
                    }
                    add(
                        RemoteFileEntry(
                            name = name,
                            relativePath = safeRel,
                            isDir = item.optBoolean("isDir", false),
                            size = item.optLong("size", 0L).coerceAtLeast(0L),
                            mtimeMs = item.optLong("mtimeMs", 0L).coerceAtLeast(0L),
                        ),
                    )
                }
            }
        }
        return RemoteDirectoryListing(
            gatewayId = json.optString("gatewayId", "").trim(),
            rootId = rootId,
            rootLabel = rootLabel,
            relativePath = cleanPath,
            permission = permission,
            independentOfDelegation = independent,
            truncated = json.optBoolean("truncated", false),
            entries = entries,
        )
    }

    fun parsePreview(json: JSONObject): RemoteFilePreview {
        val rootObj = json.optJSONObject("root")
        val rootId = rootObj?.optString("id", "")?.trim().orEmpty()
        val rootLabel = rootObj?.optString("label", "")?.trim().orEmpty().ifEmpty { rootId }
        val permission = normalizePermission(json.optString("permission", "read_only"))
        val independent = json.optBoolean("independentOfDelegation", true)
        val rawPath = json.optString("path", "").trim()
        val safePath = RemoteDirectoryPath.normalizeRelativePath(rawPath).orEmpty()
        val name = json.optString("name", "").trim().ifEmpty { safePath.substringAfterLast('/') }
        val content = json.optString("content", "")
        val byteLength = json.optLong("byteLength", content.encodeToByteArray().size.toLong()).coerceAtLeast(0L)
        val previewByteLength = json.optInt("previewByteLength", content.encodeToByteArray().size).coerceAtLeast(0)
        return RemoteFilePreview(
            gatewayId = json.optString("gatewayId", "").trim(),
            rootId = rootId,
            rootLabel = rootLabel,
            relativePath = safePath,
            name = name,
            permission = permission,
            independentOfDelegation = independent,
            content = content,
            truncated = json.optBoolean("truncated", false),
            byteLength = byteLength,
            previewByteLength = previewByteLength,
            sha256 = json.optString("sha256", "").trim().lowercase(Locale.ROOT),
            sha256Scope = json.optString("sha256Scope", "full").trim(),
            mtimeMs = json.optLong("mtimeMs", 0L).coerceAtLeast(0L),
        )
    }

    private fun normalizePermission(raw: String?): String {
        val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return clean.ifEmpty { "read_only" }
    }
}

internal class RemoteDirectoryBrowserClient(
    private val expectedGatewayId: String = "",
    private val requestGet: (String) -> JSONObject,
) {
    private fun verifiedGet(path: String): JSONObject {
        val response = requestGet(path)
        val observedId = response.optString("gatewayId", "").trim()
        if (expectedGatewayId.isNotBlank() && observedId.isNotBlank() && !observedId.equals(expectedGatewayId, ignoreCase = true)) {
            throw DestinationRefused()
        }
        return response
    }

    fun fetchRoots(): RemoteFileRootsResponse =
        RemoteDirectoryBrowserParser.parseRoots(verifiedGet(DeviceFilesWireRoutes.ROOTS))

    fun fetchListing(rootId: String, relativePath: String = ""): RemoteDirectoryListing =
        RemoteDirectoryBrowserParser.parseListing(verifiedGet(RemoteDirectoryPath.buildListPath(rootId, relativePath)))

    fun fetchPreview(rootId: String, relativePath: String): RemoteFilePreview =
        RemoteDirectoryBrowserParser.parsePreview(verifiedGet(RemoteDirectoryPath.buildPreviewPath(rootId, relativePath)))

    companion object {
        fun forHost(context: Context, host: HostEntry): RemoteDirectoryBrowserClient =
            RemoteDirectoryBrowserClient(expectedGatewayId = host.gatewayId) { path ->
                PocketStore(context.applicationContext, host.hostId).use { store ->
                    PocketHttp.request(context.applicationContext, store, "GET", path, null)
                }
            }
    }
}
