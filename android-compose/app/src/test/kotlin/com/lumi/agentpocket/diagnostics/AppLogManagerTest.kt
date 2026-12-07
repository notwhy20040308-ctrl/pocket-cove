package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class AppLogManagerTest {

    @Test
    fun sanitizeForExportRedactsAllSecretsAndPreservesNormalStackTraces() {
        val raw = buildString {
            appendLine("2026-11-26 19:12:00.123 [http] POST /api/sessions")
            appendLine("X-Pocket-App-Key: apk_live_secret_99887766")
            appendLine("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.supersecretpayload.signature123")
            appendLine("X-Pocket-Sig: AP-SIG-V1:deadbeefcafebabe0123456789")
            appendLine("X-Pocket-Sig: AP-SIG-V1 spacedsig9876543210")
            appendLine("Standalone sig AP-SIG-V1=abcdef0987654321")
            appendLine("""{"runtimeToken":"rt_secret_token_42","appKey":"ak_secret_99","privateKey":"pk_raw_11","pem":"pem_inline_val","ok":true}""")
            appendLine("https://example.local/pair?invite=INVITE_SECRET_TOKEN_777&mode=lan")
            appendLine("-----BEGIN EC PRIVATE KEY-----")
            appendLine("MHcCAQEEIPsecretKeyMaterialLine1234567890")
            appendLine("oAoGCCqGSM49AwEHoUQDQgAEmoreSecretKeyMaterial")
            appendLine("-----END EC PRIVATE KEY-----")
            appendLine("at com.lumi.agentpocket.MainActivity.onCreate(MainActivity.kt:56)")
            appendLine("at com.lumi.agentpocket.PocketStreamClient.connect(PocketStreamClient.java:142)")
        }

        val sanitized = AppLogManager.sanitizeForExport(raw)

        assertFalse("App key leaked", sanitized.contains("apk_live_secret_99887766"))
        assertFalse("Bearer token leaked", sanitized.contains("supersecretpayload"))
        assertFalse("Pocket sig leaked", sanitized.contains("deadbeefcafebabe"))
        assertFalse("Spaced AP-SIG-V1 leaked", sanitized.contains("spacedsig9876543210"))
        assertFalse("AP-SIG-V1 leaked", sanitized.contains("abcdef0987654321"))
        assertFalse("runtimeToken leaked", sanitized.contains("rt_secret_token_42"))
        assertFalse("appKey leaked", sanitized.contains("ak_secret_99"))
        assertFalse("privateKey leaked", sanitized.contains("pk_raw_11"))
        assertFalse("pem leaked", sanitized.contains("pem_inline_val"))
        assertFalse("invite token leaked", sanitized.contains("INVITE_SECRET_TOKEN_777"))
        assertFalse("PEM body leaked", sanitized.contains("IPsecretKeyMaterialLine"))
        assertFalse("PEM body line 2 leaked", sanitized.contains("moreSecretKeyMaterial"))

        assertTrue("Expected REDACTED marker", sanitized.contains("[REDACTED]"))
        assertTrue("Expected REDACTED_PRIVATE_KEY marker", sanitized.contains("[REDACTED_PRIVATE_KEY]"))
        assertTrue("Query param after invite should remain", sanitized.contains("&mode=lan"))
        assertTrue("Timestamp should remain", sanitized.contains("2026-11-26 19:12:00.123"))
        assertTrue(
            "Normal stack trace should remain",
            sanitized.contains("at com.lumi.agentpocket.MainActivity.onCreate(MainActivity.kt:56)")
        )
        assertTrue(
            "Second stack frame should remain",
            sanitized.contains("at com.lumi.agentpocket.PocketStreamClient.connect(PocketStreamClient.java:142)")
        )
    }

    @Test
    fun appendRollingFileCapsSegmentSizeAndPreservesRecentEntries() {
        val tempDir = Files.createTempDirectory("applog-rolling-test").toFile()
        try {
            val active = File(tempDir, "runtime.log")
            val prev = File(tempDir, "runtime.prev.log")
            val maxSegment = 256L

            for (i in 0 until 25) {
                val entry = "2026-11-26 19:15:${String.format("%02d", i)}.000 [test] payload-entry-${String.format("%02d", i)}\n"
                AppLogManager.appendRollingFile(active, prev, maxSegment, entry)
            }

            assertTrue("Active file should exist", active.isFile)
            assertTrue("Prev file should exist after rotation", prev.isFile)
            assertTrue("Active file should be <= $maxSegment bytes (was ${active.length()})", active.length() <= maxSegment)
            assertTrue("Prev file should be <= $maxSegment bytes (was ${prev.length()})", prev.length() <= maxSegment)

            val combined = prev.readText(StandardCharsets.UTF_8) + active.readText(StandardCharsets.UTF_8)
            assertTrue("Newest entry must be preserved", combined.contains("payload-entry-24"))
            assertTrue("Recent entry must be preserved", combined.contains("payload-entry-23"))
            assertFalse("Oldest entry should have been rotated out", combined.contains("payload-entry-00"))

            // Single oversized entry must stay bounded without throwing
            val hugeEntry = "X".repeat(600) + "\n"
            AppLogManager.appendRollingFile(active, prev, maxSegment, hugeEntry)
            assertTrue("Oversized entry must be bounded <= $maxSegment", active.length() <= maxSegment)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun formatAnrDumpIncludesMainThreadAndFilteredWorkersAndCountsMarkers() {
        val mainStack = arrayOf(
            StackTraceElement("com.lumi.agentpocket.SessionHistoryController", "loadSync", "SessionHistoryController.kt", 88),
            StackTraceElement("com.lumi.agentpocket.MainActivity", "onResume", "MainActivity.kt", 502)
        )

        val relevantOkHttp = Thread("OkHttp Dispatcher")
        val relevantAppFrame = Thread("BackgroundWorker-7")
        val relevantCoroutine = Thread("DefaultDispatcher-worker-2")
        val irrelevantFinalizer = Thread("FinalizerDaemon")
        val watchdogSelf = Thread("AgentPocketAnrWatchdog")

        val allStacks = linkedMapOf<Thread, Array<StackTraceElement>>(
            relevantOkHttp to arrayOf(
                StackTraceElement("okhttp3.internal.connection.RealCall", "execute", "RealCall.kt", 150)
            ),
            relevantAppFrame to arrayOf(
                StackTraceElement("com.lumi.agentpocket.PocketStreamClient", "readLoop", "PocketStreamClient.java", 210)
            ),
            relevantCoroutine to arrayOf(
                StackTraceElement("kotlinx.coroutines.scheduling.CoroutineScheduler", "runWorker", "CoroutineScheduler.kt", 700)
            ),
            irrelevantFinalizer to arrayOf(
                StackTraceElement("java.lang.Object", "wait", "Object.java", -2)
            ),
            watchdogSelf to arrayOf(
                StackTraceElement("com.lumi.agentpocket.AppLogManager", "startAnrWatchdog", "AppLogManager.kt", 300)
            )
        )

        val dump1 = AppLogManager.formatAnrDump(
            timestampIso = "2026-11-26T11:15:00Z",
            timestampLocal = "2026-11-26 19:15:00.000",
            stallMs = 3420L,
            versionName = "1.0.7",
            versionCode = 25L,
            deviceInfo = "TestBrand TestModel / Android 15 (SDK 35)",
            mainThreadName = "main",
            mainStack = mainStack,
            allStacks = allStacks
        )

        assertTrue("Dump should start with ANR marker", dump1.startsWith(AppLogManager.ANR_MARKER))
        assertTrue("Dump should include stall duration", dump1.contains("StallMs : 3420ms"))
        assertTrue("Dump should include app version", dump1.contains("v1.0.7 (25)"))
        assertTrue("Dump should include main thread stack", dump1.contains("SessionHistoryController.loadSync"))
        assertTrue("Dump should include OkHttp worker", dump1.contains("\"OkHttp Dispatcher\""))
        assertTrue("Dump should include app-frame worker", dump1.contains("\"BackgroundWorker-7\""))
        assertTrue("Dump should include DefaultDispatcher worker", dump1.contains("\"DefaultDispatcher-worker-2\""))
        assertFalse("Irrelevant FinalizerDaemon should be excluded", dump1.contains("FinalizerDaemon"))
        assertFalse("Watchdog thread itself should be excluded", dump1.contains("AgentPocketAnrWatchdog"))

        // Verify worker cap at 12
        val manyWorkers = LinkedHashMap<Thread, Array<StackTraceElement>>()
        for (i in 1..20) {
            manyWorkers[Thread("DefaultDispatcher-worker-$i")] = arrayOf(
                StackTraceElement("com.lumi.agentpocket.Work", "run", "Work.kt", i)
            )
        }
        val cappedDump = AppLogManager.formatAnrDump(
            timestampIso = "2026-11-26T11:16:00Z",
            timestampLocal = "2026-11-26 19:16:00.000",
            stallMs = 4100L,
            versionName = "1.0.7",
            versionCode = 25L,
            deviceInfo = "TestBrand TestModel / Android 15 (SDK 35)",
            mainThreadName = "main",
            mainStack = mainStack,
            allStacks = manyWorkers
        )
        assertTrue("Worker section should cap at 12", cappedDump.contains("[Relevant Worker Threads] (12)"))

        // Verify marker counting and latest block extraction
        val combined = dump1 + "\n" + cappedDump
        assertEquals(0, AppLogManager.countHeaderMarkers("", AppLogManager.ANR_MARKER))
        assertEquals(1, AppLogManager.countHeaderMarkers(dump1, AppLogManager.ANR_MARKER))
        assertEquals(2, AppLogManager.countHeaderMarkers(combined, AppLogManager.ANR_MARKER))

        val latest = AppLogManager.extractLatestBlock(combined, AppLogManager.ANR_MARKER)
        assertTrue("Latest block should be the second dump", latest.contains("StallMs : 4100ms"))
        assertFalse("Latest block should not include the first dump", latest.contains("StallMs : 3420ms"))
    }
}
