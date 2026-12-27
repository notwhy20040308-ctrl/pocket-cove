package com.lumi.agentpocket

import android.content.Context
import android.util.AtomicFile
import com.lumi.agentpocket.R
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.json.JSONObject

internal const val pendingPath = "/api/pending-interactions"

internal data class PendingPage(
    val feed: String, val seq: Long, val rows: List<PendingInteraction>, val next: String?
) {
    companion object {
        fun parse(body: JSONObject): PendingPage {
            require(body.getInt("schemaVersion") == 1)
            val rows = body.getJSONArray("items")
            return PendingPage(body.getString("feedId"), body.getLong("pendingRevision"),
                (0 until rows.length()).map { decodePendingCard(rows.getJSONObject(it)).summaryOnly() },
                if (body.isNull("nextCursor")) null else body.getString("nextCursor"))
                .also { require(it.feed.isNotBlank() && it.seq >= 0) }
        }
    }
}

internal fun decodePendingCard(body: JSONObject): PendingInteraction {
    val card = pendingJson.decodeFromString<PendingInteraction>(body.toString())
    val approval = card.approval ?: return card
    return card.copy(approval = approval.copy(decisions = card.decisions))
}

internal interface PendingEndpoint {
    val scopeId: String
    val first: PendingPage
    val access: Map<Pair<String, String>, PendingAccess>
    fun page(cursor: String?): PendingPage
    fun detail(id: String): PendingInteraction
    fun answer(id: String, envelope: String): JSONObject
    fun dismiss(id: String, envelope: String): JSONObject
    fun receipt(operationId: String): JSONObject
    fun stream(cursor: String, handle: PocketStreamClient.StreamHandle, listener: PocketStreamClient.SseListener)
}

internal interface PendingCache {
    fun restore(scopeId: String): PendingProjection
    fun store(scopeId: String, data: PendingProjection)
}

internal fun pendingScope(vararg parts: String): String {
    val input = parts.joinToString("") { "${it.length}:$it" }.toByteArray()
    return MessageDigest.getInstance("SHA-256").digest(input).joinToString("") { "%02x".format(it) }
}

internal class PendingFiles(context: Context) : PendingCache {
    private val dir = File(context.noBackupFilesDir, "pending_interactions_v1")
    private fun file(scope: String): AtomicFile {
        require(scope.matches(Regex("[0-9a-f]{64}")))
        return AtomicFile(File(dir, scope))
    }
    override fun restore(scopeId: String): PendingProjection {
        val data = try { file(scopeId).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() } }
        catch (_: java.io.FileNotFoundException) { return PendingProjection() }
        return pendingJson.decodeFromString(data)
    }
    override fun store(scopeId: String, data: PendingProjection) {
        check(dir.isDirectory || dir.mkdirs())
        val file = file(scopeId)
        val output = file.startWrite()
        try {
            output.write(pendingJson.encodeToString(data).toByteArray())
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }
}

internal class PendingGatewayEndpoint(
    pairing: String,
    private val get: (String) -> JSONObject,
    private val post: (String, String) -> JSONObject,
    private val verifyPairing: (String) -> Boolean,
    private val subscribe: (String, PocketStreamClient.StreamHandle, PocketStreamClient.SseListener) -> Unit
) : PendingEndpoint {
    private val health = get(MobileWireRoutes.HEALTH)
    private val gateway = PocketHttp.cleanGatewayId(health.getString("gatewayId")).also { require(it.isNotBlank()) }
    override val first = PendingPage.parse(get(pendingPath))
    override val scopeId = pendingScope(gateway, first.feed, pairing)
    override val access = buildMap {
        val adapters = health.getJSONObject("adapters")
        for (platform in adapters.keys()) {
            val pending = adapters.optJSONObject(platform)?.optJSONObject("capabilities")?.optJSONObject("pendingInteractions")
            for (kind in listOf("approval", "question")) {
                val cap = pending?.optJSONObject(kind)
                put(platform to kind, PendingAccess(cap?.optBoolean("observe") == true,
                    cap?.optBoolean("answer") == true && !health.optBoolean("sessionWritesHeld")))
            }
        }
    }

    override fun page(cursor: String?) = if (cursor == null) PendingPage.parse(get(pendingPath))
        else PendingPage.parse(get("$pendingPath?cursor=" + URLEncoder.encode(cursor, "UTF-8")))
    override fun detail(id: String) = decodePendingCard(get("$pendingPath/$id").getJSONObject("interaction"))
    override fun receipt(operationId: String): JSONObject = get("$pendingPath/operations/$operationId")

    override fun answer(id: String, envelope: String) = write(id, "answer", envelope)
    override fun dismiss(id: String, envelope: String) = write(id, "dismiss", envelope)

    private fun write(id: String, action: String, envelope: String): JSONObject {
        // An address can acquire another feed while the original card is still displayed.
        check(get("$pendingPath?limit=1").getString("feedId") == first.feed && verifyPairing(gateway))
        return post("$pendingPath/$id/$action", envelope)
    }

    override fun stream(cursor: String, handle: PocketStreamClient.StreamHandle, listener: PocketStreamClient.SseListener) =
        subscribe(cursor, handle, listener)
}

internal class PhonePendingTransport(private val context: Context, private val store: PocketStore) {
    fun connect(): PendingEndpoint {
        var last: Exception = IOException(context.getString(R.string.chat_pending_no_connection))
        val invite = store.get("relay_invite", "")
        val appKey = PocketHttp.activeAppKey(store)
        for (route in PocketHttp.orderedCandidatesForRequest(context, store)) {
            val ep = PocketHttp.Endpoint(route.baseUrl, route.channel, invite, route.lanBinding)
            try {
                return PendingGatewayEndpoint(pendingScope(appKey, invite),
                    get = { path -> PocketHttp.requestOnce(context, store, ep, path, "GET", null) },
                    post = { path, body -> PocketHttp.postPendingAnswer(context, store, ep, path, body) },
                    verifyPairing = { gateway ->
                        invite == store.get("relay_invite", "") &&
                            appKey == PocketHttp.activeAppKey(store) &&
                            gateway == PocketHttp.knownGatewayId(store, ep)
                    },
                    subscribe = { cursor, handle, listener -> PocketStreamClient.streamPending(context, store, ep, cursor, handle, listener) })
            } catch (e: Exception) { last = e }
        }
        throw last
    }
}
