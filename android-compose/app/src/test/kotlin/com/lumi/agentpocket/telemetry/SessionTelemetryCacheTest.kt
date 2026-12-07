package com.lumi.agentpocket

import com.lumi.agentpocket.SessionTelemetryModels.mergeNewerTelemetryHead
import com.lumi.agentpocket.SessionTelemetryModels.mergeOlderSteps
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionTelemetryCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private val fixture = SessionTelemetryModels.fixtureTelemetry(
        WorkbenchModels.FixtureScenario.DUAL_WINDOW, "codex:test", "codex")
    private val sample = fixture.stepsPage!!.items.single()
    private fun snapshot(first: Int, last: Int, cursor: String? = null) = fixture.copy(
        telemetryRevision = "rev-$first", stepsPage = fixture.stepsPage!!.copy(
            items = (first downTo last).map { sample.copy(stepId = "s$it", stepIndex = it) },
            totalCount = first, returnedCount = first - last + 1, hasMore = cursor != null, nextBeforeStep = cursor
        )
    )

    @Test fun legacyCacheIsPromotedToFilesDirectoryAndSurvivesCacheRemoval() {
        val oldDir = folder.newFolder("cache")
        val files = folder.newFolder("files")
        val key = "codex:test::all"
        val saved = snapshot(60, 21, "older")
        val old = SessionTelemetryDiskCache(oldDir)
        old.write(key, saved)
        assertEquals(saved, SessionTelemetryDiskCache(files, legacyCacheDir = oldDir).read(key))
        old.clear()
        assertEquals(saved, SessionTelemetryDiskCache(files).read(key))
    }

    @Test fun oversizedRefreshPreservesTheLastStoredSnapshot() {
        val key = "codex:test::all"
        val disk = SessionTelemetryDiskCache(folder.root, maxBytes = 8_000)
        val saved = snapshot(60, 21, "older")
        disk.write(key, saved)
        disk.write(key, snapshot(8_000, 1))
        assertEquals(saved, SessionTelemetryDiskCache(folder.root).read(key))
    }

    @Test fun oneNewCallPreservesTwoHundredAndRefreshesOverlappingRowsAndMetadata() {
        val existing = snapshot(250, 51, "tail")
        val fresh = snapshot(251, 232, "head").copy(overview = null, buckets = null)
        val merged = mergeNewerTelemetryHead(existing, fresh)
        val page = merged.stepsPage!!
        assertEquals(fresh.copy(stepsPage = page), merged)
        assertEquals((251 downTo 51).map { "s$it" }, page.items.map { it.stepId })
        assertEquals(201, page.returnedCount)
        assertEquals("tail", page.loadCursor)
        assertTrue(page.gaps.isEmpty())
        assertSame(fresh.stepsPage!!.items[1], page.items[1])
        val complete = mergeNewerTelemetryHead(snapshot(10, 1), snapshot(11, 1))
        assertNull(complete.stepsPage!!.loadCursor)
    }

    @Test fun separatedHeadsKeepMultipleHolesAndOnlyOnePageAdvancesPerRead() {
        val existing = snapshot(200, 1)
        val first = mergeNewerTelemetryHead(existing, snapshot(300, 281, "before281"))
        val second = mergeNewerTelemetryHead(first, snapshot(350, 331, "before331"))
        assertEquals(listOf("before331", "before281"), second.stepsPage!!.gaps.values.toList())
        // This page traverses the first island, then ends within the second hole.
        val one = mergeOlderSteps(second, snapshot(330, 275, "before275").stepsPage!!)!!
        assertEquals("before275", one.stepsPage!!.loadCursor)
        assertEquals(276, one.stepsPage!!.returnedCount)
        val two = mergeOlderSteps(one, snapshot(274, 225, "before225").stepsPage!!)!!
        val three = mergeOlderSteps(two, snapshot(224, 175, "before175").stepsPage!!)!!
        assertEquals((350 downTo 1).toList(), three.stepsPage!!.items.map { it.stepIndex })
        assertNull(three.stepsPage!!.loadCursor)
    }

    @Test fun sameCursorCannotLoop() {
        val page = snapshot(300, 281, "repeat")
        val old = mergeNewerTelemetryHead(snapshot(200, 1), page)
        assertThrows(IllegalArgumentException::class.java) {
            mergeOlderSteps(old, snapshot(280, 261, "repeat").stepsPage!!)
        }
    }

    @Test fun gzipColdRestorePerScopeAndClearRejectsLateWrites() {
        val disk = SessionTelemetryDiskCache(folder.root)
        val key = "codex:test::all"
        val gap = mergeNewerTelemetryHead(snapshot(1000, 1), snapshot(1100, 1081, "gap"))
        disk.write(key, gap)
        val file = folder.root.walk().single { it.extension == "gz" }
        assertArrayEquals(byteArrayOf(0x1f, 0x8b.toByte()), file.inputStream().use { it.readNBytes(2) })
        val rebooted = SessionTelemetryDiskCache(folder.root)
        assertEquals(gap, rebooted.read(key))
        assertNull(rebooted.read("codex:test::main"))
        val epoch = rebooted.generation
        rebooted.clear()
        rebooted.write(key, gap, epoch)
        assertNull(rebooted.read(key))
    }

    @Test fun countAndByteLimitsEvictLeastRecentlyRead() {
        fun put(cache: SessionTelemetryDiskCache, id: String) =
            cache.write("$id::all", snapshot(80, 1).copy(sessionId = id))
        val disk = SessionTelemetryDiskCache(folder.root, maxEntries = 2)
        put(disk, "a")
        put(disk, "b")
        assertNotNull(disk.read("a::all"))
        put(disk, "c")
        assertNull(disk.read("b::all"))
        val bytes = folder.root.walk().filter { it.extension == "gz" }.maxOf { it.length() }
        val small = SessionTelemetryDiskCache(folder.root, maxBytes = bytes + 100)
        put(small, "d")
        assertNotNull(small.read("d::all"))
        assertNull(small.read("a::all"))
        assertNull(small.read("c::all"))
        val tiny = SessionTelemetryDiskCache(folder.root, maxBytes = 2)
        put(tiny, "e")
        assertNull(tiny.read("e::all"))
        assertNotNull(small.read("d::all"))
    }
}
