package com.lumi.agentpocket

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class ParagraphMarkersTest {
    @Test
    fun manyParagraphsShareOnePlacementWriteAndOtherMessagesKeepTheirOwnReadSet() {
        val markers = ParagraphMarkers()
        val starts = paragraphStarts((1..40).joinToString("\n\n") { "Paragraph $it" })
        assertEquals(40, starts.size)
        val body = body("reading", starts)
        val other = body("other", starts)
        val coordinates = MovingCoordinates(y = 160f)
        val otherCoordinates = MovingCoordinates(y = 290f)
        markers.register(body)
        markers.register(other)

        val firstWrite = placementWrites { body.place(coordinates.value) }.single()
        coordinates.y = 183f
        val nextWrite = placementWrites { body.place(coordinates.value) }.single()
        assertSame(firstWrite, nextWrite)

        val reads = mutableSetOf<Any>()
        val visible = Snapshot.observe(readObserver = { reads.add(it) }, writeObserver = null) {
            markers.positions("reading")
        }
        assertEquals(mapOf(starts.keys.first() to 183f), visible)
        val otherWrite = placementWrites { other.place(otherCoordinates.value) }.single()
        assertTrue(firstWrite in reads)
        assertTrue(otherWrite !in reads)
    }

    @Test
    fun snapshotFlowRecalculatesTheRestoreShiftWhenTheSameCoordinatesArePlacedAgain() = runBlocking {
        val markers = ParagraphMarkers()
        val paragraph = ParagraphKey("Reading", occurrence = 0, sourceOffset = 0)
        val body = body("message", mapOf(paragraph to 0))
        val content = MovingCoordinates(y = 250f)
        val viewport = MovingCoordinates(y = 10f, height = 300)
        val anchor = ReadingAnchor("message", listOf("message"), paragraph, 15, 90, false)
        markers.register(body)
        body.place(content.value)
        markers.viewport = viewport.value

        val values = Channel<Float?>(Channel.UNLIMITED)
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            snapshotFlow {
                anchor.paragraphShift("message", markers.positions("message"), markers.edge())
            }.collect { values.send(it) }
        }
        try {
            assertEquals(45f, withTimeout(5_000) { values.receive() })

            Snapshot.withMutableSnapshot {
                content.y = 271f
                body.place(content.value)
            }
            assertEquals(24f, withTimeout(5_000) { values.receive() })

            Snapshot.withMutableSnapshot {
                viewport.y = 5f
                viewport.height = 280
                markers.viewport = viewport.value
            }
            assertEquals(-1f, withTimeout(5_000) { values.receive() })

            Snapshot.withMutableSnapshot {
                content.attached = false
                body.place(content.value)
            }
            assertNull(withTimeout(5_000) { values.receive() })
            Snapshot.withMutableSnapshot {
                content.attached = true
                body.place(content.value)
            }
            assertEquals(-1f, withTimeout(5_000) { values.receive() })
        } finally {
            observer.cancelAndJoin()
            values.cancel()
        }
    }

    @Test
    fun repeatedParagraphsKeepTheirOffsetsAcrossOverlappingMountsAndDisposal() {
        val markers = ParagraphMarkers()
        val (first, second) = paragraphStarts("Repeated\n\nRepeated").keys.toList()
        assertEquals(ParagraphKey("Repeated", 0, 0), first)
        assertEquals(ParagraphKey("Repeated", 1, 10), second)
        val firstBody = body("message", mapOf(first to 0))
        val oldBody = body("message", mapOf(second to 0))
        val replacement = body("message", mapOf(second to 0))
        val oldCoordinates = MovingCoordinates(y = 205f)

        markers.register(firstBody)
        markers.register(oldBody)
        firstBody.place(MovingCoordinates(y = 120f).value)
        oldBody.place(oldCoordinates.value)
        assertEquals(mapOf(first to 120f, second to 205f), markers.positions("message"))

        markers.register(replacement)
        assertEquals(205f, markers.positions("message")[second])
        replacement.place(MovingCoordinates(y = 240f).value)
        markers.unregister(oldBody)
        oldBody.place(oldCoordinates.value)
        assertEquals(mapOf(first to 120f, second to 240f), markers.positions("message"))
        val anchor = ReadingAnchor("message", listOf("message"), second, 7, 90, false)
        assertEquals(13f, anchor.paragraphShift("message", markers.positions("message"), edge = 260f))

        markers.unregister(firstBody)
        markers.unregister(replacement)
        assertTrue(markers.positions("message").isEmpty())
        val remounted = body("message", mapOf(second to 0))
        markers.register(remounted)
        assertTrue(markers.positions("message").isEmpty())
        remounted.place(MovingCoordinates(y = 270f).value)
        assertEquals(mapOf(second to 270f), markers.positions("message"))
    }

    private fun body(message: String, starts: Map<ParagraphKey, Int>) =
        ParagraphMarkers.Body(message, starts, mutableStateOf<TextLayoutResult?>(null))

    private fun placementWrites(place: () -> Unit): Set<Any> {
        Snapshot.sendApplyNotifications()
        val writes = mutableSetOf<Any>()
        val observer = Snapshot.registerApplyObserver { changed, _ -> writes.addAll(changed) }
        try {
            Snapshot.withMutableSnapshot { place() }
        } finally {
            observer.dispose()
        }
        return writes
    }

    private class MovingCoordinates(var y: Float, var height: Int = 20) {
        var attached = true
        val value: LayoutCoordinates = Proxy.newProxyInstance(
            LayoutCoordinates::class.java.classLoader,
            arrayOf(LayoutCoordinates::class.java)
        ) { proxy, method, args ->
            when (method.name.substringBefore('-')) {
                "isAttached" -> attached
                "getParentCoordinates", "getParentLayoutCoordinates" -> null
                "getSize" -> packedPair(320, height)
                "localToRoot", "localPositionOf" -> packedPair(0f.toRawBits(), y.toRawBits())
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Coordinates(y=$y, height=$height)"
                else -> error("Unexpected LayoutCoordinates call ${method.name}")
            }
        } as LayoutCoordinates

        // LayoutCoordinates returns the packed JVM values for IntSize and Offset.
        private fun packedPair(first: Int, second: Int): Long =
            (first.toLong() shl 32) or (second.toLong() and 0xFFFF_FFFFL)
    }
}
