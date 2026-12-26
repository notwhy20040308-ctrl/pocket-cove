package com.lumi.agentpocket

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistence scope shared by the phone chat top bar ([ChatTopBarDensityTier]) and bottom
 * runtime progress bar ([RunProgressDensityTier]) (P-6C7 / P-6CB):
 * - [PER_SESSION]: each session remembers its own top/bottom tier independently; untouched sessions
 *   inherit the current global baseline (and users can apply a one-tap global override anytime).
 * - [GLOBAL_SYNC]: resizing or selecting a tier in any session syncs across all sessions immediately.
 */
internal enum class ChatChromeDensityScope(val storedValue: String) {
    PER_SESSION("session"),
    GLOBAL_SYNC("global");

    companion object {
        val DEFAULT: ChatChromeDensityScope = PER_SESSION

        fun fromStored(raw: String?): ChatChromeDensityScope {
            val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.storedValue == clean } ?: DEFAULT
        }
    }
}

internal data class ChatChromeDensitySnapshot(
    val scope: ChatChromeDensityScope,
    val topTier: ChatTopBarDensityTier,
    val bottomTier: RunProgressDensityTier,
    val epoch: Long = 0L,
)

/**
 * Lightweight in-process reactive signal + snapshot cache so changes made in the top overflow
 * menu (`···`) or via top/bottom gestures immediately propagate between TopBar, Composer, and
 * any other mounted chat panes without waiting on disk IO.
 */
internal object ChatChromeDensityBus {
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()
    private val cache = ConcurrentHashMap<String, ChatChromeDensitySnapshot>()

    fun cachedOrNull(cacheKey: String): ChatChromeDensitySnapshot? =
        if (cacheKey.isBlank()) null else cache[cacheKey]

    fun seedIfAbsent(cacheKey: String, snapshot: ChatChromeDensitySnapshot) {
        if (cacheKey.isNotBlank()) {
            cache.putIfAbsent(cacheKey, snapshot)
        }
    }

    fun publish(
        cacheKey: String,
        snapshot: ChatChromeDensitySnapshot,
        invalidateOthers: Boolean,
    ) {
        if (invalidateOthers) {
            cache.clear()
        }
        if (cacheKey.isNotBlank()) {
            cache[cacheKey] = snapshot
        }
        _revision.value = _revision.value + 1L
    }
}

/**
 * Pure epoch-backed policy managing per-session local overrides + global sync + O(1) global override
 * without scanning or deleting per-session keys. Legacy stored values without an epoch prefix
 * (`"l1"` / `"l2"` / `"l3"`) transparently read as epoch `0`.
 */
internal object ChatChromeDensityPolicy {
    private const val KEY_SCOPE = "chat_chrome_density_scope"
    private const val KEY_EPOCH = "chat_chrome_density_epoch"
    private const val KEY_TOP_GLOBAL = "chat_topbar_tier_global"
    private const val KEY_BOTTOM_GLOBAL = "run_progress_tier_global"

    private fun topSessionKey(sessionId: String): String = "chat_topbar_tier:${sessionId.trim()}"
    private fun bottomSessionKey(sessionId: String): String = "run_progress_tier:${sessionId.trim()}"

    private fun encodeEpochValue(epoch: Long, storedValue: String): String = "$epoch:$storedValue"

    private fun decodeEpochValue(raw: String?, currentEpoch: Long): String? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val sep = clean.indexOf(':')
        return if (sep < 0) {
            if (currentEpoch == 0L) clean else null
        } else {
            val storedEpoch = clean.substring(0, sep).toLongOrNull() ?: return null
            if (storedEpoch == currentEpoch) clean.substring(sep + 1) else null
        }
    }

    fun readSnapshot(
        get: (String) -> String?,
        sessionId: String,
    ): ChatChromeDensitySnapshot {
        val scope = ChatChromeDensityScope.fromStored(get(KEY_SCOPE))
        val epoch = get(KEY_EPOCH)?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val globalTop = ChatTopBarDensityTier.fromStored(get(KEY_TOP_GLOBAL))
        val globalBottom = RunProgressDensityTier.fromStored(get(KEY_BOTTOM_GLOBAL))
        if (scope == ChatChromeDensityScope.GLOBAL_SYNC || sessionId.isBlank()) {
            return ChatChromeDensitySnapshot(
                scope = scope,
                topTier = globalTop,
                bottomTier = globalBottom,
                epoch = epoch,
            )
        }
        val localTopRaw = decodeEpochValue(get(topSessionKey(sessionId)), epoch)
        val localBottomRaw = decodeEpochValue(get(bottomSessionKey(sessionId)), epoch)
        return ChatChromeDensitySnapshot(
            scope = scope,
            topTier = if (localTopRaw != null) ChatTopBarDensityTier.fromStored(localTopRaw) else globalTop,
            bottomTier = if (localBottomRaw != null) RunProgressDensityTier.fromStored(localBottomRaw) else globalBottom,
            epoch = epoch,
        )
    }

    fun writeTopTier(
        get: (String) -> String?,
        put: (String, String) -> Unit,
        sessionId: String,
        tier: ChatTopBarDensityTier,
    ): ChatChromeDensitySnapshot {
        val current = readSnapshot(get, sessionId)
        if (current.scope == ChatChromeDensityScope.GLOBAL_SYNC || sessionId.isBlank()) {
            val nextEpoch = current.epoch + 1L
            put(KEY_TOP_GLOBAL, tier.storedValue)
            put(KEY_BOTTOM_GLOBAL, current.bottomTier.storedValue)
            put(KEY_EPOCH, nextEpoch.toString())
            return current.copy(topTier = tier, epoch = nextEpoch)
        }
        put(topSessionKey(sessionId), encodeEpochValue(current.epoch, tier.storedValue))
        return current.copy(topTier = tier)
    }

    fun writeBottomTier(
        get: (String) -> String?,
        put: (String, String) -> Unit,
        sessionId: String,
        tier: RunProgressDensityTier,
    ): ChatChromeDensitySnapshot {
        val current = readSnapshot(get, sessionId)
        if (current.scope == ChatChromeDensityScope.GLOBAL_SYNC || sessionId.isBlank()) {
            val nextEpoch = current.epoch + 1L
            put(KEY_TOP_GLOBAL, current.topTier.storedValue)
            put(KEY_BOTTOM_GLOBAL, tier.storedValue)
            put(KEY_EPOCH, nextEpoch.toString())
            return current.copy(bottomTier = tier, epoch = nextEpoch)
        }
        put(bottomSessionKey(sessionId), encodeEpochValue(current.epoch, tier.storedValue))
        return current.copy(bottomTier = tier)
    }

    fun setScope(
        get: (String) -> String?,
        put: (String, String) -> Unit,
        sessionId: String,
        newScope: ChatChromeDensityScope,
        activeTopTier: ChatTopBarDensityTier? = null,
        activeBottomTier: RunProgressDensityTier? = null,
    ): ChatChromeDensitySnapshot {
        val current = readSnapshot(get, sessionId)
        val effectiveTop = activeTopTier ?: current.topTier
        val effectiveBottom = activeBottomTier ?: current.bottomTier
        put(KEY_SCOPE, newScope.storedValue)
        return if (newScope == ChatChromeDensityScope.GLOBAL_SYNC) {
            val nextEpoch = current.epoch + 1L
            put(KEY_TOP_GLOBAL, effectiveTop.storedValue)
            put(KEY_BOTTOM_GLOBAL, effectiveBottom.storedValue)
            put(KEY_EPOCH, nextEpoch.toString())
            ChatChromeDensitySnapshot(
                scope = newScope,
                topTier = effectiveTop,
                bottomTier = effectiveBottom,
                epoch = nextEpoch,
            )
        } else {
            ChatChromeDensitySnapshot(
                scope = newScope,
                topTier = effectiveTop,
                bottomTier = effectiveBottom,
                epoch = current.epoch,
            )
        }
    }

    fun applyGlobalOverride(
        get: (String) -> String?,
        put: (String, String) -> Unit,
        topTier: ChatTopBarDensityTier,
        bottomTier: RunProgressDensityTier,
    ): ChatChromeDensitySnapshot {
        val scope = ChatChromeDensityScope.fromStored(get(KEY_SCOPE))
        val nextEpoch = (get(KEY_EPOCH)?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L) + 1L
        put(KEY_TOP_GLOBAL, topTier.storedValue)
        put(KEY_BOTTOM_GLOBAL, bottomTier.storedValue)
        put(KEY_EPOCH, nextEpoch.toString())
        return ChatChromeDensitySnapshot(
            scope = scope,
            topTier = topTier,
            bottomTier = bottomTier,
            epoch = nextEpoch,
        )
    }

    fun readSnapshot(store: PocketStore, sessionId: String): ChatChromeDensitySnapshot =
        readSnapshot(get = { key -> store.get(key, "") }, sessionId = sessionId)

    fun writeTopTier(store: PocketStore, sessionId: String, tier: ChatTopBarDensityTier): ChatChromeDensitySnapshot =
        writeTopTier(get = { key -> store.get(key, "") }, put = store::put, sessionId = sessionId, tier = tier)

    fun writeBottomTier(store: PocketStore, sessionId: String, tier: RunProgressDensityTier): ChatChromeDensitySnapshot =
        writeBottomTier(get = { key -> store.get(key, "") }, put = store::put, sessionId = sessionId, tier = tier)

    fun setScope(
        store: PocketStore,
        sessionId: String,
        newScope: ChatChromeDensityScope,
        activeTopTier: ChatTopBarDensityTier? = null,
        activeBottomTier: RunProgressDensityTier? = null,
    ): ChatChromeDensitySnapshot = setScope(
        get = { key -> store.get(key, "") },
        put = store::put,
        sessionId = sessionId,
        newScope = newScope,
        activeTopTier = activeTopTier,
        activeBottomTier = activeBottomTier,
    )

    fun applyGlobalOverride(
        store: PocketStore,
        topTier: ChatTopBarDensityTier,
        bottomTier: RunProgressDensityTier,
    ): ChatChromeDensitySnapshot = applyGlobalOverride(
        get = { key -> store.get(key, "") },
        put = store::put,
        topTier = topTier,
        bottomTier = bottomTier,
    )
}

/**
 * Three-tier Dynamic-Island density policy for the phone chat top bar (P-67A / P-67C / P-67G):
 * - [MINIMAL_NUMERIC] (L1, default): 42dp slim pill showing pure numeric telemetry only.
 * - [COMPACT_SINGLE] (L2): 46dp single-line title (never wraps to 2 lines) + percentage badge.
 * - [FULL_EXPANDED] (L3): full 2-row controls (title, model picker, permissions, subagents, context).
 *
 * Delegates persistence to [ChatChromeDensityPolicy] (supporting both per-session local memory
 * and global sync / one-tap global override).
 */
internal enum class ChatTopBarDensityTier(val storedValue: String) {
    MINIMAL_NUMERIC("l1"),
    COMPACT_SINGLE("l2"),
    FULL_EXPANDED("l3");

    fun stepExpand(): ChatTopBarDensityTier = when (this) {
        MINIMAL_NUMERIC -> COMPACT_SINGLE
        COMPACT_SINGLE -> FULL_EXPANDED
        FULL_EXPANDED -> FULL_EXPANDED
    }

    fun stepCollapse(): ChatTopBarDensityTier = when (this) {
        MINIMAL_NUMERIC -> MINIMAL_NUMERIC
        COMPACT_SINGLE -> MINIMAL_NUMERIC
        FULL_EXPANDED -> COMPACT_SINGLE
    }

    fun cycleNext(): ChatTopBarDensityTier = when (this) {
        MINIMAL_NUMERIC -> COMPACT_SINGLE
        COMPACT_SINGLE -> FULL_EXPANDED
        FULL_EXPANDED -> MINIMAL_NUMERIC
    }

    companion object {
        val DEFAULT: ChatTopBarDensityTier = MINIMAL_NUMERIC
        const val DRAG_STEP_THRESHOLD_DP = 24f

        fun fromStored(raw: String?): ChatTopBarDensityTier {
            val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.storedValue == clean } ?: DEFAULT
        }

        fun resolveVerticalDragTarget(
            current: ChatTopBarDensityTier,
            totalDragDeltaPx: Float,
            thresholdPx: Float,
        ): ChatTopBarDensityTier {
            val safeThreshold = thresholdPx.coerceAtLeast(8f)
            return when {
                totalDragDeltaPx >= safeThreshold -> current.stepExpand()
                totalDragDeltaPx <= -safeThreshold -> current.stepCollapse()
                else -> current
            }
        }

        fun readForSession(store: PocketStore, sessionId: String): ChatTopBarDensityTier =
            ChatChromeDensityPolicy.readSnapshot(store, sessionId).topTier

        fun writeForSession(store: PocketStore, sessionId: String, tier: ChatTopBarDensityTier) {
            ChatChromeDensityPolicy.writeTopTier(store, sessionId, tier)
        }
    }
}
