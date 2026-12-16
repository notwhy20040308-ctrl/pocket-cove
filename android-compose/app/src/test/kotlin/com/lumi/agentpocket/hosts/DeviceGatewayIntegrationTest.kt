package com.lumi.agentpocket

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Run with POCKET_DEVICE_INTEGRATION=1. No personal endpoints, account or Android device required. */
class DeviceGatewayIntegrationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test(timeout = 60000)
    fun computerResumesAfterRestartAndReturnsSameTurnWithoutPhone() {
        assumeTrue(System.getenv("POCKET_DEVICE_INTEGRATION") == "1")
        val script = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { File(it, "tests/e2e/gateway/device-delegation-jvm.mjs") }.first { it.isFile }
        val process = ProcessBuilder("node", script.absolutePath).apply {
            environment()["AGENT_POCKET_EVIDENCE"] = temp.root.absolutePath
            redirectError(ProcessBuilder.Redirect.INHERIT)
        }.start()
        val reader = process.inputStream.bufferedReader()
        val writer = process.outputStream.bufferedWriter()
        fun read(): JSONObject {
            while (true) {
                val line = reader.readLine() ?: error("Delegation fixture exited")
                if (line.startsWith("DELEGATION ")) return JSONObject(line.substringAfter("DELEGATION "))
            }
        }
        try {
            val pair = read()
            val source = DeviceSessionTarget(pair.getString("a"), pair.getString("from"))
            val target = DeviceSessionTarget(pair.getString("b"), pair.getString("to"))
            val exchange: DeviceExchange = { path, body ->
                val mobile = if (path.startsWith("/api/health")) path else path.replaceFirst("/api/", "/m/v1/json/")
                val url = URL(pair.getString("url") + mobile)
                check(url.host == "127.0.0.1")
                val conn = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
                try {
                    conn.connectTimeout = 3000
                    conn.readTimeout = 8000
                    conn.setRequestProperty("X-Pocket-App-Key", pair.getString("key"))
                    if (body != null) {
                        conn.doOutput = true
                        conn.setRequestProperty("Content-Type", "application/json")
                        conn.outputStream.use { it.write(body.toString().encodeToByteArray()) }
                    }
                    check(conn.responseCode in 200..299) { "HTTP ${conn.responseCode} on $path" }
                    val response = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                    PocketHttpRouting.stampGateway(path, conn, response)
                    response
                } finally {
                    conn.disconnect()
                }
            }
            val client = DeviceDelegations(DeviceRoute(source.gatewayId, listOf(exchange)), source)
            assertTrue(client.refresh {}.contains(target.gatewayId))
            val file = File(temp.root, "receipts.json")
            fun ledger() = DeviceSendLedger({ if (file.exists()) file.readText() else "[]" }, file::writeText)
            val bytes = ByteArray(4 * 65536 + 1) { (it % 251).toByte() }
            val command = DeviceDelivery(source, target, "Office", "digest", delegated = true)
            val entry = withDeviceSnapshot(temp.root, { bytes.inputStream() }) {
                client.submit(ledger(), command, DeviceDraft("review", "review.bin", "application/octet-stream"), it, {}, {})
            }
            assertEquals("staged", entry.state)
            // Stop making phone requests. Only the PC fixture drives the two fault transitions.
            writer.write(command.operationId + "\n")
            writer.flush()
            val result = read()
            assertTrue(result.getBoolean("restarted"))
            assertEquals("[0,65536,131072,196608,262144]", result.getJSONArray("offsets").toString())
            assertEquals(AttachmentDedupCache.sha256Hex(bytes), result.getString("digest"))
            assertEquals(1, result.getInt("posts"))
            assertEquals(1, result.getInt("visible"))
            assertTrue(result.getString("returned").contains("review complete"))
            client.refresh { ledger().acceptDelegation(entry, it) }
            val observed = ledger().entries().single()
            assertEquals("returned", observed.state)
            assertEquals("ag-13", observed.turnId)
            assertEquals("review complete", observed.answer)
            assertEquals(bytes.size, observed.transferred)
        } finally {
            writer.close()
            if (!process.waitFor(8, TimeUnit.SECONDS)) process.destroyForcibly()
            reader.close()
        }
    }

    @Test(timeout = 60000)
    fun sameNativeAndOperationIdsSurviveOppositeSendsDroppedResponseAndTargetRestart() {
        assumeTrue(System.getenv("POCKET_DEVICE_INTEGRATION") == "1")
        val script = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { File(it, "tests/fixtures/jvm-device-pair.mjs") }.first { it.isFile }
        val process = ProcessBuilder("node", script.absolutePath).apply {
            environment()["AGENT_POCKET_EVIDENCE"] = temp.root.absolutePath
            redirectError(ProcessBuilder.Redirect.INHERIT)
        }.start()
        val reader = process.inputStream.bufferedReader()
        val writer = process.outputStream.bufferedWriter()
        val clients = Executors.newFixedThreadPool(2)
        fun read(command: String? = null): JSONObject {
            if (command != null) {
                writer.write(command + "\n")
                writer.flush()
            }
            while (true) {
                val line = reader.readLine() ?: error("Fixture exited")
                if (line.startsWith("DEVICE_TEST ")) return JSONObject(line.substringAfter("DEVICE_TEST "))
            }
        }
        try {
            val pair = read()
            val home = pair.getJSONObject("home")
            val work = pair.getJSONObject("work")
            val sid = pair.getString("sessionId")
            val op = UUID.randomUUID().toString()
            fun host(site: JSONObject, local: String) =
                HostEntry(local, "PC", gatewayId = site.getString("gatewayId"))
            val phone = HostIndex("a", listOf(host(home, "a"), host(work, "b")))
            val tablet = HostIndex("a", listOf(host(work, "a"), host(home, "b")))
            assertNotEquals(phone.activeEntry().gatewayId, tablet.activeEntry().gatewayId)

            fun http(site: JSONObject, dropReply: Boolean = false): DeviceExchange = { path, body ->
                val url = URL(site.getString("url") + path)
                check(url.host == "127.0.0.1")
                val conn = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
                try {
                    conn.connectTimeout = 3000
                    conn.readTimeout = 8000
                    conn.setRequestProperty("X-Pocket-App-Key", pair.getString("key"))
                    if (body != null) {
                        conn.doOutput = true
                        conn.setRequestProperty("Content-Type", "application/json")
                        conn.outputStream.use { it.write(body.toString().encodeToByteArray()) }
                    }
                    check(conn.responseCode in 200..299) { "HTTP ${conn.responseCode} on $path" }
                    val response = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                    if (path.startsWith("/api/operations/")) {
                        val other = if (site.getString("gatewayId") == home.getString("gatewayId")) work else home
                        val crossed = JSONObject(response.toString()).put("gatewayId", other.getString("gatewayId"))
                        assertThrows(IllegalStateException::class.java) {
                            PocketHttpRouting.stampGateway(path, conn, crossed)
                        }
                        assertEquals(other.getString("gatewayId"), crossed.getString("gatewayId"))
                    }
                    PocketHttpRouting.stampGateway(path, conn, response)
                    if (dropReply && body != null && path.endsWith("/messages")) throw IOException("dropped acknowledgement")
                    response
                } finally {
                    conn.disconnect()
                }
            }
            if (System.getenv("POCKET_FIXTURE_TARGET").isNullOrBlank()) {
                fun link(action: LinkAction) = changeCollaboration(phone.hosts[0], phone.hosts[1], action) { entry ->
                    DeviceRoute(entry.gatewayId, listOf(http(if (entry.hostId == "a") home else work)))
                }
                assertEquals(LinkResult.NotGranted, link(LinkAction.Inspect))
                assertEquals(LinkResult.Available, link(LinkAction.Allow))
                assertEquals(LinkResult.Available, link(LinkAction.Inspect))
                // Only the phone lost its direct route to the receiver. The
                // sender still has to prove the grant with a live handshake.
                fun viaHome() = changeCollaboration(phone.hosts[0], phone.hosts[1], LinkAction.Inspect) { entry ->
                    if (entry.hostId == "b") throw DestinationUnavailable()
                    DeviceRoute(entry.gatewayId, listOf(http(home)))
                }
                assertEquals(LinkResult.Available, viaHome())
                assertEquals(LinkResult.Revoked, link(LinkAction.Revoke))
                assertEquals(LinkResult.NotGranted, link(LinkAction.Inspect))
                assertThrows(DestinationUnavailable::class.java) { viaHome() }
            }
            val sync = CyclicBarrier(2)
            fun report(label: String) = ByteArray(150000) { (it + label.length).toByte() }
            fun send(index: HostIndex, label: String, other: JSONObject, destination: JSONObject, lose: Boolean): DeviceDelivery {
                val source = DeviceSessionTarget(index.activeEntry().gatewayId, sid)
                val targetHost = index.destinations(source).single()
                val route = DeviceRoute(targetHost.gatewayId, listOf(http(other), http(destination, lose)))
                val page = fetchDeviceSessions(targetHost, "", 0, route::get)
                val selected = page.rows.single { it.target.sessionId == sid }
                val found = fetchDeviceSessions(targetHost, sid, 0, route::get)
                assertEquals(selected.target, found.rows.single { it.target.sessionId == sid }.target)
                val command = DeviceDelivery(source, selected.target, selected.title, label, operationId = op)
                val receipts = File(temp.root, label + ".json")
                val ledger = DeviceSendLedger({ if (receipts.exists()) receipts.readText() else "[]" }, receipts::writeText)
                val spool = DeviceFileSpool(File(temp.root, label))
                val entry = withDeviceSnapshot(temp.root, { report(label).inputStream() }) {
                    val draft = spool.keep(op, label, "report.bin", "application/octet-stream", it)
                    ledger.stage(command.copy(state = "staged", draft = draft))
                }
                sync.await(10, TimeUnit.SECONDS)
                val switched = index.select(targetHost.hostId)
                return spool.open(entry) {
                    dispatchDeviceMessage(ledger, route, entry, requireNotNull(entry.draft), it, {}) {
                        check(switched.deviceHost(entry.target) == selected.hostId)
                    }
                }
            }
            val outbound = clients.submit<DeviceDelivery> { send(phone, "from-phone", home, work, true) }
            val inbound = clients.submit<DeviceDelivery> { send(tablet, "from-pad", work, home, false) }
            val unknown = outbound.get(20, TimeUnit.SECONDS)
            val arrived = inbound.get(20, TimeUnit.SECONDS)
            assertEquals("uncertain", unknown.state)
            assertTrue(arrived.state in setOf("accepted", "queued", "completed", "applied"))
            val restarted = read("restart")
            assertEquals(work.getString("gatewayId"), restarted.getString("gatewayId"))
            val ledgerFile = File(temp.root, "from-phone.json")
            val restored = DeviceSendLedger(ledgerFile::readText, ledgerFile::writeText)
            val pending = restored.entries().single()
            val path = "/api/operations/$op"
            val wrong = http(home)(path, null)
            assertEquals(sid, wrong.getString("sessionId"))
            assertEquals(op, wrong.getString("operationId"))
            assertFalse(pending.matchesDestination(wrong))
            assertEquals(pending, restored.accept(pending, wrong))
            val rerouted = DeviceRoute(pending.target.gatewayId, listOf(http(home), http(restarted)))
            val actual = rerouted.get(path)
            assertTrue(pending.matchesDestination(actual))
            val recovered = restored.accept(pending, actual)
            assertTrue(recovered.state in setOf("accepted", "queued", "completed", "applied"))
            assertEquals(recovered, restored.submit(unknown) { error("No resubmit") })
            val queues = read("queues")
            for ((site, label) in listOf("home" to "from-pad", "work" to "from-phone")) {
                val rows = queues.getJSONArray(site)
                assertEquals(1, rows.length())
                assertTrue(rows.getJSONObject(0).getString("text").contains(label))
                assertEquals(AttachmentDedupCache.sha256Hex(report(label)), rows.getJSONObject(0).getString("sha256"))
            }
            println("JVM dual gateway ${home.getString("version")} / ${work.getString("version")}: 1+1 dispatch, original receipt recovered")
        } finally {
            clients.shutdownNow()
            writer.close()
            if (!process.waitFor(8, TimeUnit.SECONDS)) process.destroyForcibly()
            reader.close()
        }
    }
}
