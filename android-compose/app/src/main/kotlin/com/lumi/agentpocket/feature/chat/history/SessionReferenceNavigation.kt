package com.lumi.agentpocket

import kotlinx.coroutines.CancellationException

/**
 * Unified session back stack for nested navigation (in-chat session links, subagent jumps,
 * and overlay jumps launched from an active chat). Ordinary top-level navigation from Home
 * clears the trail so depth resets to 0.
 */
internal class SessionReferenceNavigation(
    private val active: () -> PocketModels.SessionItem?,
    private val account: () -> Int,
    private val resolve: suspend (String) -> PocketModels.SessionItem?,
    private val open: (PocketModels.SessionItem) -> Unit,
    private val unavailable: () -> Unit,
    private val onDepthChanged: (Int) -> Unit = {},
    private val maxDepth: Int = DEFAULT_MAX_DEPTH
) {
    companion object {
        const val DEFAULT_MAX_DEPTH = 16
    }

    private data class ReturnTo(
        val origin: PocketModels.SessionItem,
        val targetId: String?,
        val account: Int,
        val reading: ReadingAnchor?
    )

    private val trail = ArrayDeque<ReturnTo>()
    private var request = 0L
    private var restored: ReturnTo? = null

    val depth: Int
        get() = trail.size

    fun push(sourceSessionId: String, reading: ReadingAnchor? = null, targetId: String? = null): Boolean {
        request++
        val origin = active()?.takeIf { it.id == sourceSessionId } ?: return false
        return recordOrigin(origin, targetId, account(), reading)
    }

    fun openNested(target: PocketModels.SessionItem, reading: ReadingAnchor? = null) {
        val current = active()
        if (current == null) {
            clear()
            open(target)
            return
        }
        if (current.id == target.id) return
        push(current.id, reading, targetId = target.id)
        open(target)
    }

    suspend fun follow(originId: String, targetId: String, reading: ReadingAnchor?) {
        val origin = active()?.takeIf { it.id == originId && it.id != targetId } ?: return
        val generation = ++request
        val scope = account()
        val target = try {
            resolve(targetId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (request != generation || account() != scope || active()?.id != originId) return
        if (target?.id != targetId || target.raw?.optBoolean("archived") == true || "read" !in target.capabilities) {
            unavailable()
            return
        }
        recordOrigin(origin, targetId, scope, reading)
        open(target)
    }

    fun back(): Boolean {
        request++
        val entry = trail.removeLastOrNull() ?: return false
        val currentId = active()?.id
        if ((entry.targetId != null && entry.targetId != currentId) || entry.account != account()) {
            clear()
            return false
        }
        notifyDepth()
        restored = entry
        open(entry.origin)
        return true
    }

    fun takeReading(id: String?): ReadingAnchor? {
        val entry = restored ?: return null
        if (entry.origin.id != id || entry.account != account()) return null
        restored = null
        return entry.reading
    }

    fun clear() {
        request++
        trail.clear()
        restored = null
        notifyDepth()
    }

    private fun recordOrigin(
        origin: PocketModels.SessionItem,
        targetId: String?,
        scope: Int,
        reading: ReadingAnchor?
    ): Boolean {
        if (targetId != null && origin.id == targetId) return false
        val top = trail.lastOrNull()
        if (top != null && top.origin.id == origin.id) {
            trail.removeLast()
            trail.addLast(ReturnTo(origin, targetId ?: top.targetId, scope, reading ?: top.reading))
            restored = null
            notifyDepth()
            return false
        }
        val cap = maxDepth.coerceAtLeast(1)
        while (trail.size >= cap) {
            trail.removeFirst()
        }
        trail.addLast(ReturnTo(origin, targetId, scope, reading))
        restored = null
        notifyDepth()
        return true
    }

    private fun notifyDepth() {
        onDepthChanged(trail.size)
    }
}
