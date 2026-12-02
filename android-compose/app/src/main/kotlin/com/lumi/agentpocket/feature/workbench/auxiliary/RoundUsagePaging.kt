package com.lumi.agentpocket

internal class RoundUsagePaging(
    private val readRemote: (RoundPageKey, String?, String?) -> RoundUsageResponse?
) {
    data class Outcome(
        val snapshot: RoundUsageSnapshot? = null,
        val status: RoundPageStatus = RoundPageStatus.Unavailable,
        val transient: RoundUsagePage? = null
    )

    fun reload(key: RoundPageKey, saved: RoundUsageSnapshot?, anchor: String?, unconditional: Boolean = false): Outcome {
        val head = readRemote(key, null, saved?.pages?.first()?.etag?.takeUnless { unconditional })
            ?: return Outcome(snapshot = saved)
        val headPage = head.page?.takeIf { head.status == RoundPageStatus.Ready }
            ?: return Outcome(status = head.status, transient = head.page)
        val oldHead = saved?.pages?.first()
        if (!unconditional && headPage == oldHead?.page) {
            val updatedHead = oldHead.copy(etag = head.etag)
            return Outcome(snapshot = saved.copy(pages = listOf(updatedHead) + saved.pages.drop(1)))
        }

        val pages = mutableListOf(RoundCachedPage(null, head.etag, headPage))
        var next = headPage.next
        val cursorHistory = mutableSetOf<String>()
        var foundAnchor = anchor == null || !saved.containsRow(anchor, key.part) || headPage.containsRow(anchor, key.part)
        while (next != null && (pages.size < (saved?.pages?.size ?: 1) || !foundAnchor)) {
            if (!cursorHistory.add(next)) return Outcome()
            val response = readRemote(key, next, null) ?: return Outcome()
            val page = response.page?.takeIf { response.status == RoundPageStatus.Ready }
                ?: return Outcome(status = response.status)
            if (page.revision != headPage.revision || page.next in cursorHistory) return Outcome()
            pages += RoundCachedPage(next, response.etag, page)
            foundAnchor = foundAnchor || page.containsRow(anchor, key.part)
            next = page.next
        }
        return Outcome(snapshot = RoundUsageSnapshot(pages, System.currentTimeMillis()))
    }

    fun append(key: RoundPageKey, saved: RoundUsageSnapshot, anchor: String?): Outcome {
        val before = saved.next ?: return Outcome(saved)
        val response = try {
            readRemote(key, before, null)
        } catch (error: PocketHttp.ApiError) {
            if (error.status in setOf(400, 409, 410, 422)) return reload(key, saved, anchor, unconditional = true)
            throw error
        } ?: return Outcome(saved)
        val page = response.page?.takeIf { response.status == RoundPageStatus.Ready }
            ?: return Outcome(status = response.status, transient = response.page)
        if (page.revision != saved.revision || page.next == before || saved.pages.any { it.before != null && it.before == page.next }) {
            return reload(key, saved, anchor, unconditional = true)
        }
        return Outcome(RoundUsageSnapshot(saved.pages + RoundCachedPage(before, response.etag, page), System.currentTimeMillis()))
    }

    private fun RoundUsageSnapshot?.containsRow(anchor: String?, part: RoundUsagePart) =
        this?.pages?.any { it.page.containsRow(anchor, part) } == true

    private fun RoundUsagePage.containsRow(anchor: String?, part: RoundUsagePart) = when (part) {
        RoundUsagePart.Rounds -> rounds.any { it.key == anchor } || epochs.any { "epoch:${it.epochId}" == anchor }
        RoundUsagePart.Agents -> agents.any { it.agentId == anchor }
    }
}
