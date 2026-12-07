package com.lumi.agentpocket

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.IdentityHashMap

class StickyThoughtsHostTest {
    @Test
    fun positioningSeveralCardsScansOnlyOnReadAndKeepsTheNearestHeader() {
        val fixture = Fixture()
        val cards = List(6) { i -> fixture.card(top = -200f + i * 20f, bottom = 950f) }
        fixture.host.updateViewportCoordinates(fixture.viewport.coords)
        Snapshot.withMutableSnapshot {
            cards.forEachIndexed { i, card -> fixture.register("card-$i", card.coords) }
        }
        assertEquals(0, fixture.boxReads)
        val first = fixture.host.activeOverlay
        assertEquals("card-5", first?.key)
        assertEquals(cards.size, fixture.boxReads)
        assertSame(first, fixture.host.activeOverlay)
        assertEquals(cards.size, fixture.boxReads)

        Snapshot.withMutableSnapshot {
            cards.forEachIndexed { i, card ->
                card.top -= 10f
                fixture.register("card-$i", card.coords)
            }
            fixture.layout.intValue++
        }
        assertEquals(cards.size, fixture.boxReads)
        assertSame(first, fixture.host.activeOverlay)
        assertEquals(cards.size * 2, fixture.boxReads)
    }

    @Test
    fun firstLayoutAndStrictHeaderAndBottomPillBoundariesAreApplied() {
        val fixture = Fixture()
        val card = fixture.card(top = 72f, bottom = 909f)
        fixture.register("reply", null)
        assertNull(fixture.host.activeOverlay)
        fixture.host.updateViewportCoordinates(fixture.viewport.coords)
        assertNull(fixture.host.activeOverlay)
        fixture.register("reply", card.coords)
        assertNull(fixture.host.activeOverlay)
        card.top = 71f
        card.bottom = 908f
        fixture.register("reply", card.coords)
        assertNull(fixture.host.activeOverlay)
        card.bottom = 909f
        fixture.register("reply", card.coords)
        assertEquals("reply", fixture.host.activeOverlay?.key)

        fixture.metrics.value = fixture.metrics.value.copy(bottomInsetPx = 99f)
        assertNull(fixture.host.activeOverlay)
        fixture.metrics.value = fixture.metrics.value.copy(bottomInsetPx = 100f)
        assertEquals("reply", fixture.host.activeOverlay?.key)
    }

    @Test
    fun layoutOnlyJumpCanReplaceTheCurrentCardAndClearDetachedCoordinates() {
        val fixture = Fixture()
        val old = fixture.card(top = -50f, bottom = 1_020f)
        val next = fixture.card(top = 1_030f, bottom = 2_230f)
        fixture.host.updateViewportCoordinates(fixture.viewport.coords)
        fixture.register("old", old.coords)
        fixture.register("next", next.coords)
        assertEquals("old", fixture.host.activeOverlay?.key)

        old.attached = false
        next.top = -90f
        next.bottom = 1_110f
        fixture.layout.intValue++
        assertEquals("next", fixture.host.activeOverlay?.key)

        next.attached = false
        fixture.layout.intValue++
        assertNull(fixture.host.activeOverlay)
    }

    @Test
    fun collapseUsesTheCurrentCallbackAndReopeningAndUnloadingUpdateTheSlot() {
        val fixture = Fixture()
        val older = fixture.card(top = -220f, bottom = 970f)
        val newer = fixture.card(top = -130f, bottom = 970f)
        var result = ""
        fixture.host.updateViewportCoordinates(fixture.viewport.coords)
        fixture.register("older", older.coords)
        fixture.register("newer", newer.coords) { result = "old callback" }
        assertEquals("newer", fixture.host.activeOverlay?.key)

        fixture.register("newer", null) { result = "current callback" }
        fixture.host.triggerCollapse("newer")
        assertEquals("current callback", result)
        assertEquals("older", fixture.host.activeOverlay?.key)

        fixture.register("newer", newer.coords, count = "updated")
        assertEquals("updated", fixture.host.activeOverlay?.countLabel)
        fixture.host.unregister("older")
        assertEquals("newer", fixture.host.activeOverlay?.key)
        fixture.host.unregister("newer")
        assertNull(fixture.host.activeOverlay)
    }

    private class Fixture {
        private val cards = IdentityHashMap<LayoutCoordinates, Position>()
        val viewport = card(0f, 1_000f)
        val layout = mutableIntStateOf(0)
        val metrics = mutableStateOf(StickyMetrics(100f, 100f, 28f, 320f, 140f, 8f))
        val host = PositionedStickyThoughtsHost(metrics = { metrics.value }, observeListLayout = { layout.intValue })
        var boxReads = 0
            private set

        fun card(top: Float, bottom: Float) = Position(top, bottom).also { cards[it.coords] = it }

        fun register(key: String, coords: LayoutCoordinates?, count: String = "count", collapse: () -> Unit = {}) {
            host.registerOrUpdate(key, "Thoughts", count, false, coords, onCollapse = collapse)
        }

        inner class Position(var top: Float, var bottom: Float) {
            var attached = true
            // Only reads used by the production geometry path are available in this JVM fixture.
            val coords = Proxy.newProxyInstance(
                LayoutCoordinates::class.java.classLoader,
                arrayOf(LayoutCoordinates::class.java),
            ) { _, method, args ->
                when {
                    method.name == "isAttached" -> attached
                    method.name.startsWith("getSize") -> (320L shl 32) or (bottom - top).toLong()
                    method.name == "localBoundingBoxOf" -> {
                        check(args?.get(1) == false)
                        val card = cards.getValue(args!![0] as LayoutCoordinates)
                        boxReads++
                        Rect(0f, card.top - top, 320f, card.bottom - top)
                    }
                    else -> error("Unexpected LayoutCoordinates read: ${method.name}")
                }
            } as LayoutCoordinates
        }
    }
}
