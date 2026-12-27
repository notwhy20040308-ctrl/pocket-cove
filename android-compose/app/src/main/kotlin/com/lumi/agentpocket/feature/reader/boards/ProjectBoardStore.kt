package com.lumi.agentpocket

import android.content.Context
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal interface ProjectBoardPrefsBacking {
    fun getString(key: String, fallback: String? = null): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

internal class SharedPrefsBoardBacking(context: Context) : ProjectBoardPrefsBacking {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun getString(key: String, fallback: String?): String? = prefs.getString(key, fallback)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    companion object {
        private const val PREFS_NAME = "agent_pocket_project_boards_v1"
    }
}

/**
 * Bounded, strictly scope-isolated, crash-safe disk cache for Project Live Board HTML snapshots.
 *
 * Security & freshness invariants (P-7YN / P-80X):
 * - Every file key hashes `scopeKey + boardId + normalizedSubPath`; cross-host / cross-gateway
 *   reads are impossible, and blank scope keys are refused.
 * - Immutable generation-addressed HTML (`brd_<boardTag>_<subTag>_<genTag>.html`) is written FIRST;
 *   atomic manifest (`brd_<boardTag>_<subTag>.manifest.json`) with length & SHA-256 is renamed LAST.
 *   Previous complete generation stays intact until manifest commit succeeds, preventing mixed-generation
 *   corruption on crash.
 * - Truncated or empty incoming payloads NEVER overwrite an existing valid snapshot.
 * - Explicit revocation (`404` / `403`) or unbind bumps the revocation fence and deletes ALL generations
 *   and legacy files immediately.
 */
internal class ProjectBoardDiskCache(
    private val rootDir: File,
    private val maxPerBoardBytes: Int = DEFAULT_MAX_PER_BOARD_BYTES,
    private val maxTotalBytes: Int = DEFAULT_MAX_TOTAL_BYTES,
) {
    private val lock = Any()

    fun readCachedRevision(
        scope: ProjectBoardScope?,
        boardId: String,
        subPath: String = "",
    ): String {
        if (scope == null || !isValidProjectBoardId(boardId)) return ""
        val normalizedSub = normalizeBoardSubPath(subPath)
        val manifest = manifestFile(scope.storageKey, boardId, normalizedSub)
        synchronized(lock) {
            if (!manifest.isFile || manifest.length() <= 0L || manifest.length() > MAX_MANIFEST_BYTES) {
                return ""
            }
            val obj = runCatching { JSONObject(manifest.readText(StandardCharsets.UTF_8)) }.getOrNull() ?: return ""
            if (obj.optInt("version", 0) != MANIFEST_VERSION) return ""
            if (obj.optString("scopeKey", "") != scope.storageKey) return ""
            if (obj.optString("boardId", "") != boardId) return ""
            if (obj.optString("subPath", "") != normalizedSub) return ""
            val htmlName = obj.optString("htmlFile", "").trim()
            val expectedLen = obj.optLong("htmlBytes", -1L)
            if (!isSafeHtmlCacheFileName(htmlName) || expectedLen <= 0L) return ""
            val htmlFile = File(rootDir, htmlName)
            if (!htmlFile.isFile || htmlFile.length() != expectedLen) return ""
            return obj.optString("contentRevision", "").trim()
        }
    }

    fun read(
        scope: ProjectBoardScope?,
        boardId: String,
        subPath: String = "",
        fallbackFileName: String = "index.html",
    ): ProjectBoardCachedSnapshot? {
        if (scope == null || !isValidProjectBoardId(boardId)) return null
        val normalizedSub = normalizeBoardSubPath(subPath)
        val manifest = manifestFile(scope.storageKey, boardId, normalizedSub)
        synchronized(lock) {
            if (!manifest.isFile || manifest.length() <= 0L || manifest.length() > MAX_MANIFEST_BYTES) {
                return null
            }
            val rawManifest = runCatching { manifest.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return null
            val obj = runCatching { JSONObject(rawManifest) }.getOrNull() ?: return null
            if (obj.optInt("version", 0) != MANIFEST_VERSION) return null
            if (obj.optString("scopeKey", "") != scope.storageKey) return null
            if (obj.optString("boardId", "") != boardId) return null
            if (obj.optString("subPath", "") != normalizedSub) return null

            val htmlName = obj.optString("htmlFile", "").trim()
            val expectedBytes = obj.optLong("htmlBytes", -1L)
            val expectedSha = obj.optString("htmlSha256", "").trim().lowercase()
            if (!isSafeHtmlCacheFileName(htmlName) ||
                expectedBytes <= 0L ||
                expectedBytes > maxPerBoardBytes.toLong() ||
                expectedSha.length != 64
            ) {
                return null
            }
            val htmlFile = File(rootDir, htmlName)
            if (!htmlFile.isFile || htmlFile.length() != expectedBytes) return null
            val htmlBytes = runCatching { htmlFile.readBytes() }.getOrNull() ?: return null
            if (htmlBytes.size.toLong() != expectedBytes) return null
            if (sha256HexBytes(htmlBytes) != expectedSha) return null

            val htmlContent = String(htmlBytes, StandardCharsets.UTF_8)
            if (htmlContent.isBlank()) return null

            val title = obj.optString("title", "").trim()
            val displayPath = obj.optString("displayPath", "").trim()
            val fileName = obj.optString("fileName", "").trim()
                .ifBlank { displayPath }
                .ifBlank { title }
                .ifBlank { fallbackFileName }
            val ext = obj.optString("ext", ".html").trim().ifBlank { ".html" }
            val contentRevision = obj.optString("contentRevision", "").trim()
            val generation = obj.optInt("bindingGeneration", 1).coerceAtLeast(1)
            val (embeddedMedia, embeddedMediaGallery) = parseEmbeddedDocumentMedia(obj.optJSONArray("embeddedMedia"))
            val embeddedAssets = parseHtmlEmbeddedAssets(obj.optJSONArray("embeddedAssets"))

            val now = System.currentTimeMillis()
            runCatching { manifest.setLastModified(now) }
            runCatching { htmlFile.setLastModified(now) }

            val payload = MarkdownDocPayload(
                fileName = fileName,
                content = htmlContent,
                truncated = false,
                revision = contentRevision,
                sourceKind = "project_board",
                displayPath = displayPath,
                title = title,
                docKind = ReaderDocumentKind.HTML,
                ext = ext,
                embeddedMedia = embeddedMedia,
                embeddedMediaGallery = embeddedMediaGallery,
                embeddedAssets = embeddedAssets,
            )
            return ProjectBoardCachedSnapshot(
                scopeKey = scope.storageKey,
                boardId = boardId,
                bindingGeneration = generation,
                subPath = normalizedSub,
                etag = obj.optString("etag", "").trim(),
                contentRevision = contentRevision,
                mtimeMs = obj.optLong("mtimeMs", 0L).coerceAtLeast(0L),
                cachedAtMs = obj.optLong("cachedAtMs", 0L).coerceAtLeast(0L),
                payload = payload,
            )
        }
    }

    /**
     * Persists a validated snapshot using immutable generation-addressed HTML + atomic manifest.
     * Returns `false` and preserves any existing good snapshot if [payload] is truncated, blank,
     * exceeds [maxPerBoardBytes], or if [shouldCommit] returns `false` (e.g. revoked mid-write).
     */
    fun writeIfValid(
        scope: ProjectBoardScope?,
        boardId: String,
        subPath: String,
        etag: String,
        contentRevision: String,
        mtimeMs: Long,
        payload: MarkdownDocPayload,
        bindingGeneration: Int = 1,
        rawEmbeddedMediaJson: String = "",
        rawEmbeddedAssetsJson: String = "",
        nowMs: Long = System.currentTimeMillis(),
        shouldCommit: () -> Boolean = { true },
    ): Boolean {
        if (scope == null || !isValidProjectBoardId(boardId)) return false
        if (payload.truncated || payload.content.isBlank()) return false
        val normalizedSub = normalizeBoardSubPath(subPath)
        val htmlBytes = payload.content.toByteArray(StandardCharsets.UTF_8)
        if (htmlBytes.isEmpty() || htmlBytes.size > maxPerBoardBytes) return false

        val htmlSha = sha256HexBytes(htmlBytes)
        val cleanRev = contentRevision.trim().ifBlank { payload.revision.trim() }
        val safeGen = bindingGeneration.coerceAtLeast(1)
        val prefix = entryPrefix(scope.storageKey, boardId, normalizedSub)
        val genTag = sha256Hex("$safeGen\u0000$cleanRev\u0000$htmlSha").take(16)
        val htmlFileName = "${prefix}_$genTag.html"

        val mediaArray = rawEmbeddedMediaJson.takeIf { it.isNotBlank() }?.let {
            runCatching { JSONArray(it) }.getOrNull()
        }
        val assetsArray = rawEmbeddedAssetsJson.takeIf { it.isNotBlank() }?.let {
            runCatching { JSONArray(it) }.getOrNull()
        }
        val manifestObj = JSONObject().apply {
            put("version", MANIFEST_VERSION)
            put("scopeKey", scope.storageKey)
            put("boardId", boardId)
            put("bindingGeneration", safeGen)
            put("subPath", normalizedSub)
            put("etag", etag.trim())
            put("contentRevision", cleanRev)
            put("mtimeMs", mtimeMs.coerceAtLeast(0L))
            put("cachedAtMs", nowMs)
            put("title", payload.title)
            put("displayPath", payload.displayPath)
            put("fileName", payload.fileName)
            put("ext", payload.ext.ifBlank { ".html" })
            put("htmlFile", htmlFileName)
            put("htmlBytes", htmlBytes.size.toLong())
            put("htmlSha256", htmlSha)
            if (mediaArray != null) put("embeddedMedia", mediaArray)
            if (assetsArray != null) put("embeddedAssets", assetsArray)
        }
        val manifestBytes = manifestObj.toString().toByteArray(StandardCharsets.UTF_8)
        if (manifestBytes.size > MAX_MANIFEST_BYTES || htmlBytes.size + manifestBytes.size > maxPerBoardBytes) {
            return false
        }

        synchronized(lock) {
            if (!shouldCommit()) return false
            if (!rootDir.exists()) rootDir.mkdirs()

            val htmlTarget = File(rootDir, htmlFileName)
            val htmlTmp = File(rootDir, "$htmlFileName.tmp")
            val manifestTarget = File(rootDir, "$prefix.manifest.json")
            val manifestTmp = File(rootDir, "$prefix.manifest.json.tmp")

            val htmlReady = if (htmlTarget.isFile && htmlTarget.length() == htmlBytes.size.toLong()) {
                true
            } else {
                runCatching {
                    htmlTmp.writeBytes(htmlBytes)
                    if (!htmlTmp.renameTo(htmlTarget)) {
                        htmlTarget.writeBytes(htmlBytes)
                        htmlTmp.delete()
                    }
                    true
                }.getOrDefault(false)
            }
            if (!htmlReady) {
                runCatching { htmlTmp.delete() }
                return false
            }

            if (!shouldCommit()) {
                cleanupUnreferencedHtmlLocked(prefix, manifestTarget)
                return false
            }

            val manifestCommitted = runCatching {
                manifestTmp.writeBytes(manifestBytes)
                if (manifestTarget.exists()) manifestTarget.delete()
                if (!manifestTmp.renameTo(manifestTarget)) {
                    manifestTarget.writeBytes(manifestBytes)
                    manifestTmp.delete()
                }
                true
            }.getOrDefault(false)
            if (!manifestCommitted) {
                runCatching { manifestTmp.delete() }
                cleanupUnreferencedHtmlLocked(prefix, manifestTarget)
                return false
            }

            // Remove older generations for this (scope, boardId, subPath) now that new manifest is committed,
            // plus any legacy v1 single-file `.json` snapshot.
            cleanupOldGenerationsLocked(prefix, keepHtmlName = htmlFileName)
            runCatching { legacySnapshotFile(scope.storageKey, boardId, normalizedSub).delete() }
            pruneOverflowLocked(keepManifest = manifestTarget, keepHtml = htmlTarget)
            return true
        }
    }

    fun deleteBoard(scope: ProjectBoardScope?, boardId: String) {
        if (scope == null || !isValidProjectBoardId(boardId)) return
        val boardPrefix = "brd_${boardTag(scope.storageKey, boardId)}_"
        synchronized(lock) {
            val files = rootDir.listFiles().orEmpty()
            for (f in files) {
                if (!f.isFile) continue
                if (f.name.startsWith(boardPrefix)) {
                    runCatching { f.delete() }
                    continue
                }
                if (f.name.endsWith(".json") && !f.name.endsWith(".manifest.json")) {
                    val matchesLegacy = runCatching {
                        val obj = JSONObject(f.readText(StandardCharsets.UTF_8))
                        obj.optString("scopeKey", "") == scope.storageKey &&
                            obj.optString("boardId", "") == boardId
                    }.getOrDefault(false)
                    if (matchesLegacy) {
                        runCatching { f.delete() }
                    }
                }
            }
        }
    }

    fun deleteSnapshot(scope: ProjectBoardScope?, boardId: String, subPath: String = "") {
        if (scope == null || !isValidProjectBoardId(boardId)) return
        val normalizedSub = normalizeBoardSubPath(subPath)
        val prefix = entryPrefix(scope.storageKey, boardId, normalizedSub)
        synchronized(lock) {
            val files = rootDir.listFiles().orEmpty()
            for (f in files) {
                if (f.isFile && f.name.startsWith(prefix)) {
                    runCatching { f.delete() }
                }
            }
            runCatching { legacySnapshotFile(scope.storageKey, boardId, normalizedSub).delete() }
        }
    }

    private fun boardTag(scopeKey: String, boardId: String): String =
        sha256Hex("$scopeKey\u0000$boardId").take(12)

    private fun entryPrefix(scopeKey: String, boardId: String, normalizedSub: String): String {
        val bTag = boardTag(scopeKey, boardId)
        val sTag = sha256Hex("$scopeKey\u0000$boardId\u0000$normalizedSub").take(16)
        return "brd_${bTag}_$sTag"
    }

    private fun manifestFile(scopeKey: String, boardId: String, normalizedSub: String): File =
        File(rootDir, "${entryPrefix(scopeKey, boardId, normalizedSub)}.manifest.json")

    private fun legacySnapshotFile(scopeKey: String, boardId: String, normalizedSub: String): File {
        val hex = sha256Hex("$scopeKey\u0000$boardId\u0000$normalizedSub").take(32)
        return File(rootDir, "brd_$hex.json")
    }

    private fun isSafeHtmlCacheFileName(name: String): Boolean =
        name.startsWith("brd_") && name.endsWith(".html") && !name.contains('/') && !name.contains('\\') && !name.contains("..")

    private fun cleanupOldGenerationsLocked(prefix: String, keepHtmlName: String) {
        val genPrefix = "${prefix}_"
        rootDir.listFiles().orEmpty().forEach { f ->
            if (f.isFile && f.name.startsWith(genPrefix) && f.name != keepHtmlName) {
                runCatching { f.delete() }
            }
        }
    }

    private fun cleanupUnreferencedHtmlLocked(prefix: String, manifestFile: File) {
        val referenced = if (manifestFile.isFile) {
            runCatching {
                JSONObject(manifestFile.readText(StandardCharsets.UTF_8)).optString("htmlFile", "").trim()
            }.getOrDefault("")
        } else {
            ""
        }
        cleanupOldGenerationsLocked(prefix, keepHtmlName = referenced)
    }

    private fun pruneOverflowLocked(keepManifest: File, keepHtml: File) {
        val allFiles = rootDir.listFiles()?.filter { it.isFile }.orEmpty()
        var total = allFiles.sumOf { it.length() }
        if (total <= maxTotalBytes.toLong()) return

        val referencedHtml = HashSet<String>()
        val manifests = allFiles.filter { it.name.endsWith(".manifest.json") }
        for (m in manifests) {
            val h = runCatching { JSONObject(m.readText(StandardCharsets.UTF_8)).optString("htmlFile", "").trim() }
                .getOrDefault("")
            if (h.isNotEmpty()) referencedHtml.add(h)
        }
        referencedHtml.add(keepHtml.name)

        // First drop any orphan `.tmp` or unreferenced `.html` / legacy `.json`
        for (f in allFiles) {
            if (total <= maxTotalBytes.toLong()) return
            if (f.absolutePath == keepManifest.absolutePath || f.absolutePath == keepHtml.absolutePath) continue
            val isOrphan = f.name.endsWith(".tmp") ||
                (f.name.endsWith(".html") && f.name !in referencedHtml) ||
                (f.name.endsWith(".json") && !f.name.endsWith(".manifest.json"))
            if (isOrphan) {
                val len = f.length()
                if (runCatching { f.delete() }.getOrDefault(false)) total -= len
            }
        }

        // Next evict oldest manifests along with their referenced HTML file
        val candidates = manifests
            .filter { it.absolutePath != keepManifest.absolutePath }
            .sortedBy { it.lastModified() }
        for (oldManifest in candidates) {
            if (total <= maxTotalBytes.toLong()) break
            val oldHtmlName = runCatching {
                JSONObject(oldManifest.readText(StandardCharsets.UTF_8)).optString("htmlFile", "").trim()
            }.getOrDefault("")
            val manifestLen = oldManifest.length()
            if (runCatching { oldManifest.delete() }.getOrDefault(false)) {
                total -= manifestLen
            }
            if (isSafeHtmlCacheFileName(oldHtmlName) && oldHtmlName != keepHtml.name) {
                val oldHtml = File(rootDir, oldHtmlName)
                if (oldHtml.isFile) {
                    val hLen = oldHtml.length()
                    if (runCatching { oldHtml.delete() }.getOrDefault(false)) {
                        total -= hLen
                    }
                }
            }
        }
    }

    private fun sha256Hex(value: String): String =
        sha256HexBytes(value.toByteArray(StandardCharsets.UTF_8))

    private fun sha256HexBytes(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt()
                append(Character.forDigit((v ushr 4) and 0x0f, 16))
                append(Character.forDigit(v and 0x0f, 16))
            }
        }
    }

    companion object {
        private const val MANIFEST_VERSION = 2
        private const val MAX_MANIFEST_BYTES = 512 * 1024
        internal const val DEFAULT_MAX_PER_BOARD_BYTES = 6 * 1024 * 1024
        internal const val DEFAULT_MAX_TOTAL_BYTES = 16 * 1024 * 1024
    }
}

/**
 * Strictly scope-isolated persistence for the board list cache and per-board `lastViewedContentRevision`.
 * Never falls back to a shared `"default"` scope when host/gateway/auth scope is unresolved.
 */
internal class ProjectBoardStateStore(
    private val backing: ProjectBoardPrefsBacking,
) {
    fun loadCachedBoards(scope: ProjectBoardScope?): List<ProjectBoardSummary> {
        if (scope == null) return emptyList()
        val raw = backing.getString(boardsListKey(scope.storageKey)) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    ProjectBoardSummary.parse(arr.optJSONObject(i))?.let(::add)
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveCachedBoards(scope: ProjectBoardScope?, boards: List<ProjectBoardSummary>) {
        if (scope == null) return
        val arr = JSONArray()
        boards.forEach { arr.put(it.toJson()) }
        backing.putString(boardsListKey(scope.storageKey), arr.toString())
    }

    fun loadViewedRevisions(scope: ProjectBoardScope?): Map<String, String> {
        if (scope == null) return emptyMap()
        val raw = backing.getString(viewedKey(scope.storageKey)) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val out = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "").trim()
                if (isValidProjectBoardId(k) && v.isNotEmpty()) {
                    out[k] = v
                }
            }
            out
        }.getOrDefault(emptyMap())
    }

    /**
     * Marks a specific [contentRevision] as viewed ONLY after the board UI actually rendered it.
     * Prefetch and media re-sign must never call this.
     */
    fun markDisplayedRevision(
        scope: ProjectBoardScope?,
        boardId: String,
        contentRevision: String,
    ): Map<String, String> {
        if (scope == null || !isValidProjectBoardId(boardId)) return emptyMap()
        val cleanRev = contentRevision.trim()
        val current = loadViewedRevisions(scope).toMutableMap()
        if (cleanRev.isEmpty()) return current
        if (current[boardId] == cleanRev) return current
        current[boardId] = cleanRev
        persistViewedLocked(scope, current)
        return current
    }

    fun clearBoardReadState(scope: ProjectBoardScope?, boardId: String): Map<String, String> {
        if (scope == null || !isValidProjectBoardId(boardId)) return emptyMap()
        val current = loadViewedRevisions(scope).toMutableMap()
        if (current.remove(boardId) != null) {
            persistViewedLocked(scope, current)
        }
        return current
    }

    fun hasUnreadUpdate(
        board: ProjectBoardSummary,
        viewedRevisions: Map<String, String>,
    ): Boolean {
        if (!board.available || board.contentRevision.isBlank()) return false
        return viewedRevisions[board.boardId] != board.contentRevision
    }

    private fun persistViewedLocked(scope: ProjectBoardScope, map: Map<String, String>) {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        backing.putString(viewedKey(scope.storageKey), obj.toString())
    }

    companion object {
        private fun boardsListKey(scopeKey: String): String = "boards:$scopeKey"
        private fun viewedKey(scopeKey: String): String = "viewed:$scopeKey"
    }
}

internal data class ProjectBoardListUiState(
    val scope: ProjectBoardScope? = null,
    val boards: List<ProjectBoardSummary> = emptyList(),
    val viewedRevisions: Map<String, String> = emptyMap(),
    val loading: Boolean = false,
) {
    fun hasUnread(board: ProjectBoardSummary): Boolean =
        board.available && board.contentRevision.isNotBlank() && viewedRevisions[board.boardId] != board.contentRevision

    fun boardsForProject(projectKey: String?, coordinators: ProjectCoordinators): List<ProjectBoardSummary> {
        if (projectKey.isNullOrBlank()) return boards
        val canonical = coordinators.canonicalKey(projectKey)
        return boards.filter { coordinators.canonicalKey(it.projectId) == canonical }
    }
}

internal class ProjectBoardController(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val fallbackGatewayIdProvider: () -> String,
    private val offlineDemoProvider: () -> Boolean,
    val diskCache: ProjectBoardDiskCache = ProjectBoardDiskCache(
        File(appContext.cacheDir, "project-boards-v1"),
    ),
    val stateStore: ProjectBoardStateStore = ProjectBoardStateStore(SharedPrefsBoardBacking(appContext)),
) {
    private val _uiState = MutableStateFlow(ProjectBoardListUiState())
    val uiState: StateFlow<ProjectBoardListUiState> = _uiState.asStateFlow()

    @Volatile
    private var listEtag: String? = null

    @Volatile
    private var lastSyncedMs: Long = 0L

    @Volatile
    private var activeRefreshJob: Job? = null

    @Volatile
    private var activePrefetchJob: Job? = null

    private val revocationEpochs = ConcurrentHashMap<String, AtomicLong>()
    private val inFlightDocs = ConcurrentHashMap<String, CompletableDeferred<ProjectBoardDocumentResult>>()

    private fun revocationKey(scopeKey: String, boardId: String): String = "$scopeKey\u0000$boardId"

    fun currentRevocationEpoch(scope: ProjectBoardScope, boardId: String): Long =
        revocationEpochs[revocationKey(scope.storageKey, boardId)]?.get() ?: 0L

    private fun bumpRevocationEpoch(scope: ProjectBoardScope, boardId: String): Long =
        revocationEpochs.computeIfAbsent(revocationKey(scope.storageKey, boardId)) { AtomicLong(0L) }
            .incrementAndGet()

    private fun isBoardWriteValid(scope: ProjectBoardScope, boardId: String, capturedEpoch: Long): Boolean {
        val latest = currentScope() ?: return false
        if (latest.storageKey != scope.storageKey) return false
        return currentRevocationEpoch(scope, boardId) == capturedEpoch
    }

    /**
     * Coalesces concurrent document fetches for the exact same `(scope, boardId, subPath, ifNoneMatch)`
     * so Home prefetch and an immediate user tap share a single HTTP request.
     */
    suspend fun fetchDocumentCoalesced(
        requestScope: ProjectBoardScope,
        boardId: String,
        subPath: String = "",
        fallbackFileName: String = "index.html",
        ifNoneMatch: String? = null,
    ): ProjectBoardDocumentResult {
        val normalizedSub = normalizeBoardSubPath(subPath)
        val cleanEtag = ifNoneMatch?.trim().orEmpty()
        val flightKey = "${requestScope.storageKey}\u0000$boardId\u0000$normalizedSub\u0000$cleanEtag"
        inFlightDocs[flightKey]?.let { existing ->
            return existing.await()
        }
        val created = CompletableDeferred<ProjectBoardDocumentResult>()
        val raced = inFlightDocs.putIfAbsent(flightKey, created)
        if (raced != null) {
            return raced.await()
        }
        return try {
            val result = withContext(Dispatchers.IO) {
                fetchProjectBoardDocument(
                    context = appContext,
                    store = store,
                    boardId = boardId,
                    subPath = normalizedSub,
                    fallbackFileName = fallbackFileName,
                    ifNoneMatch = cleanEtag.ifEmpty { null },
                )
            }
            created.complete(result)
            result
        } catch (cancel: CancellationException) {
            created.cancel(cancel)
            throw cancel
        } catch (t: Throwable) {
            created.completeExceptionally(t)
            throw t
        } finally {
            inFlightDocs.remove(flightKey, created)
        }
    }

    /**
     * Persists a freshly fetched board HTML snapshot off the UI path so first paint never blocks on disk I/O.
     * Protected by both scope identity and per-board revocation epoch.
     */
    fun persistSnapshotAsync(
        requestScope: ProjectBoardScope,
        boardId: String,
        subPath: String,
        updated: ProjectBoardDocumentResult.Updated,
        capturedEpoch: Long,
    ) {
        scope.launch(Dispatchers.IO) {
            if (!isBoardWriteValid(requestScope, boardId, capturedEpoch)) return@launch
            diskCache.writeIfValid(
                scope = requestScope,
                boardId = boardId,
                subPath = subPath,
                etag = updated.etag,
                contentRevision = updated.contentRevision,
                mtimeMs = updated.mtimeMs,
                payload = updated.payload,
                bindingGeneration = updated.bindingGeneration,
                rawEmbeddedMediaJson = updated.rawEmbeddedMediaJson,
                rawEmbeddedAssetsJson = updated.rawEmbeddedAssetsJson,
                shouldCommit = { isBoardWriteValid(requestScope, boardId, capturedEpoch) },
            )
        }
    }

    /**
     * Silent HTML-only prefetch of the primary Home board when Home is visible on an unmetered network
     * and the board's `contentRevision` differs from disk cache.
     * Never downloads media and NEVER clears the unread dot (`markDisplayed`).
     */
    fun prefetchPrimaryBoardIfEligible(isUnmetered: Boolean) {
        if (!isUnmetered || offlineDemoProvider()) return
        val state = _uiState.value
        val requestScope = state.scope ?: currentScope() ?: return
        val primary = state.boards.firstOrNull { it.available && it.contentRevision.isNotBlank() } ?: return
        if (activePrefetchJob?.isActive == true) return
        activePrefetchJob = scope.launch(Dispatchers.IO) {
            val cachedRev = diskCache.readCachedRevision(requestScope, primary.boardId, "")
            if (cachedRev == primary.contentRevision) return@launch
            val capturedEpoch = currentRevocationEpoch(requestScope, primary.boardId)
            try {
                val res = fetchDocumentCoalesced(
                    requestScope = requestScope,
                    boardId = primary.boardId,
                    subPath = "",
                    fallbackFileName = extractFileBasename(primary.displayPath).ifBlank { "index.html" },
                    ifNoneMatch = null,
                )
                if (!isBoardWriteValid(requestScope, primary.boardId, capturedEpoch)) return@launch
                when (res) {
                    is ProjectBoardDocumentResult.Updated -> {
                        diskCache.writeIfValid(
                            scope = requestScope,
                            boardId = primary.boardId,
                            subPath = "",
                            etag = res.etag,
                            contentRevision = res.contentRevision,
                            mtimeMs = res.mtimeMs,
                            payload = res.payload,
                            bindingGeneration = res.bindingGeneration,
                            rawEmbeddedMediaJson = res.rawEmbeddedMediaJson,
                            rawEmbeddedAssetsJson = res.rawEmbeddedAssetsJson,
                            shouldCommit = { isBoardWriteValid(requestScope, primary.boardId, capturedEpoch) },
                        )
                    }
                    is ProjectBoardDocumentResult.Revoked -> {
                        handleRevoked(primary.boardId)
                    }
                    else -> Unit
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Silent best-effort prefetch
            }
        }
    }

    fun currentScope(): ProjectBoardScope? =
        if (offlineDemoProvider()) null else ProjectBoardScope.resolve(store, fallbackGatewayIdProvider())

    fun bindCurrentScopeFromCache() {
        if (offlineDemoProvider()) {
            _uiState.value = ProjectBoardListUiState()
            listEtag = null
            return
        }
        scope.launch(Dispatchers.IO) {
            val resolved = currentScope()
            val prev = _uiState.value.scope
            if (resolved == null) {
                if (prev != null || _uiState.value.boards.isNotEmpty()) {
                    listEtag = null
                    _uiState.value = ProjectBoardListUiState()
                }
                return@launch
            }
            if (prev?.storageKey != resolved.storageKey) {
                listEtag = null
                val cachedBoards = stateStore.loadCachedBoards(resolved)
                val viewed = stateStore.loadViewedRevisions(resolved)
                _uiState.value = ProjectBoardListUiState(
                    scope = resolved,
                    boards = cachedBoards,
                    viewedRevisions = viewed,
                    loading = false,
                )
            }
        }
    }

    fun refreshBoards(force: Boolean = false, minIntervalMs: Long = 4_000L) {
        if (offlineDemoProvider()) {
            _uiState.value = ProjectBoardListUiState()
            return
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastSyncedMs < minIntervalMs && _uiState.value.boards.isNotEmpty()) {
            return
        }
        if (activeRefreshJob?.isActive == true) return
        activeRefreshJob = scope.launch(Dispatchers.IO) {
            val requestScope = currentScope()
            if (requestScope == null) {
                _uiState.value = ProjectBoardListUiState()
                return@launch
            }
            if (_uiState.value.scope?.storageKey != requestScope.storageKey) {
                listEtag = null
                _uiState.value = ProjectBoardListUiState(
                    scope = requestScope,
                    boards = stateStore.loadCachedBoards(requestScope),
                    viewedRevisions = stateStore.loadViewedRevisions(requestScope),
                    loading = true,
                )
            } else {
                _uiState.value = _uiState.value.copy(loading = true)
            }

            try {
                val res = fetchProjectBoards(appContext, store, if (force) null else listEtag)
                val latestScope = currentScope()
                if (latestScope == null || latestScope.storageKey != requestScope.storageKey) {
                    return@launch
                }
                when (res) {
                    is ProjectBoardListFetchResult.Updated -> {
                        if (res.gatewayId.isNotBlank() && res.gatewayId != requestScope.trustedGatewayId) {
                            return@launch
                        }
                        listEtag = res.etag.ifBlank { null }
                        lastSyncedMs = System.currentTimeMillis()
                        stateStore.saveCachedBoards(requestScope, res.boards)
                        val viewed = stateStore.loadViewedRevisions(requestScope)
                        _uiState.value = ProjectBoardListUiState(
                            scope = requestScope,
                            boards = res.boards,
                            viewedRevisions = viewed,
                            loading = false,
                        )
                    }
                    ProjectBoardListFetchResult.NotModified -> {
                        lastSyncedMs = System.currentTimeMillis()
                        _uiState.value = _uiState.value.copy(loading = false)
                    }
                    ProjectBoardListFetchResult.Unavailable -> {
                        _uiState.value = _uiState.value.copy(loading = false)
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                _uiState.value = _uiState.value.copy(loading = false)
            }
        }
    }

    fun markDisplayed(boardId: String, contentRevision: String) {
        val activeScope = _uiState.value.scope ?: currentScope() ?: return
        if (contentRevision.isBlank()) return
        scope.launch(Dispatchers.IO) {
            val latest = currentScope()
            if (latest == null || latest.storageKey != activeScope.storageKey) return@launch
            val updated = stateStore.markDisplayedRevision(activeScope, boardId, contentRevision)
            if (_uiState.value.scope?.storageKey == activeScope.storageKey) {
                _uiState.value = _uiState.value.copy(viewedRevisions = updated)
            }
        }
    }

    fun handleRevoked(boardId: String) {
        val activeScope = _uiState.value.scope ?: currentScope() ?: return
        bumpRevocationEpoch(activeScope, boardId)
        activePrefetchJob?.cancel()
        scope.launch(Dispatchers.IO) {
            diskCache.deleteBoard(activeScope, boardId)
            val viewed = stateStore.clearBoardReadState(activeScope, boardId)
            if (_uiState.value.scope?.storageKey == activeScope.storageKey) {
                val filtered = _uiState.value.boards.filterNot { it.boardId == boardId }
                stateStore.saveCachedBoards(activeScope, filtered)
                _uiState.value = _uiState.value.copy(boards = filtered, viewedRevisions = viewed)
            }
        }
    }

    suspend fun bindFromDocument(
        request: ReaderSheetRequest.MessageMarkdownDoc,
        title: String? = null,
    ): Result<ProjectBoardSummary> = withContext(Dispatchers.IO) {
        val requestScope = currentScope()
            ?: return@withContext Result.failure(IllegalStateException("网关未就绪"))
        val result = bindProjectBoard(
            context = appContext,
            store = store,
            request = request,
            expectedGatewayId = requestScope.trustedGatewayId,
            title = title,
        )
        result.onSuccess { board ->
            val latest = currentScope()
            if (latest != null && latest.storageKey == requestScope.storageKey) {
                listEtag = null
                val nextBoards = listOf(board) + _uiState.value.boards.filterNot { it.boardId == board.boardId }
                stateStore.saveCachedBoards(requestScope, nextBoards)
                _uiState.value = _uiState.value.copy(scope = requestScope, boards = nextBoards)
            }
        }
        result
    }

    suspend fun unbindBoard(boardId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val requestScope = currentScope()
            ?: return@withContext Result.failure(IllegalStateException("网关未就绪"))
        val result = deleteProjectBoard(
            context = appContext,
            store = store,
            boardId = boardId,
            expectedGatewayId = requestScope.trustedGatewayId,
        )
        result.onSuccess {
            bumpRevocationEpoch(requestScope, boardId)
            activePrefetchJob?.cancel()
            diskCache.deleteBoard(requestScope, boardId)
            val viewed = stateStore.clearBoardReadState(requestScope, boardId)
            val latest = currentScope()
            if (latest != null && latest.storageKey == requestScope.storageKey) {
                listEtag = null
                val nextBoards = _uiState.value.boards.filterNot { it.boardId == boardId }
                stateStore.saveCachedBoards(requestScope, nextBoards)
                _uiState.value = _uiState.value.copy(boards = nextBoards, viewedRevisions = viewed)
            }
        }
        result
    }

    fun findBoardByDisplayPath(displayPath: String): ProjectBoardSummary? {
        val clean = displayPath.trim().replace('\\', '/')
        if (clean.isEmpty()) return null
        return _uiState.value.boards.firstOrNull {
            it.displayPath.replace('\\', '/').equals(clean, ignoreCase = true)
        }
    }
}

internal data class ProjectBoardHost(
    val controller: ProjectBoardController,
    val richMediaClient: RichMediaClient,
    val onOpenBoard: (ProjectBoardSummary) -> Unit,
    val resolveFeedbackTarget: (ProjectBoardSummary) -> ProjectBoardFeedbackTarget?,
    val onOpenFeedbackDraft: (ProjectBoardSummary, ProjectBoardFeedbackTarget, BoardFeedbackContext) -> Boolean,
)

internal val LocalProjectBoardHost =
    androidx.compose.runtime.staticCompositionLocalOf<ProjectBoardHost?> { null }
