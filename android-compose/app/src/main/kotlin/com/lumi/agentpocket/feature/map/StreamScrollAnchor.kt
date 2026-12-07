package com.lumi.agentpocket

/**
 * Pure scroll-anchor and display-freeze math for reverseLayout=true streaming chat lists.
 *
 * When the user scrolls up during streaming (`userScrolledAway == true`), we freeze the displayed
 * bottom tail instead of chasing layout growth with post-frame `scrollToItem` compensation.
 * Background SSE continues updating `live` with zero data loss; newly loaded older history above
 * the frozen window is merged cleanly so pagination keeps working while the reading viewport stays
 * 100% motionless (0px jitter).
 */
internal object StreamScrollAnchor {
    const val BOTTOM_PIN_SLOP_PX = 48

    data class FrozenStreamResult<T>(
        val displayed: List<T>,
        val hasHiddenUpdates: Boolean,
        val hiddenNewCount: Int
    )

    fun isAtBottom(firstVisibleIndex: Int, firstVisibleOffsetPx: Int): Boolean {
        return firstVisibleIndex == 0 && firstVisibleOffsetPx <= BOTTOM_PIN_SLOP_PX
    }

    fun <T> resolveFrozenStream(
        frozen: List<T>,
        live: List<T>,
        idOf: (T) -> String,
        contentSignatureOf: (T) -> String
    ): FrozenStreamResult<T> = resolveFrozenStream(frozen, live, idOf) { held, current ->
        contentSignatureOf(held) == contentSignatureOf(current)
    }

    fun <T> resolveFrozenStream(
        frozen: List<T>,
        live: List<T>,
        idOf: (T) -> String,
        sameContent: (held: T, current: T) -> Boolean
    ): FrozenStreamResult<T> {
        if (frozen.isEmpty()) {
            return FrozenStreamResult(displayed = live, hasHiddenUpdates = false, hiddenNewCount = 0)
        }
        if (live.isEmpty()) {
            return FrozenStreamResult(displayed = frozen, hasHiddenUpdates = false, hiddenNewCount = 0)
        }

        val firstFrozenId = idOf(frozen.first())
        val lastFrozenId = idOf(frozen.last())

        val olderPrefix = if (firstFrozenId.isNotEmpty()) {
            val anchorIdx = live.indexOfFirst { idOf(it) == firstFrozenId }
            if (anchorIdx > 0) live.subList(0, anchorIdx) else emptyList()
        } else {
            emptyList()
        }

        val lastLiveIdx = if (lastFrozenId.isNotEmpty()) {
            live.indexOfLast { idOf(it) == lastFrozenId }
        } else {
            -1
        }

        val hiddenNewCount: Int
        val bottomChanged: Boolean
        if (lastLiveIdx >= 0) {
            hiddenNewCount = (live.size - 1 - lastLiveIdx).coerceAtLeast(0)
            bottomChanged = !sameContent(frozen.last(), live[lastLiveIdx])
        } else {
            hiddenNewCount = (live.size - frozen.size).coerceAtLeast(0)
            bottomChanged = true
        }

        val liveById = if (frozen.size > 1) {
            HashMap<String, T>(live.size).apply {
                for (entry in live) {
                    val id = idOf(entry)
                    if (id.isNotEmpty()) put(id, entry)
                }
            }
        } else {
            emptyMap()
        }

        var anyOlderUpdated = false
        val mergedFrozen = if (frozen.size > 1) {
            ArrayList<T>(frozen.size).apply {
                for (i in 0 until frozen.lastIndex) {
                    val item = frozen[i]
                    val itemId = idOf(item)
                    val liveMatch = if (itemId.isNotEmpty()) liveById[itemId] else null
                    if (liveMatch != null && !sameContent(item, liveMatch)) {
                        add(liveMatch)
                        anyOlderUpdated = true
                    } else {
                        add(item)
                    }
                }
                // Keep the last (bottom streaming) item strictly frozen
                add(frozen.last())
            }
        } else {
            frozen
        }

        val effectiveFrozen = if (anyOlderUpdated) mergedFrozen else frozen
        val displayed = if (olderPrefix.isEmpty()) effectiveFrozen else olderPrefix + effectiveFrozen
        return FrozenStreamResult(
            displayed = displayed,
            hasHiddenUpdates = hiddenNewCount > 0 || bottomChanged,
            hiddenNewCount = hiddenNewCount
        )
    }
}
