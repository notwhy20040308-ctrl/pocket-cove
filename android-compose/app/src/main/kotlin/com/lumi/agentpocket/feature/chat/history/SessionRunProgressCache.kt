package com.lumi.agentpocket

import org.json.JSONObject
import com.lumi.agentpocket.SessionHistoryController.Companion.RUN_PROGRESS_CACHE_MAX_AGE_MS
import com.lumi.agentpocket.SessionHistoryController.Companion.RUN_PROGRESS_CACHE_MAX_ENTRIES

internal class SessionRunProgressCache(private val store: PocketStore) {
    private val cachedProgressBySession = object : LinkedHashMap<String, Pair<Long, RunProgressModels.RunProgressSnapshot>>(
        RUN_PROGRESS_CACHE_MAX_ENTRIES,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Pair<Long, RunProgressModels.RunProgressSnapshot>>?
        ): Boolean = size > RUN_PROGRESS_CACHE_MAX_ENTRIES
    }

    private fun pruneRunProgressCacheLocked(nowMs: Long, maxAgeMs: Long = RUN_PROGRESS_CACHE_MAX_AGE_MS) {
        val iter = cachedProgressBySession.entries.iterator()
        while (iter.hasNext()) {
            val savedAt = iter.next().value.first
            if (savedAt <= 0L || nowMs - savedAt > maxAgeMs) {
                iter.remove()
            }
        }
        while (cachedProgressBySession.size > RUN_PROGRESS_CACHE_MAX_ENTRIES) {
            val eldestKey = cachedProgressBySession.keys.firstOrNull() ?: break
            cachedProgressBySession.remove(eldestKey)
        }
    }

    fun rememberRunProgressInMemory(
        sid: String,
        progress: RunProgressModels.RunProgressSnapshot?,
        nowMs: Long = System.currentTimeMillis()
    ): Long? {
        if (sid.isBlank() || sid.startsWith("fixture:") || progress == null || !progress.hasRichContent) return null
        synchronized(cachedProgressBySession) {
            pruneRunProgressCacheLocked(nowMs)
            cachedProgressBySession[sid] = nowMs to progress
            pruneRunProgressCacheLocked(nowMs)
        }
        return nowMs
    }

    fun writeRunProgressCacheToStore(
        sid: String,
        progress: RunProgressModels.RunProgressSnapshot?,
        savedAtMs: Long
    ) {
        if (sid.isBlank() || sid.startsWith("fixture:") || progress == null || !progress.hasRichContent) return
        try {
            val wrapper = JSONObject()
                .put("savedAtMs", savedAtMs)
                .put("progress", RunProgressModels.toJson(progress))
            store.put("run_progress_cache:$sid", wrapper.toString())
        } catch (_: Exception) {
        }
    }

    fun saveRunProgressCache(sid: String, progress: RunProgressModels.RunProgressSnapshot?) {
        val savedAtMs = rememberRunProgressInMemory(sid, progress) ?: return
        writeRunProgressCacheToStore(sid, progress, savedAtMs)
    }

    fun loadCachedRunProgress(sid: String, maxAgeMs: Long = RUN_PROGRESS_CACHE_MAX_AGE_MS): RunProgressModels.RunProgressSnapshot? {
        if (sid.isBlank() || sid.startsWith("fixture:")) return null
        val nowMs = System.currentTimeMillis()
        synchronized(cachedProgressBySession) {
            pruneRunProgressCacheLocked(nowMs, maxAgeMs)
            cachedProgressBySession[sid]?.let { (savedAt, snap) ->
                if (nowMs - savedAt <= maxAgeMs) return snap
                cachedProgressBySession.remove(sid)
            }
        }
        val raw = store.get("run_progress_cache:$sid", "").trim()
        if (raw.isEmpty()) return null
        return try {
            val wrapper = JSONObject(raw)
            val savedAt = wrapper.optLong("savedAtMs", 0L)
            if (savedAt <= 0L || nowMs - savedAt > maxAgeMs) return null
            val pObj = wrapper.optJSONObject("progress") ?: return null
            val parsed = RunProgressModels.parseProgressJson(pObj)
            synchronized(cachedProgressBySession) {
                pruneRunProgressCacheLocked(nowMs, maxAgeMs)
                cachedProgressBySession[sid] = savedAt to parsed
                pruneRunProgressCacheLocked(nowMs, maxAgeMs)
            }
            parsed
        } catch (_: Exception) {
            null
        }
    }

    fun clearRunProgressCache(sid: String) {
        if (sid.isBlank()) return
        synchronized(cachedProgressBySession) { cachedProgressBySession.remove(sid) }
        store.put("run_progress_cache:$sid", "")
    }
}
