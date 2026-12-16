package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

// The shared route object lives in protocol-kmp. Keep this feature's route
// extension alongside its wire decoder until the shared contract is adopted.
internal val MobileWireRoutes.delegations: String get() = "/api/device/delegations"

internal fun DeviceSessionTarget.address() = JSONObject()
    .put("gatewayId", gatewayId).put("sessionId", sessionId)

internal class DeviceDelegations(
    private val route: DeviceRoute,
    private val source: DeviceSessionTarget,
) {
    init { require(source.gatewayId.equals(route.gatewayId, true)) }

    fun refresh(onRow: (JSONObject) -> Unit): Set<String> {
        val path = MobileWireRoutes.delegations + "?gatewayId=" + source.gatewayId +
            "&sessionId=" + URLEncoder.encode(source.sessionId, "UTF-8")
        val result = route.get(path)
        val rows = result.getJSONArray("delegations")
        for (i in 0 until rows.length()) onRow(rows.getJSONObject(i))
        val peers = result.getJSONArray("peers")
        return (0 until peers.length()).mapTo(mutableSetOf()) { peers.getString(it) }
    }

    fun cancel(entry: DeviceDelivery, ledger: DeviceSendLedger): DeviceDelivery {
        require(entry.delegated && entry.source == source && entry.state == "staged")
        val response = route.post(MobileWireRoutes.delegations + "/" + entry.operationId + "/cancel", source.address())
        return ledger.acceptDelegation(entry, response.getJSONObject("delegation"))
    }

    fun submit(
        ledger: DeviceSendLedger,
        command: DeviceDelivery,
        draft: DeviceDraft,
        snapshot: DeviceSnapshot?,
        progress: (DeviceUploadProgress) -> Unit,
        checkBinding: () -> Unit,
    ): DeviceDelivery {
        require(command.delegated && command.source == source && command.target.gatewayId != source.gatewayId)
        val attachments = JSONArray()
        if (snapshot != null) {
            attachments.put(
                uploadDeviceFile(source, draft.name, draft.mime, snapshot, route.maxFileBytes, progress) { path, body ->
                    checkBinding()
                    route.post(path, body)
                },
            )
        }
        val request = source.address().put("target", command.target.address())
            .put("text", draft.text).put("operationId", command.operationId).put("attachmentIds", attachments)
        checkBinding()
        return ledger.submit(command) { route.post(MobileWireRoutes.delegations, request) }
    }
}
