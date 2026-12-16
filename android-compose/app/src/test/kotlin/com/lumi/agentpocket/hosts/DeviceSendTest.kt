package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CancellationException

class DeviceSendTest {
    private val home = HostEntry("a", "PC", gatewayId = "home")
    private val work = HostEntry("b", "PC", gatewayId = "work")
    private val index = HostIndex(home.hostId, listOf(home, work))
    private val source = DeviceSessionTarget("home", "codex:same")
    private val target = DeviceSessionTarget("work", "codex:same")
    private val delivery = DeviceDelivery(source, target, "Work", "digest")
    private var data = "[]"
    private fun reopen() = DeviceSendLedger({ data }, { data = it })

    @Test fun lostHandoffAcknowledgementNeverFallsThroughToTargetSendOrAcceptsAnOlderState() {
        val command = delivery.copy(delegated = true)
        val unknown = reopen().submit(command) { throw IOException("lost response") }
        assertEquals(command, unknown)
        assertEquals(command, reopen().submit(delivery) { error("no direct fallback") })
        val row = JSONObject().put("operationId", command.operationId).put("revision", 2).put("state", "running")
            .put("target", target.address()).put("source", target.address())
        assertEquals(unknown, reopen().acceptDelegation(command, row))
        val running = reopen().acceptDelegation(command, row.put("source", source.address()))
        assertEquals("running", running.state)
        assertEquals(running, reopen().acceptDelegation(command, row.put("revision", 1).put("state", "staged")))
        assertEquals(running, reopen().acceptDelegation(command, row.put("revision", 3).put("state", "returned")))
        val done = reopen().acceptDelegation(command, row.put("turnId", "turn-1").put("answer", "verified"))
        assertEquals("verified", done.answer)
        assertTrue(!done.pending)
    }

    @Test fun stagedOperationSurvivesReopenAndOnlyOneControllerCanCrossPostBoundary() {
        val original = delivery.copy(state = "staged", draft = DeviceDraft("check"))
        assertEquals(original, reopen().stage(original))
        assertEquals(original, reopen().stage(original.copy(operationId = "new-op")))
        assertEquals(original, reopen().entries().single())
        var writes = 0
        val outcome = reopen().postStaged(original) {
            writes++
            val claimed = reopen().entries().single()
            assertEquals("uncertain", claimed.state)
            assertNull(claimed.draft)
            reopen().postStaged(original) { error("concurrent re-send") }
            throw IOException("response lost")
        }
        assertEquals("uncertain", outcome.state)
        assertEquals("uncertain", reopen().cancelStage(original).state)
        assertEquals("uncertain", reopen().postStaged(original) { error("replay") }.state)
        assertEquals(1, writes)
        assertTrue(!data.contains("check"))
    }

    @Test fun onlyDisconnectedRoutesOfferStagingWhileRefusalAndIdentityMismatchAreDistinct() {
        fun select(vararg routes: String) = verifiedDeviceEndpoint(routes.toList(), "work") {
            when (it) {
                "offline" -> throw IOException()
                "denied" -> throw PocketHttp.ApiError(401, JSONObject().put("error", "Unauthorized"))
                "busy" -> throw PocketHttp.ApiError(503, JSONObject())
                else -> JSONObject().put("gatewayId", it)
            }
        }
        assertEquals("WORK", select("offline", "different", "WORK").route)
        assertTrue(runCatching { select("denied", "offline") }.exceptionOrNull() is DestinationRefused)
        assertTrue(runCatching { select("different", "offline") }.exceptionOrNull() is DestinationRefused)
        assertTrue(runCatching { select("busy", "offline") }.exceptionOrNull() is PocketHttp.ApiError)
        assertTrue(runCatching { select("offline") }.exceptionOrNull() is DestinationUnavailable)
    }

    @Test fun cancellingTheFirstChunkStopsTheNextChunkAndFinish() {
        for (size in listOf(8, 140_000)) {
            val entry = reopen().stage(delivery.copy(operationId = "cancel-$size", state = "staged", draft = DeviceDraft("file")))
            val calls = mutableListOf<String>()
            val upload = reopen().stagedUpload(entry) { _, body ->
                val action = body.getString("action")
                calls.add(action)
                if (action == "append") reopen().cancelStage(entry)
                JSONObject().put("received", if (action == "begin") 0 else minOf(65536, size))
            }
            val stopped = runCatching {
                snapshot({ ByteArray(size).inputStream() }) {
                    uploadDeviceFile(target, "test.bin", "application/octet-stream", it, DeviceAttachmentLimits.REGULAR, {}, upload)
                }
            }
            assertTrue(stopped.isFailure)
            assertEquals(listOf("begin", "append"), calls)
        }
    }

    @Test fun cancellationDuringUploadPreventsDispatchAndClearsDraft() {
        val original = reopen().stage(delivery.copy(state = "staged", draft = DeviceDraft("message")))
        assertEquals("cancelled", reopen().cancelStage(original).state)
        val late = reopen().postStaged(original) { error("cancelled") }
        assertEquals("cancelled", late.state)
        assertNull(late.draft)
    }

    @Test fun stagedFileUsesFrozenBytesAcrossReopenAndCleansUpOnlyThisOperation() {
        val root = Files.createTempDirectory("stage-test").toFile()
        val bytes = ByteArray(147000) { it.toByte() }
        val spool = DeviceFileSpool(root)
        try {
            val original = withDeviceSnapshot(root, { bytes.inputStream() }) {
                val draft = spool.keep(delivery.operationId, "check", "data.pdf", "application/pdf", it)
                reopen().stage(delivery.copy(state = "staged", draft = draft))
            }
            DeviceFileSpool(root).open(reopen().entries().single()) { file ->
                val read = ByteArray(file.length)
                file.file.readFully(read)
                assertArrayEquals(bytes, read)
                assertEquals(original.draft?.digest, file.digest)
            }
            spool.discard(original.operationId)
            assertTrue(runCatching { spool.open(original) {} }.isFailure)
        } finally { root.deleteRecursively() }
    }

    @Test fun remoteSearchAndNextPageFindSessionBeyondFirstHundredWithoutLosingSelection() {
        val first = fetchDeviceSessions(work, "", 0) {
            val rows = JSONArray()
            repeat(100) { i -> rows.put(JSONObject().put("id", "codex:$i").put("writable", i != 0)) }
            JSONObject().put("sessions", rows).put("total", 101)
        }
        val later = JSONObject().put("id", "codex:100").put("title", "R&D + 后端")
        val next = fetchDeviceSessions(work, "", requireNotNull(first.nextOffset)) { path ->
            assertTrue(path.contains("offset=100"))
            JSONObject().put("sessions", JSONArray().put(later)).put("hasMore", false)
        }
        val chosen = first.append(next).rows.last()
        assertEquals(DeviceSessionTarget("work", "codex:100"), chosen.target)
        assertNull(next.nextOffset)
        assertEquals(chosen, first.selection(chosen))
        val found = fetchDeviceSessions(work, "R&D + 后端", 0) { path ->
            assertTrue(path.contains("&scope=directory"))
            assertEquals("R&D + 后端", java.net.URLDecoder.decode(path.substringAfter("&q=").substringBefore("&"), "UTF-8"))
            JSONObject().put("sessions", JSONArray().put(later))
        }
        assertEquals(chosen, found.rows.single())
        val readOnly = fetchDeviceSessions(work, "", 0) {
            JSONObject().put("sessions", JSONArray().put(later.put("writable", false)))
        }
        assertNull(readOnly.selection(chosen))
        assertTrue(next.append(readOnly).rows.isEmpty())
    }

    @Test fun sameAddressAndKeyCannotOverridePairedIdentity() {
        assertNull(index.pairingMatch("third") { true })
        assertEquals(work, index.pairingMatch("WORK") { true })
        val legacy = home.copy(gatewayId = "")
        assertEquals(work, HostIndex("a", listOf(legacy, work)).pairingMatch("work") { true })
        assertEquals(legacy, HostIndex("a", listOf(legacy)).pairingMatch("work") { true })
    }

    @Test fun recoveryResolvesOriginalTargetAfterHostSwitchAndRejectsAmbiguousPairing() {
        val switched = index.select(work.hostId)
        assertEquals(listOf(work), switched.destinations(source))
        assertEquals("b", switched.deviceHost(target))
        val duplicate = index.copy(hosts = index.hosts + work.copy(hostId = "c"))
        assertTrue(duplicate.destinations(source).isEmpty())
        assertNull(duplicate.deviceHost(target))
        val unpaired = index.copy(hosts = listOf(home, work.copy(gatewayId = "")))
        assertTrue(unpaired.destinations(source).isEmpty())
        assertNull(unpaired.deviceHost(target))
    }

    @Test fun operationMustBeDurableBeforePost() {
        val unavailable = DeviceSendLedger({ "[]" }, {})
        var posts = 0
        val outcome = runCatching {
            unavailable.submit(delivery) {
                posts++
                JSONObject()
            }
        }
        assertTrue(outcome.isFailure)
        assertEquals(0, posts)
    }

    private fun <T> snapshot(open: () -> InputStream, block: (DeviceSnapshot) -> T): T {
        val cache = Files.createTempDirectory("device-send-test").toFile()
        try {
            return withDeviceSnapshot(cache, open, block)
        } finally {
            assertTrue(cache.listFiles().orEmpty().isEmpty())
            assertTrue(cache.delete())
        }
    }

    private fun zeros(length: Int) = object : InputStream() {
        var remaining = length
        override fun read(): Int = error("expected block read")
        override fun read(buffer: ByteArray, off: Int, len: Int): Int {
            assertTrue(len <= 65536)
            if (remaining == 0) return -1
            val size = minOf(len, remaining)
            remaining -= size
            buffer.fill(0, off, off + size)
            return size
        }
    }

    @Test fun oversizedAndEmptyStreamsNeverReachTheNetwork() {
        for (length in listOf(0, 64 * 1024 * 1024 + 1)) {
            val error = runCatching { snapshot({ zeros(length) }) { error("upload started") } }.exceptionOrNull()
            assertTrue(error is InvalidDeviceFile)
        }
    }

    @Test fun onlyVerifiedPeerCanRaiseUploadLimitAndStagedRejectionSurvivesReopen() {
        val peer = verifiedDeviceEndpoint(listOf("home", "work"), "work") { id ->
            JSONObject().put("gatewayId", id).apply {
                if (id == "home") put("fileTransfer", JSONObject().put("maxFileBytes", 67108864))
            }
        }
        snapshot({ zeros(20 * 1024 * 1024 + 1) }) { file ->
            val staged = reopen().stage(delivery.copy(state = "staged", draft = DeviceDraft("file", size = file.length)))
            val failure = runCatching {
                uploadDeviceFile(target, "photo", "image/jpeg", file, peer.maxFileBytes, {}) { _, _ ->
                    error("unexpected upload to legacy target")
                }
            }.exceptionOrNull()
            assertTrue(failure is DeviceFileTooLarge)
            reopen().cancelStage(staged, "rejected", (failure as DeviceFileTooLarge).limit)
            val saved = reopen().entries().single()
            assertTrue(!saved.pending)
            assertNull(saved.draft)
            assertEquals(20 * 1024 * 1024, saved.rejectedFileLimit)
        }
    }

    @Test fun negotiatedLargeImageResumesAsFileWhileRegularImageKeepsLegacyBegin() {
        val peer = verifiedDeviceEndpoint(listOf("work"), "work") {
            JSONObject().put("gatewayId", it).put("fileTransfer", JSONObject().put("maxFileBytes", 67108864))
        }
        for (length in listOf(20 * 1024 * 1024, 64 * 1024 * 1024)) {
            snapshot({ zeros(length) }) { file ->
                val calls = mutableListOf<String>()
                val result = uploadDeviceFile(target, "photo", "image/jpeg", file, peer.maxFileBytes, {}) { _, body ->
                    val action = body.getString("action")
                    calls.add(action)
                    when (action) {
                        "begin" -> {
                            if (length > 20 * 1024 * 1024) assertTrue(body.getBoolean("asFile"))
                            else assertTrue(!body.has("asFile"))
                            assertEquals(file.digest, body.getString("sha256"))
                            JSONObject().put("received", length - 65537)
                        }
                        "append" -> {
                            val offset = body.getInt("offset")
                            val chunk = Base64.getDecoder().decode(body.getString("data"))
                            assertEquals(minOf(65536, length - offset), chunk.size)
                            JSONObject().put("received", offset + chunk.size)
                        }
                        "finish" -> JSONObject().put("received", length).put(
                            "attachment",
                            JSONObject().put("id", "image").put("sha256", file.digest).put("byteLength", length),
                        )
                        else -> error(action)
                    }
                }
                assertEquals("image", result)
                assertEquals(listOf("begin", "append", "append", "finish"), calls)
            }
        }
    }

    @Test fun resumedUploadRejectsMissingOrWrongTargetEvidence() {
        val bytes = "original".encodeToByteArray()
        val digest = AttachmentDedupCache.sha256Hex(bytes)
        snapshot({ bytes.inputStream() }) { file ->
            for (attachment in listOf(
                JSONObject().put("id", "wrong").put("byteLength", bytes.size).put("sha256", "0".repeat(64)),
                JSONObject().put("id", "wrong").put("byteLength", bytes.size + 1).put("sha256", digest),
                JSONObject().put("id", "wrong").put("byteLength", bytes.size),
            )) {
                val outcome = runCatching {
                    uploadDeviceFile(target, "note", "text/plain", file, DeviceAttachmentLimits.REGULAR, { error("unverified completion") }) { _, _ ->
                        JSONObject().put("received", bytes.size).put("attachment", attachment)
                    }
                }
                assertTrue(outcome.exceptionOrNull() is UnverifiedDeviceFile)
            }
        }
    }

    @Test fun unidentifiedReceiptCannotReleasePendingDelivery() {
        val receipt = JSONObject().put("state", "completed")
        assertTrue(!delivery.matchesDestination(receipt))
        receipt.put("operationId", delivery.operationId)
        assertTrue(!delivery.matchesDestination(receipt))
        receipt.put("sessionId", target.sessionId)
        assertTrue(delivery.matchesDestination(JSONObject().put("operation", receipt)))
        val otherHost = JSONObject().put("operation", receipt).put("gatewayId", source.gatewayId)
        assertTrue(!delivery.matchesDestination(otherHost))
        assertTrue(!delivery.matchesDestination(JSONObject(receipt.toString()).put("gatewayId", source.gatewayId)))
        assertTrue(!delivery.matchesDestination(receipt.put("sessionId", "codex:other")))
    }

    @Test fun interruptedUploadResumesOriginalBytesAndReturnsTargetAttachment() {
        val bytes = ByteArray(140_000) { it.toByte() }
        val server = ByteArrayOutputStream()
        val operations = mutableSetOf<String>()
        var interrupt = true
        val progress = mutableListOf<DeviceUploadProgress>()
        fun upload() = snapshot({ bytes.inputStream() }) { file ->
            uploadDeviceFile(target, "sample.bin", "application/octet-stream", file, DeviceAttachmentLimits.REGULAR, { progress.add(it) }) { path, body ->
                assertEquals("/api/attachments/relay", path)
                operations.add(body.getString("operationId"))
                when (body.getString("action")) {
                    "begin" -> {
                        assertEquals("codex:same", body.getString("sessionId"))
                        JSONObject().put("received", server.size())
                    }
                    "append" -> {
                        assertEquals(server.size(), body.getInt("offset"))
                        val chunk = Base64.getDecoder().decode(body.getString("data"))
                        assertTrue(chunk.size <= 65536)
                        server.write(chunk)
                        if (interrupt) throw IOException()
                        JSONObject().put("received", server.size())
                    }
                    "finish" -> JSONObject().put("received", server.size()).put(
                        "attachment",
                        JSONObject().put("id", "work-file").put("byteLength", server.size())
                            .put("sha256", AttachmentDedupCache.sha256Hex(server.toByteArray())),
                    )
                    else -> error("unexpected upload action")
                }
            }
        }
        assertTrue(runCatching { upload() }.exceptionOrNull() is IOException)
        interrupt = false
        assertEquals("work-file", upload())
        assertEquals(listOf(0, 65536, 131072, 140000), progress.map { it.received })
        assertTrue(progress.all { it.total == 140000 })
        assertEquals(1, operations.size)
        assertArrayEquals(bytes, server.toByteArray())
    }

    @Test fun lostResponseAndCancellationRecoverWithoutAnotherPost() {
        for (error in listOf(IOException(), CancellationException())) {
            data = "[]"
            val result = reopen().submit(delivery) {
                assertEquals(delivery, reopen().entries().single())
                throw error
            }
            assertTrue(result.pending)
            val duplicate = reopen().submit(delivery.copy(operationId = "another")) { error("duplicate post") }
            assertEquals(delivery.operationId, duplicate.operationId)
            val receipt = JSONObject().put("state", "completed").put("sessionId", "codex:same")
            reopen().accept(duplicate, receipt.put("gatewayId", "home"))
            reopen().accept(duplicate, receipt.put("gatewayId", "work").put("operationId", "stale"))
            assertTrue(reopen().entries().single().pending)
            reopen().accept(duplicate, receipt.put("operationId", delivery.operationId))
            reopen().accept(duplicate, JSONObject().put("state", "queued"))
            assertEquals("completed", reopen().entries().single().state)
            reopen().submit(delivery) { error("double tap") }
        }
    }

    @Test fun differentSessionOrGatewayCannotSettleAnUnrelatedOperation() {
        reopen().submit(delivery) { JSONObject().put("state", "queued") }
        val mismatch = JSONObject().put("sessionId", "codex:other").put("state", "applied")
        reopen().accept(delivery, JSONObject().put("operation", mismatch))
        assertEquals("queued", reopen().entries().single().state)
        val other = delivery.copy(target = DeviceSessionTarget("third", "codex:same"), operationId = "other")
        reopen().submit(other) { JSONObject().put("state", "rejected") }
        assertEquals(listOf("rejected", "queued"), reopen().entries().map { it.state })
    }
}
