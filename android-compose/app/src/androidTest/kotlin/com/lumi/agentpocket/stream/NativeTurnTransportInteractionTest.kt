package com.lumi.agentpocket

import androidx.test.platform.app.InstrumentationRegistry
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAction
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAdmission
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnReceipt
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnRequest
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName

class NativeTurnTransportInteractionTest {
    @get:Rule val testName = TestName()

    @Test fun pairedProbeTimeoutUsesHealthyFallbackForOneNativePost() = paired { lan, tail, submit, _ ->
        lan.stallProbe = true
        val receipt = submit()
        assertEquals(ExtensionRemoteTurnStatus.QUEUED, receipt.status)
        assertTrue(lan.requests.contains("GET " + MobileWireRoutes.TRANSPORT_CAPABILITIES))
        assertTrue(lan.posts.isEmpty())
        assertEquals(listOf(OPERATION), tail.posts)
        assertTrue(tail.requests.any { it.startsWith("POST /m/v1/json/") })
    }

    @Test fun twoFailedPairedProbesPreserveNonDeliveryThroughReceiptLookup() = paired { lan, tail, submit, readReceipt ->
        lan.stallProbe = true
        tail.stallProbe = true
        val receipt = submit()
        assertEquals(ExtensionRemoteTurnAdmission.NOT_FORWARDED, receipt.admission)
        assertTrue(listOf(lan, tail).all { it.requests.contains("GET " + MobileWireRoutes.TRANSPORT_CAPABILITIES) })
        lan.stallProbe = false
        tail.stallProbe = false
        assertEquals(ExtensionRemoteTurnStatus.MISSING, readReceipt().status)
        assertTrue(listOf(lan, tail).flatMap { it.requests }.any { it.endsWith("/operations/" + OPERATION) })
        assertTrue(lan.posts.isEmpty() && tail.posts.isEmpty())
    }

    @Test fun lostReplyAfterBodyNeverSendsNativeActionToSecondRoute() = paired { lan, tail, submit, _ ->
        lan.dropPostReply = true
        val receipt = submit()
        assertEquals(ExtensionRemoteTurnStatus.UNKNOWN, receipt.status)
        assertEquals(ExtensionRemoteTurnAdmission.UNCONFIRMED, receipt.admission)
        assertEquals(listOf(OPERATION), lan.posts)
        assertTrue(tail.posts.isEmpty())
    }

    private fun paired(assertions: (Route, Route, () -> ExtensionRemoteTurnReceipt, () -> ExtensionRemoteTurnReceipt) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = UUID.randomUUID().toString()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            PocketStore(context, host).use { store ->
                Route("lan", host).use { lan ->
                    Route("tailscale", host).use { tail ->
                        store.put("net_mode", "lan")
                        store.put("app_key", "native-transport-test-pair")
                        store.put("lan_base", lan.url)
                        store.put("tailscale_base", tail.url)
                        PocketHttp.candidateEndpoints(store).forEach { PocketHttp.rememberGatewayId(store, it, host) }
                        val client = AndroidTestRemoteTurnClient(context, store)
                        val request = ExtensionRemoteTurnRequest(
                            sessionId = "aistudio:wire-test",
                            operationId = OPERATION,
                            action = ExtensionRemoteTurnAction.DELETE,
                            target = AndroidTestRemoteTurnTarget("answer", 1, "assistant", "Body", setOf("delete"), "Body", "", null),
                            text = null,
                        )
                        val receipts = JSONArray()
                        fun observe(receipt: ExtensionRemoteTurnReceipt): ExtensionRemoteTurnReceipt {
                            receipts.put(JSONObject().put("status", receipt.status.name).put("admission", receipt.admission.name))
                            return receipt
                        }
                        assertions(lan, tail,
                            { observe(awaitReceipt { done -> scope.runAsyncReceipt({ client.submit(request) }, done) }) },
                            { observe(awaitReceipt { done -> scope.runAsyncReceipt({ client.readReceipt(request) }, done) }) })
                        val trace = JSONObject().put("operationId", OPERATION).put("receipts", receipts)
                            .put("lanRequests", JSONArray(lan.requests)).put("lanPosts", JSONArray(lan.posts))
                            .put("alternateRequests", JSONArray(tail.requests)).put("alternatePosts", JSONArray(tail.posts))
                        context.openFileOutput("paired-transport-" + testName.methodName + ".json", 0)
                            .bufferedWriter().use { it.write(trace.toString(2)) }
                    }
                }
            }
        } finally {
            scope.cancel()
            context.deleteDatabase(PairedHostRegistry.database(host))
        }
    }

    private fun awaitReceipt(start: ((ExtensionRemoteTurnReceipt) -> Unit) -> Unit): ExtensionRemoteTurnReceipt {
        val receipt = CompletableDeferred<ExtensionRemoteTurnReceipt>()
        start { receipt.complete(it) }
        return runBlocking { withTimeout(45_000) { receipt.await() } }
    }

    private class Route(private val entry: String, private val gateway: String) : Closeable {
        private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:" + server.localPort
        val requests = CopyOnWriteArrayList<String>()
        val posts = CopyOnWriteArrayList<String>()
        @Volatile var stallProbe = false
        @Volatile var dropPostReply = false
        private val worker = thread(isDaemon = true, name = "native-turn-test-" + entry) {
            while (!server.isClosed) {
                try {
                    server.accept().use(::respond)
                } catch (_: IOException) {
                    // The timed-out client may already have closed its socket.
                } catch (_: InterruptedException) {
                    break
                }
            }
        }

        private fun respond(socket: Socket) {
            socket.soTimeout = 4_000
            val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
            val request = input.readLine()?.substringBeforeLast(" HTTP/") ?: return
            var length = 0
            while (true) {
                val header = input.readLine().orEmpty()
                if (header.isEmpty()) break
                if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
            }
            requests += request
            val data = JSONObject()
            var status = 200
            when {
                request == "GET " + MobileWireRoutes.TRANSPORT_CAPABILITIES -> {
                    if (stallProbe) { Thread.sleep(7_000); return }
                    val hops = JSONArray().put("gateway")
                    if (entry == "tailscale") hops.put("tailscale_edge")
                    data.put("version", "m-v1").put("entry", entry).put("gatewayId", gateway).put("hops", hops)
                }
                request.startsWith("POST ") && request.endsWith("/turn-action") -> {
                    val chars = CharArray(length)
                    var offset = 0
                    while (offset < length) {
                        val count = input.read(chars, offset, length - offset)
                        if (count < 0) return
                        offset += count
                    }
                    val body = JSONObject(String(chars))
                    val op = body.getString("operationId")
                    posts += op
                    if (dropPostReply) return
                    data.put("operationId", op).put("receiptState", "completed").put("result", body.put("state", "queued"))
                }
                else -> { status = 404; data.put("code", "OPERATION_NOT_FOUND") }
            }
            val bytes = data.toString().toByteArray(Charsets.UTF_8)
            val head = "HTTP/1.1 " + status + " " + (if (status == 200) "OK" else "Not Found") +
                "\r\nContent-Type: application/json\r\nX-Pocket-Gateway-Id: " + gateway +
                "\r\nX-Pocket-Transport-Version: m-v1\r\nContent-Length: " + bytes.size + "\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply { write(head.toByteArray(Charsets.US_ASCII)); write(bytes); flush() }
        }

        override fun close() {
            server.close()
            worker.interrupt()
            worker.join(4_000)
        }
    }

    private companion object {
        const val OPERATION = "op-5c83722b-178a-4368-87d2-3c8d68421bb0"
    }
}
