package com.lumi.agentpocket

import android.content.Context
import org.json.JSONObject

internal enum class LinkAction { Inspect, Allow, Revoke }
internal enum class LinkResult { Available, NotGranted, Incomplete, Revoked, CleanupPending }

// A route is resolved against the selected gateway ID, independent of the foreground chat.
internal fun changeCollaboration(
    source: HostEntry,
    destination: HostEntry,
    action: LinkAction,
    route: (HostEntry) -> DeviceRoute,
): LinkResult {
    require(source.gatewayId.isNotBlank() && destination.gatewayId.isNotBlank() &&
        !source.gatewayId.equals(destination.gatewayId, true))

    fun DeviceRoute.command(name: String, peer: HostEntry, linkKey: String? = null): JSONObject {
        val payload = JSONObject().put("gatewayId", gatewayId.lowercase())
            .put("peerId", peer.gatewayId.lowercase()).put("action", name)
        if (linkKey != null) payload.put("linkKey", linkKey)
        return post(MobileWireRoutes.COLLABORATION, payload).also { check(it.getBoolean("ok")) }
    }

    val receiver by lazy { route(destination) }
    val sender by lazy { route(source) }
    when (action) {
        LinkAction.Revoke -> {
            check(!receiver.command("revoke", source).getBoolean("granted"))
            return try {
                check(!sender.command("disconnect", destination).getBoolean("connected"))
                LinkResult.Revoked
            } catch (_: Exception) {
                LinkResult.CleanupPending
            }
        }
        LinkAction.Inspect -> {
            // A successful prepare already includes a live, scoped handshake
            // with the receiver. The phone need not reach it independently.
            val connected = try {
                sender.command("prepare", destination).getBoolean("connected")
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (connected) return LinkResult.Available
            return if (receiver.command("status", source).getBoolean("granted")) LinkResult.Incomplete
            else LinkResult.NotGranted
        }
        LinkAction.Allow -> {
            if (sender.command("prepare", destination).getBoolean("connected")) return LinkResult.Available
            val key = receiver.command("grant", source).getString("linkKey")
            return try {
                check(sender.command("connect", destination, key).getBoolean("connected"))
                LinkResult.Available
            } catch (_: Exception) {
                LinkResult.Incomplete
            }
        }
    }
}

internal fun updateCollaboration(context: Context, from: HostEntry, to: HostEntry, action: LinkAction): LinkResult =
    PocketStore(context, to.hostId).use { receiver ->
        PocketStore(context, from.hostId).use { sender ->
            changeCollaboration(from, to, action) { host ->
                DeviceRoute(context, if (host.hostId == from.hostId) sender else receiver, host.gatewayId)
            }
        }
    }
