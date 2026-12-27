package com.lumi.agentpocket

import android.content.Context
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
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
 * Bounded, strictly scope-isolated disk cache for Project Live Board HTML snapshots.
 *
 * Security & freshness invariants (P-7YN):
 * - Every file key hashes `scopeKey + boardId + normalizedSubPath`; cross-host / cross-gateway
 *   reads are impossible, and blank scope keys are refused.
 * - Truncated or empty incoming payloads NEVER overwrite an existing valid snapshot.
 * - Explicit revocation (`404` / `403`) or unbind deletes the cached snapshot immediately.
 */
internal class ProjectBoardDiskCache(
    private val rootDir: File,
    private val maxPerBoardBytes: Int = DEFAULT_MAX_PER_BOARD_BYTES,
    private val maxTotalBytes: Int = DEFAULT_MAX_TOTAL_BYTES,
) {
    private val lock = Any()

    fun read(
        scope: ProjectBoardScope?,
        boardId: String,
        subPath: String = "",
        fallbackFileName: String = "index.html",
    ): ProjectBoardCachedSnapshot? {
        if (scope == null || !isValidProjectBoardId(boardId)) return null
        val normalizedSub = normalizeBoardSubPath(subPath)
        val file = snapshotFile(scope.storageKey, boardId, normalizedSub)
        synchronized(lock) {
            if (!file.isFile || file.length() <= 0L || file.length() > maxPerBoardBytes.toLong()) {
                return null
            }
            val raw = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return null
            val wrapper = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            if (wrapper.optString("scopeKey", "") != scope.storageKey) return null
            if (wrapper.optString("boardId", "") != boardId) return null
            if (wrapper.optString("subPath", "") != normalizedSub) return null
            val bodyObj = wrapper.optJSONObject("body") ?: return null
            val payload = parseMarkdownDocResponse(bodyObj, fallbackFileName) ?: return null
            if (payload.content.isBlank()) return null
            runCatching { file.setLastModified(System.currentTimeMillis()) }
            return ProjectBoardCachedSnapshot(
                scopeKey = scope.storageKey,
                boardId = boardId,
                subPath = normalizedSub,
                etag = wrapper.optString("etag", "").trim(),
                contentRevision = wrapper.optString("contentRevision", "").trim(),
                mtimeMs = wrapper.optLong("mtimeMs", 0L).coerceAtLeast(0L),
                cachedAtMs = wrapper.optLong("cachedAtMs", 0L).coerceAtLeast(0L),
                payload = payload,
            )
        }
    }

    /**
     * Persists a validated snapshot atomically. Returns `false` and preserves any existing good
     * snapshot if [payload] is truncated, blank, or exceeds [maxPerBoardBytes].
     */
    fun writeIfValid(
        scope: ProjectBoardScope?,
        boardId: String,
        subPath: String,
        etag: String,
        contentRevision: String,
        mtimeMs: Long,
        payload: MarkdownDocPayload,
        rawBodyJson: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (scope == null || !isValidProjectBoardId(boardId)) return false
        if (payload.truncated || payload.content.isBlank() || rawBodyJson.isBlank()) return false
        val bodyObj = runCatching { JSONObject(rawBodyJson) }.getOrNull() ?: return false
        val normalizedSub = normalizeBoardSubPath(subPath)
        val wrapper = JSONObject().apply {
            put("scopeKey", scope.storageKey)
            put("boardId", boardId)
            put("subPath", normalizedSub)
            put("etag", etag.trim())
            put("contentRevision", contentRevision.trim())
            put("mtimeMs", mtimeMs.coerceAtLeast(0L))
            put("cachedAtMs", nowMs)
            put("body", bodyObj)
        }
        val bytes = wrapper.toString().toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > maxPerBoardBytes) return false

        synchronized(lock) {
            if (!rootDir.exists()) rootDir.mkdirs()
            val target = snapshotFile(scope.storageKey, boardId, normalizedSub)
            val tmp = File(rootDir, "${target.name}.tmp")
            val ok = runCatching {
                tmp.writeBytes(bytes)
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    target.writeBytes(bytes)
                    tmp.delete()
                }
                true
            }.getOrDefault(false)
            if (!ok) {
                runCatching { tmp.delete() }
                return false
            }
            pruneOverflowLocked(keepFile = target)
            return true
        }
    }

    fun deleteBoard(scope: ProjectBoardScope?, boardId: String) {
        if (scope == null || !isValidProjectBoardId(boardId)) return
        synchronized(lock) {
            val files = rootDir.listFiles().orEmpty()
            for (f in files) {
                if (!f.isFile || !f.name.endsWith(".json")) continue
                val matches = runCatching {
                    val text = f.readText(StandardCharsets.UTF_8)
                    val obj = JSONObject(text)
                    obj.optString("scopeKey", "") == scope.storageKey &&
                        obj.optString("boardId", "") == boardId
                }.getOrDefault(false)
                if (matches) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    fun deleteSnapshot(scope: ProjectBoardScope?, boardId: String, subPath: String = "") {
        if (scope == null || !isValidProjectBoardId(boardId)) return
        val normalizedSub = normalizeBoardSubPath(subPath)
        synchronized(lock) {
            runCatching { snapshotFile(scope.storageKey, boardId, normalizedSub).delete() }
        }
    }

    private fun snapshotFile(scopeKey: String, boardId: String, normalizedSub: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$scopeKey\u0000$boardId\u0000$normalizedSub".toByteArray(StandardCharsets.UTF_8))
        val hex = buildString(32) {
            for (i in 0 until 16) {
                val b = digest[i].toInt()
                append(Character.forDigit((b ushr 4) and 0x0f, 16))
                append(Character.forDigit(b and 0x0f, 16))
            }
        }
        return File(rootDir, "brd_$hex.json")
    }

    private fun pruneOverflowLocked(keepFile: File) {
        val files = rootDir.listFiles()?.filter { it.isFile && it.name.endsWith(".json") }.orEmpty()
        var total = files.sumOf { it.length() }
        if (total <= maxTotalBytes.toLong()) return
        val candidates = files
            .filter { it.absolutePath != keepFile.absolutePath }
            .sortedBy { it.lastModified() }
        for (old in candidates) {
            if (total <= maxTotalBytes.toLong()) break
            val len = old.length()
            if (runCatching { old.delete() }.getOrDefault(false)) {
                total -= len
            }
        }
    }

    companion object {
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
