package com.lumi.agentpocket

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal data class DeviceDestination(val hostId: String, val target: DeviceSessionTarget, val title: String)
internal data class DeviceFile(val uri: Uri, val name: String, val mime: String, val size: Long? = null)
internal class InvalidDeviceFile : Exception()
internal class DeviceFileTooLarge(val limit: Int) : Exception()
internal class DestinationUnavailable : Exception()
internal class DestinationRefused : Exception()

internal data class DeviceEndpoint<T>(val route: T, val maxFileBytes: Int)

internal fun <T> verifiedDeviceEndpoint(routes: List<T>, gatewayId: String, probe: (T) -> JSONObject): DeviceEndpoint<T> {
    if (routes.isEmpty() || gatewayId.isBlank()) throw DestinationRefused()
    var refused = false
    var failure: Exception? = null
    for (route in routes) {
        try {
            val health = probe(route)
            if (health.optString("gatewayId").equals(gatewayId, true)) {
                val limit = health.optJSONObject("fileTransfer")?.optLong("maxFileBytes")
                return DeviceEndpoint(route, DeviceAttachmentLimits.peer(limit))
            }
            refused = true
        } catch (e: PocketHttp.ApiError) {
            if (e.status in listOf(401, 403) || e.code == "TRANSPORT_IDENTITY_MISMATCH") refused = true
            else failure = e
        } catch (e: java.io.IOException) {
            // Only transport failure is eligible for explicit offline staging.
        } catch (e: org.json.JSONException) {
            failure = e
        }
    }
    if (refused) throw DestinationRefused()
    failure?.let { throw it }
    throw DestinationUnavailable()
}
internal class UnverifiedDeviceFile : Exception()
private const val UPLOAD_CHUNK = 64 * 1024
internal data class DeviceUploadProgress(val received: Int, val total: Int)
internal data class DeviceSnapshot(val file: RandomAccessFile, val length: Int, val digest: String)

internal fun <T> withDeviceSnapshot(cache: File, open: () -> InputStream, send: (DeviceSnapshot) -> T): T {
    val temp = File.createTempFile("device-upload-", ".part", cache)
    try {
        return RandomAccessFile(temp, "rw").use { snapshot ->
            temp.delete()
            val sha = MessageDigest.getInstance("SHA-256")
            var length = 0
            open().use { input ->
                val buffer = ByteArray(UPLOAD_CHUNK)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    length += size
                    if (length > DeviceAttachmentLimits.CHUNKED) throw InvalidDeviceFile()
                    snapshot.write(buffer, 0, size)
                    sha.update(buffer, 0, size)
                }
            }
            if (length == 0) throw InvalidDeviceFile()
            val digest = sha.digest().joinToString("") { "%02x".format(it) }
            send(DeviceSnapshot(snapshot, length, digest))
        }
    } finally {
        temp.delete()
    }
}

internal fun DeviceDelivery.matchesDestination(receipt: JSONObject): Boolean {
    val operation = receipt.optJSONObject("operation") ?: receipt
    if (listOf(receipt, operation).any {
            !it.optString("gatewayId").ifBlank { target.gatewayId }.equals(target.gatewayId, ignoreCase = true)
        }
    ) return false
    return operation.optString("operationId").ifBlank { receipt.optString("operationId") } == operationId &&
        operation.optString("sessionId").ifBlank { receipt.optString("sessionId") } == target.sessionId
}

internal fun HostIndex.deviceHost(target: DeviceSessionTarget): String? =
    target.resolveHost(hosts.associate { it.hostId to it.gatewayId })

internal fun HostIndex.destinations(source: DeviceSessionTarget): List<HostEntry> {
    if (deviceHost(source) == null) return emptyList()
    return hosts.filter { host ->
        host.gatewayId.isNotBlank() && !host.gatewayId.equals(source.gatewayId, true) &&
            deviceHost(DeviceSessionTarget(host.gatewayId, source.sessionId)) == host.hostId
    }
}

internal typealias DeviceExchange = (String, JSONObject?) -> JSONObject

internal class DeviceRoute(
    val gatewayId: String,
    routes: List<DeviceExchange>,
) {
    constructor(context: Context, store: PocketStore, gatewayId: String) : this(
        gatewayId,
        PocketHttp.orderedCandidatesForRequest(context, store).map { candidate ->
            { path, body ->
                PocketHttp.requestOnce(context, store, candidate, path, if (body == null) "GET" else "POST", body)
            }
        },
    )

    private val endpoint = verifiedDeviceEndpoint(routes, gatewayId) { it(MobileWireRoutes.HEALTH + "?readonly=1", null) }
    val maxFileBytes get() = endpoint.maxFileBytes

    private fun exchange(path: String, body: JSONObject?): JSONObject {
        val response = endpoint.route(path, body)
        if (!response.optString("gatewayId").equals(gatewayId, ignoreCase = true)) throw DestinationRefused()
        return response
    }

    fun get(path: String): JSONObject = exchange(path, null)
    fun post(path: String, body: JSONObject): JSONObject = exchange(path, body)
}

// PocketAttachmentClient retries across candidate routes. Pin every chunk to the verified endpoint.
internal fun uploadDeviceFile(
    target: DeviceSessionTarget,
    name: String,
    mime: String,
    snapshot: DeviceSnapshot,
    maxFileBytes: Int,
    progress: (DeviceUploadProgress) -> Unit,
    post: (String, JSONObject) -> JSONObject,
): String {
    val (file, total, digest) = snapshot
    if (total > maxFileBytes) throw DeviceFileTooLarge(maxFileBytes)
    val key = listOf(target.gatewayId, target.sessionId, name, mime, digest).joinToString("\u0000")
    val id = UUID.nameUUIDFromBytes(key.encodeToByteArray()).toString()
    fun transfer(action: String, data: JSONObject = JSONObject()) =
        post("/api/attachments/relay", data.put("operationId", id).put("action", action))
    val started = transfer(
        "begin",
        JSONObject().put("name", name).put("mediaType", mime).put("sessionId", target.sessionId)
            .put("byteLength", total).put("sha256", digest)
            .apply { if (total > DeviceAttachmentLimits.REGULAR) put("asFile", true) },
    )
    var offset = started.getInt("received")
    require(offset in 0..total)
    file.seek(offset.toLong())
    val buffer = ByteArray(UPLOAD_CHUNK)
    while (offset < total) {
        progress(DeviceUploadProgress(offset, total))
        val length = minOf(buffer.size, total - offset)
        file.readFully(buffer, 0, length)
        val chunk = Base64.getEncoder().encodeToString(if (length == buffer.size) buffer else buffer.copyOf(length))
        val received = transfer("append", JSONObject().put("offset", offset).put("data", chunk)).getInt("received")
        require(received == offset + length)
        offset = received
    }
    val finished = if (started.has("attachment")) started else transfer("finish")
    val attachment = finished.optJSONObject("attachment") ?: throw UnverifiedDeviceFile()
    if (finished.optLong("received", -1L) != total.toLong() ||
        attachment.optLong("byteLength", -1L) != total.toLong() ||
        !attachment.optString("sha256").equals(digest, true) ||
        attachment.isNull("id") || attachment.optString("id").isBlank()
    ) throw UnverifiedDeviceFile()
    progress(DeviceUploadProgress(total, total))
    return attachment.getString("id")
}

internal data class DeviceSessionPage(
    val rows: List<DeviceDestination> = emptyList(),
    val nextOffset: Int? = null,
    val unavailable: Set<DeviceSessionTarget> = emptySet(),
) {
    fun append(page: DeviceSessionPage): DeviceSessionPage {
        val replaced = page.rows.mapTo(page.unavailable.toMutableSet()) { it.target }
        return page.copy(rows = rows.filterNot { it.target in replaced } + page.rows)
    }

    fun selection(previous: DeviceDestination?): DeviceDestination? {
        if (previous == null || previous.target in unavailable) return null
        return rows.firstOrNull { it.hostId == previous.hostId && it.target == previous.target } ?: previous
    }
}

private fun deviceSessionRows(host: HostEntry, rows: JSONArray): DeviceSessionPage {
    val available = linkedMapOf<DeviceSessionTarget, DeviceDestination>()
    val unavailable = mutableSetOf<DeviceSessionTarget>()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val target = runCatching { DeviceSessionTarget(host.gatewayId, row.getString("id")) }.getOrNull() ?: continue
        if (!row.optBoolean("writable", true) || row.optBoolean("archived")) {
            unavailable += target
            available.remove(target)
        } else if (target !in unavailable) {
            val title = row.optString("displayTitle").ifBlank { row.optString("title") }.ifBlank { target.sessionId }
            available[target] = DeviceDestination(host.hostId, target, title)
        }
    }
    return DeviceSessionPage(available.values.toList(), unavailable = unavailable)
}

internal fun fetchDeviceSessions(
    host: HostEntry,
    query: String,
    offset: Int,
    get: (String) -> JSONObject,
): DeviceSessionPage {
    val request = DeviceDirectoryQuery(query, offset, 100)
    val body = get(request.path)
    val rows = body.getJSONArray("sessions")
    return deviceSessionRows(host, rows).copy(nextOffset = request.nextOffset(body, rows.length()))
}

internal fun dispatchDeviceMessage(
    ledger: DeviceSendLedger,
    route: DeviceRoute,
    command: DeviceDelivery,
    draft: DeviceDraft,
    snapshot: DeviceSnapshot?,
    progress: (DeviceUploadProgress) -> Unit,
    checkBinding: () -> Unit,
): DeviceDelivery {
    require(command.target.gatewayId.equals(route.gatewayId, ignoreCase = true))
    val body = JSONObject().put("text", draft.text).put("operationId", command.operationId)
        .put("clientOpId", command.operationId).put("mode", "queue").put("isolated", true)
    if (snapshot != null) {
        val post = if (command.state == "staged") ledger.stagedUpload(command, route::post) else route::post
        val attachment = uploadDeviceFile(
            command.target, draft.name, draft.mime, snapshot, route.maxFileBytes, progress,
        ) { path, payload ->
            checkBinding()
            post(path, payload)
        }
        body.put("attachments", JSONArray().put(attachment))
    }
    val sid = URLEncoder.encode(command.target.sessionId, "UTF-8")
    checkBinding()
    val send = {
        val response = route.post("/api/agents/sessions/$sid/messages", body)
        if (command.matchesDestination(response)) response else JSONObject()
    }
    return if (command.state == "staged") ledger.postStaged(command, send) else ledger.submit(command, send)
}

internal class DeviceSendClient(context: Context) {
    private val app = context.applicationContext
    private val registry = PairedHostRegistry(app)
    private val spool = DeviceFileSpool(app.filesDir)

    fun cachedSessions(host: HostEntry): List<DeviceDestination> =
        PocketStore(app, host.hostId).use { deviceSessionRows(host, it.cachedSessions()).rows }

    fun sessions(host: HostEntry, query: String, offset: Int): DeviceSessionPage =
        PocketStore(app, host.hostId).use { store ->
            fetchDeviceSessions(host, query, offset, DeviceRoute(app, store, host.gatewayId)::get)
        }

    fun history(source: DeviceSessionTarget): List<DeviceDelivery> =
        registry.index().destinations(source).flatMap { host ->
            PocketStore(app, host.hostId).use { store ->
                DeviceSendLedger.forStore(store).entries().filter {
                    it.source == source && it.target.gatewayId.equals(host.gatewayId, true)
                }
            }
        }

    private fun <T> withSource(source: DeviceSessionTarget, action: (DeviceDelegations) -> T): T {
        val hostId = registry.index().deviceHost(source) ?: throw DestinationRefused()
        return PocketStore(app, hostId).use { store ->
            action(DeviceDelegations(DeviceRoute(app, store, source.gatewayId), source))
        }
    }

    fun refreshDelegations(source: DeviceSessionTarget): Set<String> {
        val entries = history(source).filter { it.delegated && it.pending }.associateBy { it.operationId }
        return withSource(source) { remote ->
            remote.refresh { row ->
                val entry = entries[row.optString("operationId")] ?: return@refresh
                val hostId = registry.index().deviceHost(entry.target) ?: return@refresh
                PocketStore(app, hostId).use { store ->
                    val current = DeviceSendLedger.forStore(store).acceptDelegation(entry, row)
                    if (current != entry) revision.update { it + 1 }
                }
            }
        }
    }

    fun submit(
        source: DeviceSessionTarget,
        destination: DeviceDestination,
        text: String,
        file: DeviceFile?,
        stage: Boolean = false,
        delegate: Boolean = false,
        progress: (DeviceUploadProgress) -> Unit,
    ): DeviceDelivery {
        val (hostId, target, title) = destination
        fun checkBinding() {
            val index = registry.index()
            require(index.deviceHost(target) == hostId && index.destinations(source).any { it.hostId == hostId })
        }
        checkBinding()
        require(text.isNotBlank() || file != null)
        fun deliver(snapshot: DeviceSnapshot?): DeviceDelivery {
            val content = JSONArray().put(text).put(snapshot?.digest.orEmpty())
            if (file != null) content.put(file.name).put(file.mime)
            val command = DeviceDelivery(source, target, title, AttachmentDedupCache.sha256Hex(content.toString().encodeToByteArray()))
            checkBinding()
            return PocketStore(app, hostId).use { store ->
                val ledger = DeviceSendLedger.forStore(store)
                ledger.entries().firstOrNull {
                    it.pending && it.target == target && it.source == source && it.fingerprint == command.fingerprint
                }?.let { return@use it }
                if (delegate) {
                    require(!stage)
                    return@use withSource(source) { remote ->
                        remote.submit(
                            ledger, command.copy(delegated = true),
                            DeviceDraft(text, file?.name.orEmpty(), file?.mime.orEmpty()),
                            snapshot, progress, ::checkBinding,
                        )
                    }
                }
                if (stage) {
                    var keep = false
                    try {
                        val draft = if (file != null && snapshot != null) {
                            spool.keep(command.operationId, text, file.name, file.mime, snapshot)
                        } else DeviceDraft(text)
                        checkBinding()
                        val saved = ledger.stage(command.copy(state = "staged", draft = draft))
                        keep = saved.operationId == command.operationId
                        return@use saved
                    } finally {
                        if (!keep && file != null) spool.discard(command.operationId)
                    }
                }
                val route = DeviceRoute(app, store, target.gatewayId)
                dispatchDeviceMessage(ledger, route, command, DeviceDraft(text, file?.name.orEmpty(), file?.mime.orEmpty()),
                    snapshot, progress, ::checkBinding)
            }
        }
        val result = if (file == null) {
            deliver(null)
        } else {
            if (file.size != null && file.size !in 1L..DeviceAttachmentLimits.CHUNKED.toLong()) throw InvalidDeviceFile()
            withDeviceSnapshot(app.cacheDir, {
                app.contentResolver.openInputStream(file.uri) ?: throw InvalidDeviceFile()
            }, ::deliver)
        }
        revision.update { it + 1 }
        if (result.pending && !result.delegated) recover(hostId)
        return result
    }

    fun cancel(entry: DeviceDelivery) {
        val hostId = registry.index().deviceHost(entry.target) ?: return
        PocketStore(app, hostId).use {
            val ledger = DeviceSendLedger.forStore(it)
            val current = if (entry.delegated) withSource(entry.source) { remote ->
                remote.cancel(entry, ledger)
            } else ledger.cancelStage(entry)
            if (current.state == "cancelled") spool.discard(current.operationId)
        }
        revision.update { it + 1 }
    }

    private fun resumeStage(hostId: String, entry: DeviceDelivery, ledger: DeviceSendLedger, route: DeviceRoute) {
        val draft = entry.draft ?: return
        fun checkBinding() {
            val index = registry.index()
            require(index.deviceHost(entry.target) == hostId && index.deviceHost(entry.source) != null)
        }
        try {
            checkBinding()
            if (draft.size == 0) dispatchDeviceMessage(ledger, route, entry, draft, null, {}, ::checkBinding)
            else spool.open(entry) { dispatchDeviceMessage(ledger, route, entry, draft, it, {}, ::checkBinding) }
        } catch (e: DeviceFileTooLarge) {
            ledger.cancelStage(entry, "rejected", e.limit)
        } catch (e: Exception) {
            if (e is InvalidDeviceFile || e is UnverifiedDeviceFile || e is java.io.FileNotFoundException ||
                e is PocketHttp.ApiError && e.status in setOf(400, 413, 422)
            ) ledger.cancelStage(entry, "rejected")
        } finally {
            if (ledger.entries().none { it.operationId == entry.operationId && it.state == "staged" }) {
                spool.discard(entry.operationId)
                revision.update { it + 1 }
            }
        }
    }

    fun recoverAll() {
        scope.launch {
            registry.index().hosts.filter { it.gatewayId.isNotBlank() }.forEach { recover(it.hostId) }
        }
    }

    private fun recover(hostId: String) {
        if (!checking.add(hostId)) return
        scope.launch {
            try {
                for (wait in listOf(0L, 4_000L, 20_000L)) {
                    delay(wait)
                    val index = registry.index()
                    val host = index.hosts.singleOrNull { it.hostId == hostId } ?: return@launch
                    PocketStore(app, hostId).use { store ->
                        val ledger = DeviceSendLedger.forStore(store)
                        val pending = ledger.entries().filter { !it.delegated && it.pending && index.deviceHost(it.target) == hostId }
                        if (pending.isEmpty()) return@launch
                        val route = try {
                            DeviceRoute(app, store, host.gatewayId)
                        } catch (_: DestinationRefused) {
                            pending.filter { it.state == "staged" }.forEach { entry ->
                                val next = ledger.cancelStage(entry, "rejected")
                                if (next.state == "rejected") spool.discard(entry.operationId)
                            }
                            revision.update { it + 1 }
                            return@launch
                        } catch (_: Exception) {
                            return@use
                        }
                        for (entry in pending.asReversed()) {
                            if (entry.state == "staged") {
                                resumeStage(hostId, entry, ledger, route)
                                continue
                            }
                            val receipt = runCatching { route.get("/api/operations/" + entry.operationId) }.getOrNull()
                                ?: continue
                            if (entry.matchesDestination(receipt) && ledger.accept(entry, receipt) != entry) revision.update { it + 1 }
                        }
                    }
                }
            } catch (_: Exception) {
                // No evidence of delivery. Leave the entry pending for the next foreground refresh.
            } finally {
                checking.remove(hostId)
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val checking = ConcurrentHashMap.newKeySet<String>()
        val revision = MutableStateFlow(0L)
    }
}
