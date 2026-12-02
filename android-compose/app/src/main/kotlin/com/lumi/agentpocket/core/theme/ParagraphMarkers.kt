package com.lumi.agentpocket

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.TextLayoutResult

internal val LocalParagraphMarkers = staticCompositionLocalOf<ParagraphMarkers?> { null }

internal class ParagraphMarkers {
    private data class Marker(val message: String, val key: ParagraphKey)
    private data class Position(val coordinates: LayoutCoordinates, val lineTop: Float)
    private val visible = mutableStateMapOf<Marker, Position>()
    var viewport by mutableStateOf<LayoutCoordinates?>(null)

    fun edge(): Float = viewport?.takeIf { it.isAttached }?.let { it.positionInRoot().y + it.size.height } ?: 0f
    fun positions(message: String?): Map<ParagraphKey, Float> = buildMap {
        visible.forEach { (marker, position) ->
            if (marker.message == message && position.coordinates.isAttached) {
                put(marker.key, position.coordinates.positionInRoot().y + position.lineTop)
            }
        }
    }

    @Composable
    fun track(message: String, keys: Map<ParagraphKey, Int>, layout: TextLayoutResult? = null): Modifier {
        DisposableEffect(message, keys) {
            onDispose { keys.keys.forEach { visible.remove(Marker(message, it)) } }
        }
        return Modifier.onGloballyPositioned { coords ->
            keys.forEach { (key, offset) ->
                val y = layout?.let { it.getLineTop(it.getLineForOffset(offset.coerceIn(0, it.layoutInput.text.length))) } ?: 0f
                visible[Marker(message, key)] = Position(coords, y)
            }
        }
    }
}

internal fun paragraphStarts(text: String): Map<ParagraphKey, Int> {
    val found = mutableMapOf<String, Int>()
    return buildMap {
        var start = 0
        text.split(Regex("\\n[ \\t]*\\n+")).forEach { raw ->
            val offset = text.indexOf(raw, start)
            val key = raw.trim()
            if (key.isNotEmpty()) {
                val occurrence = found.getOrDefault(key, 0)
                put(ParagraphKey(key, occurrence), offset)
                found[key] = occurrence + 1
            }
            start = offset + raw.length
        }
    }
}
