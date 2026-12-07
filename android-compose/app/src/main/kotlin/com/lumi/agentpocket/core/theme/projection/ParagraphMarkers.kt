package com.lumi.agentpocket

import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.TextLayoutResult

internal val LocalParagraphMarkers = staticCompositionLocalOf<ParagraphMarkers?> { null }

private val PARAGRAPH_SPLIT_REGEX = Regex("\\n[ \\t]*\\n+")

internal class ParagraphMarkers {
    internal class Body(
        val message: String,
        private val offsets: Map<ParagraphKey, Int>,
        private val layout: State<TextLayoutResult?>
    ) {
        // Compose can place the same coordinates object at a new position.
        private var coordinates by mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy())

        fun place(coordinates: LayoutCoordinates) {
            this.coordinates = coordinates
        }

        fun clearPlacement() {
            coordinates = null
        }

        fun addPositions(result: MutableMap<ParagraphKey, Float>) {
            val placed = coordinates?.takeIf { it.isAttached } ?: return
            val rootY = placed.positionInRoot().y
            val textLayout = layout.value
            val measuredLength = textLayout?.layoutInput?.text?.length ?: 0
            for ((key, offset) in offsets) {
                // Later paragraphs of a plain Text node need its measured line breaks.
                if (offset > measuredLength) continue
                val lineTop = textLayout?.let { it.getLineTop(it.getLineForOffset(offset)) } ?: 0f
                result[key] = rootY + lineTop
            }
        }
    }

    private val byMessage = mutableStateMapOf<String, SnapshotStateList<Body>>()
    var viewport by mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy())

    fun edge(): Float = viewport?.takeIf { it.isAttached }?.let { it.positionInRoot().y + it.size.height } ?: 0f

    fun positions(message: String?): Map<ParagraphKey, Float> {
        val bodies = byMessage[message ?: return emptyMap()] ?: return emptyMap()
        return buildMap {
            for (body in bodies.toList()) body.addPositions(this)
        }
    }

    fun register(body: Body) {
        val bodies = byMessage[body.message]
        if (bodies == null) byMessage[body.message] = mutableStateListOf(body)
        else bodies.add(body)
    }

    fun unregister(body: Body) {
        val bodies = byMessage[body.message] ?: return
        if (bodies.remove(body)) {
            body.clearPlacement()
            if (bodies.isEmpty()) byMessage.remove(body.message)
        }
    }

    @Composable
    fun track(message: String, keys: Map<ParagraphKey, Int>, layout: TextLayoutResult? = null): Modifier {
        if (keys.isEmpty()) return Modifier
        val currentLayout = rememberUpdatedState(layout)
        val body = remember(this, message, keys) { Body(message, keys, currentLayout) }
        DisposableEffect(body) {
            register(body)
            onDispose { unregister(body) }
        }
        // Use onPlaced instead of onGloballyPositioned so 120Hz scroll translation fires ZERO
        // per-pixel callbacks across every Markdown paragraph; LayoutCoordinates.positionInRoot()
        // still returns live scrolled coordinates on demand when capturing/restoring reading anchors.
        return remember(body) { Modifier.onPlaced(body::place) }
    }
}

internal fun paragraphStarts(text: String): Map<ParagraphKey, Int> {
    val found = mutableMapOf<String, Int>()
    return buildMap {
        var start = 0
        text.split(PARAGRAPH_SPLIT_REGEX).forEach { raw ->
            val offset = text.indexOf(raw, start)
            val key = raw.trim()
            if (key.isNotEmpty()) {
                val occurrence = found.getOrDefault(key, 0)
                put(ParagraphKey(key, occurrence, offset), offset)
                found[key] = occurrence + 1
            }
            start = offset + raw.length
        }
    }
}
