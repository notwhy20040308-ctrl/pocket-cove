package com.lumi.agentpocket

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Land on the message first, then match the measured paragraph in the current layout. */
internal suspend fun restoreChatReadingPosition(
    anchor: ReadingAnchor,
    id: String,
    index: Int,
    list: LazyListState,
    markers: ParagraphMarkers,
    bottomInset: () -> Float
) {
    list.scrollToItem(index, if (id == anchor.messageId) anchor.messageOffset else 0)
    if (anchor.paragraph == null || id != anchor.messageId) return
    withTimeoutOrNull(1200L) {
        repeat(4) {
            withFrameNanos { }
            val shift = snapshotFlow {
                val bottom = bottomInset()
                val edge = markers.edge()
                if (edge > bottom) anchor.paragraphShift(id, markers.positions(id), edge - bottom) else null
            }.filterNotNull().first()
            if (abs(shift) <= 1f || abs(list.scrollBy(shift)) < 0.5f) return@withTimeoutOrNull
        }
    }
}
