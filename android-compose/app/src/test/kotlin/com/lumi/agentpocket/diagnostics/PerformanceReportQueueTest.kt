package com.lumi.agentpocket

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.GZIPInputStream

class PerformanceReportQueueTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun writesCompressedBodyRetainsItOfflineAndStoresOnlyReceiptAfterUpload() = runBlocking {
        val root = temporaryFolder.newFolder()
        val json = JSONObject().put("summary", "慢帧".repeat(4_000))
        val raw = json.toString()
        val pending = checkNotNull(PerformanceReportQueue.enqueueAtomic(root, "first", raw))
        assertTrue(pending.length() < raw.toByteArray().size)
        assertEquals(raw, gunzip(pending))

        assertEquals(0, PerformanceReportQueue.flushPending(root) { throw IOException("offline") })
        assertEquals(raw, gunzip(pending))
        assertEquals(1, PerformanceReportQueue.statsFlow.value.pendingCount)

        assertEquals(0, PerformanceReportQueue.flushPending(root) {
            JSONObject().put("status", "stored").put("reportId", "another-report")
        })
        assertEquals(raw, gunzip(pending))
        assertEquals(1, PerformanceReportQueue.flushPending(root) { payload ->
            assertEquals(json.getString("summary"), payload.getString("summary"))
            JSONObject().put("status", "alreadyStored").put("reportId", "first")
        })
        assertFalse(pending.exists())
        val sent = File(root, "sent").listFiles().orEmpty().single()
        assertTrue(sent.isFile)
        assertEquals(0L, sent.length())
        assertEquals(1, PerformanceReportQueue.statsFlow.value.sentCount)
    }

    @Test
    fun migratesLegacyQueuesAndPreservesBodyAndRetentionAge() = runBlocking {
        val root = temporaryFolder.newFolder()
        val pending = writeLegacy(root, "pending", "queued", """{"id":"queued"}""")
        val attention = writeLegacy(root, "needs-attention", "invalid", "invalid JSON")
        val sent = writeLegacy(root, "sent", "already-sent", """{"id":"already-sent"}""")
        val originalTimes = listOf(pending, attention, sent).map { it.lastModified() }

        assertEquals(0, PerformanceReportQueue.flushPending(root) { payload ->
            assertEquals("queued", payload.getString("id"))
            throw IOException("offline")
        })
        assertTrue(listOf(pending, attention, sent).none { it.exists() })
        val migrated = listOf("pending", "needs-attention", "sent").map { directory ->
            File(root, directory).listFiles().orEmpty().single()
        }
        assertEquals("""{"id":"queued"}""", gunzip(migrated[0]))
        assertEquals("invalid JSON", gunzip(migrated[1]))
        assertEquals(0L, migrated[2].length())
        assertEquals(originalTimes, migrated.map { it.lastModified() })
        val stats = PerformanceReportQueue.statsFlow.value
        assertEquals(listOf(1, 1, 1), listOf(stats.pendingCount, stats.attentionCount, stats.sentCount))
    }

    @Test
    fun replacesInFlightReportWithoutRemovingTheReplacement() = runBlocking {
        val root = temporaryFolder.newFolder()
        val old = """{"version":1}"""
        val replacement = """{"version":2}"""
        val file = checkNotNull(PerformanceReportQueue.enqueueAtomic(root, "same-id", old))

        assertEquals(1, PerformanceReportQueue.flushPending(root) { payload ->
            assertEquals(1, payload.getInt("version"))
            assertEquals(file, PerformanceReportQueue.enqueueAtomic(root, "same-id", replacement))
            JSONObject().put("status", "stored").put("reportId", "same-id")
        })
        assertEquals(replacement, gunzip(file))
        assertEquals(0, PerformanceReportQueue.statsFlow.value.sentCount)
    }

    @Test
    fun retainsRejectedJsonAsGzipAndAppliesAgeAndDiskLimits() = runBlocking {
        val root = temporaryFolder.newFolder()
        val expired = writeLegacy(root, "pending", "expired", """{"id":"expired"}""")
        assertTrue(expired.setLastModified(System.currentTimeMillis() - 8L * 86_400_000))
        val oversized = writeLegacy(root, "needs-attention", "oversized", "")
        val stored = File(oversized.parentFile, "oversized.json.gz")
        assertTrue(oversized.delete())
        RandomAccessFile(stored, "rw").use { it.setLength(32L * 1024L * 1024L) }
        checkNotNull(PerformanceReportQueue.enqueueAtomic(root, "bad", "invalid JSON"))

        assertEquals(0, PerformanceReportQueue.flushPending(root) { error("Neither report can be uploaded") })
        assertFalse(expired.exists())
        assertFalse(stored.exists())
        assertEquals("invalid JSON", gunzip(File(root, "needs-attention").listFiles().orEmpty().single()))
        assertEquals(0, PerformanceReportQueue.statsFlow.value.pendingCount)
        assertEquals(1, PerformanceReportQueue.statsFlow.value.attentionCount)
    }

    private fun writeLegacy(root: File, directory: String, id: String, body: String): File {
        val dir = File(root, directory).apply { mkdirs() }
        return File(dir, "$id.json").apply {
            writeText(body)
            assertTrue(setLastModified(System.currentTimeMillis() - 86_400_000))
        }
    }

    private fun gunzip(file: File): String =
        GZIPInputStream(file.inputStream()).bufferedReader(Charsets.UTF_8).use { it.readText() }
}
