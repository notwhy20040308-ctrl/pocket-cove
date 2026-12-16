package com.lumi.agentpocket

import kotlinx.coroutines.CancellationException

/** A split-pane jump must select a desk row without changing the foreground PC. */
internal class SecondaryReferencePane(
    private val hosts: () -> HostIndex?,
    private val primaryId: () -> String?,
    private val runtime: (HostEntry) -> SessionReferenceNavigation?,
    private val select: (DeskSession) -> Unit,
    val unavailable: () -> Unit,
) {
    fun activate(row: DeskSession, account: Int?): SessionReferenceNavigation? {
        val index = hosts() ?: return null
        val primary = primaryId() ?: return null
        val owner = index.resolveDeskHost(row.target) ?: return null
        if (owner.hostId == index.active && row.target.sessionId == primary) return null
        val next = runtime(owner)?.takeIf { it.matchesAccount(account) } ?: return null
        select(row)
        return next
    }
}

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
    private val maxDepth: Int = DEFAULT_MAX_DEPTH,
    private val gateway: () -> String = { "" },
    private val resolveQualified: suspend (DeviceSessionTarget) -> PocketModels.SessionItem? = { null },
    private val switchTo: (DeviceSessionTarget, Int?) -> SessionReferenceNavigation? = { _, _ -> null },
) {
    companion object {
        const val DEFAULT_MAX_DEPTH = 16
    }

    private data class ReturnTo(
        val origin: PocketModels.SessionItem,
        val targetId: String?,
        val account: Int,
        val reading: ReadingAnchor?,
        val originGateway: String,
        val targetGateway: String,
        val targetAccount: Int,
    )

    private val trail = ArrayDeque<ReturnTo>()
    private var request = 0L
    private var restored: ReturnTo? = null
    var secondaryPane: SecondaryReferencePane? = null
        set(value) {
            if (field !== value) invalidatePending()
            field = value
        }

    private fun activate(target: DeviceSessionTarget, item: PocketModels.SessionItem, generation: Int?): SessionReferenceNavigation? {
        val pane = secondaryPane ?: return switchTo(target, generation)
        return pane.activate(DeskSession(target, item), generation)
    }

    private fun reportUnavailable() = (secondaryPane?.unavailable ?: unavailable).invoke()

    val depth: Int
        get() = trail.size

    fun invalidatePending() {
        request++
    }

    fun matchesAccount(expected: Int?) = expected == null || account() == expected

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
        val origin = active()?.takeIf { it.id == originId } ?: return
        val generation = ++request
        val from = gateway()
        val qualified = DeviceReference.parse(targetId)
        if (qualified == null && targetId.startsWith("gateway/")) return reportUnavailable()
        val destination = qualified?.gatewayId ?: from
        val id = qualified?.sessionId ?: targetId
        if (destination == from && origin.id == id) return
        if (destination != from && runCatching { DeviceSessionTarget(from, originId) }.isFailure) return reportUnavailable()
        val scope = account()
        val target = try {
            if (qualified == null) resolve(id) else resolveQualified(qualified)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (request != generation || account() != scope || active()?.id != originId || gateway() != from) return
        if (target?.id != id || target.raw?.optBoolean("archived") == true || "read" !in target.capabilities) {
            reportUnavailable()
            return
        }
        val next = if (qualified == null || destination == from) this else activate(qualified, target, null) ?: return reportUnavailable()
        transferTrailTo(next)
        next.recordOrigin(origin, id, scope, reading, from)
        next.open(target)
    }

    fun back(): Boolean {
        request++
        val entry = trail.removeLastOrNull() ?: return false
        val currentId = active()?.id
        if ((entry.targetId != null && entry.targetId != currentId) ||
            entry.targetAccount != account() || entry.targetGateway != gateway()
        ) {
            clear()
            return false
        }
        val previous = if (entry.originGateway == entry.targetGateway) this else {
            activate(DeviceSessionTarget(entry.originGateway, entry.origin.id), entry.origin, entry.account) ?: run {
                clear()
                reportUnavailable()
                return true
            }
        }
        transferTrailTo(previous)
        previous.notifyDepth()
        previous.restored = entry
        // A warm source still owns the live draft, messages and stream.
        if (previous === this || previous.active()?.id != entry.origin.id) previous.open(entry.origin)
        return true
    }

    fun takeReading(id: String?): ReadingAnchor? {
        val entry = restored ?: return null
        if (entry.origin.id != id || entry.account != account() || entry.originGateway != gateway()) return null
        restored = null
        return entry.reading
    }

    fun clear() {
        request++
        trail.clear()
        restored = null
        notifyDepth()
    }

    private fun transferTrailTo(next: SessionReferenceNavigation) {
        if (next === this) return
        next.clear()
        next.trail.addAll(trail)
        clear()
    }

    private fun recordOrigin(
        origin: PocketModels.SessionItem,
        targetId: String?,
        scope: Int,
        reading: ReadingAnchor?,
        originGateway: String = gateway(),
    ): Boolean {
        val destination = gateway()
        if (origin.id == targetId && originGateway == destination) return false
        val top = trail.lastOrNull()
        if (top != null && top.origin.id == origin.id && top.originGateway == originGateway) {
            trail.removeLast()
            trail.addLast(ReturnTo(origin, targetId ?: top.targetId, scope, reading ?: top.reading, originGateway, destination, account()))
            restored = null
            notifyDepth()
            return false
        }
        val cap = maxDepth.coerceAtLeast(1)
        while (trail.size >= cap) {
            trail.removeFirst()
        }
        trail.addLast(ReturnTo(origin, targetId, scope, reading, originGateway, destination, account()))
        restored = null
        notifyDepth()
        return true
    }

    private fun notifyDepth() {
        onDepthChanged(trail.size)
    }
}
