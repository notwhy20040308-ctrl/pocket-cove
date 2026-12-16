package com.lumi.agentpocket

import android.content.Context
import org.json.JSONObject
import java.util.Locale

internal fun parseArchivedSessionsResponse(
    body: JSONObject,
    host: ArchivedHostDescriptor,
    store: PocketStore?,
    multiHostMode: Boolean,
    identityMissingMessage: String = "设备标识未就绪，请重新连接该电脑",
    identityMismatchMessage: String = "无法确认该会话所属电脑，已阻止跨设备操作",
    partialPlatformsPrefix: (String) -> String = { missing -> "部分平台暂不可用：$missing" },
): ArchivedHostFetchResult {
    val responseGatewayId = body.optString("gatewayId", "").trim()
    val expectedGatewayId = host.gatewayId.trim()

    if (multiHostMode) {
        if (expectedGatewayId.isEmpty()) {
            return ArchivedHostFetchResult(host = host, errorMessage = identityMissingMessage)
        }
        if (responseGatewayId.isNotEmpty() && !responseGatewayId.equals(expectedGatewayId, ignoreCase = true)) {
            return ArchivedHostFetchResult(host = host, errorMessage = identityMismatchMessage)
        }
    }

    val effectiveGatewayId = responseGatewayId
        .ifEmpty { expectedGatewayId }
        .ifEmpty { if (!multiHostMode) "local:${host.hostId.lowercase(Locale.ROOT)}" else "" }

    if (effectiveGatewayId.isEmpty()) {
        return ArchivedHostFetchResult(host = host, errorMessage = identityMissingMessage)
    }

    val missingPlatforms = buildList {
        val arr = body.optJSONArray("missingPlatforms")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val p = arr.optString(i, "").trim()
                if (p.isNotEmpty()) add(p)
            }
        }
    }

    val rawSessions = body.optJSONArray("sessions")
    val entries = LinkedHashMap<DeviceSessionTarget, ArchivedSessionEntry>()
    if (rawSessions != null) {
        for (i in 0 until rawSessions.length()) {
            val row = rawSessions.optJSONObject(i) ?: continue
            val item = PocketModels.parseSession(row, store)
            if (!item.archived) {
                item.archived = true
            }
            val target = runCatching { DeviceSessionTarget(effectiveGatewayId, item.id) }.getOrNull()
                ?: continue
            entries[target] = ArchivedSessionEntry(
                target = target,
                hostId = host.hostId,
                deviceBadge = host.deviceBadge,
                deviceName = host.deviceName,
                isActiveHost = host.isActiveHost,
                item = item,
            )
        }
    }

    val hasMore = body.optBoolean("hasMore", false)
    val errorMessage = if (missingPlatforms.isNotEmpty()) {
        partialPlatformsPrefix(missingPlatforms.joinToString("、"))
    } else {
        null
    }

    return ArchivedHostFetchResult(
        host = host.copy(gatewayId = effectiveGatewayId),
        entries = entries.values.toList(),
        hasMore = hasMore,
        errorMessage = errorMessage,
        missingPlatforms = missingPlatforms,
    )
}

internal fun verifyUnarchiveReceipt(
    receipt: JSONObject,
    expectedGatewayId: String,
    expectedSessionId: String,
    unconfirmedMessage: String = "网关未确认取消归档，请稍后重试",
    mismatchMessage: String = "无法确认该会话所属电脑，已阻止跨设备操作",
) {
    if (!receipt.optBoolean("ok", true) || receipt.optBoolean("archived", true)) {
        throw IllegalStateException(unconfirmedMessage)
    }
    val receivedGatewayId = receipt.optString("gatewayId", "").trim()
    val expectedClean = expectedGatewayId.trim()
    if (expectedClean.isNotEmpty() &&
        receivedGatewayId.isNotEmpty() &&
        !receivedGatewayId.equals(expectedClean, ignoreCase = true)
    ) {
        throw IllegalStateException(mismatchMessage)
    }
    val receivedSessionId = receipt.optString("sessionId", "").trim()
    if (receivedSessionId.isNotEmpty() && receivedSessionId != expectedSessionId) {
        throw IllegalStateException(mismatchMessage)
    }
}

internal class PocketArchivedSessionsGateway(
    context: Context,
    private val hostPool: HostSessionPoolViewModel,
) : ArchivedSessionsGateway {
    private val appContext = context.applicationContext

    override fun listHosts(): List<ArchivedHostDescriptor> =
        hostPool.hosts.index().toArchivedHostDescriptors()

    override suspend fun fetchArchived(
        host: ArchivedHostDescriptor,
        query: String,
        limit: Int,
    ): ArchivedHostFetchResult {
        val index = hostPool.hosts.index()
        val multiHostMode = index.hosts.size > 1
        val currentEntry = index.hosts.firstOrNull { it.hostId == host.hostId }
            ?: return ArchivedHostFetchResult(
                host = host,
                errorMessage = appContext.localizedString(R.string.home_archived_err_device_mismatch),
            )
        val cleanGatewayId = currentEntry.gatewayId.trim()

        if (multiHostMode) {
            if (cleanGatewayId.isEmpty()) {
                return ArchivedHostFetchResult(
                    host = host,
                    errorMessage = appContext.localizedString(R.string.home_archived_err_identity_missing),
                )
            }
            val matchingCount = index.hosts.count {
                it.gatewayId.trim().equals(cleanGatewayId, ignoreCase = true)
            }
            if (matchingCount != 1) {
                return ArchivedHostFetchResult(
                    host = host,
                    errorMessage = appContext.localizedString(R.string.home_archived_err_identity_duplicate),
                )
            }
        }

        val trimmedQuery = query.trim()
        val path = MobileWireRoutes.sessions(
            agent = "all",
            limit = limit,
            offset = 0,
            query = trimmedQuery,
            scope = if (trimmedQuery.isNotEmpty()) "directory" else "",
            archivedOnly = true,
        )

        return try {
            PocketStore(appContext, currentEntry.hostId).use { store ->
                val body = if (cleanGatewayId.isNotEmpty()) {
                    DeviceRoute(appContext, store, cleanGatewayId).get(path)
                } else {
                    PocketHttp.request(appContext, store, "GET", path, null)
                }
                val observedGw = body.optString("gatewayId", "").trim()
                if (cleanGatewayId.isEmpty() && observedGw.isNotEmpty()) {
                    hostPool.syncActiveHostSummary(
                        hostId = currentEntry.hostId,
                        online = true,
                        rttMs = currentEntry.lastRttMs,
                        runningCount = currentEntry.runningCount,
                        pendingCount = currentEntry.pendingCount,
                        gatewayId = observedGw,
                    )
                }
                parseArchivedSessionsResponse(
                    body = body,
                    host = host.copy(gatewayId = cleanGatewayId.ifEmpty { observedGw }),
                    store = store,
                    multiHostMode = multiHostMode,
                    identityMissingMessage = appContext.localizedString(R.string.home_archived_err_identity_missing),
                    identityMismatchMessage = appContext.localizedString(R.string.home_archived_err_device_mismatch),
                    partialPlatformsPrefix = { missing ->
                        appContext.localizedString(R.string.home_archived_err_partial_platforms, missing)
                    },
                )
            }
        } catch (_: DestinationRefused) {
            ArchivedHostFetchResult(
                host = host,
                errorMessage = appContext.localizedString(R.string.home_archived_err_device_mismatch),
            )
        } catch (_: DestinationUnavailable) {
            ArchivedHostFetchResult(
                host = host,
                errorMessage = appContext.localizedString(R.string.home_archived_err_device_unreachable),
            )
        } catch (e: Exception) {
            ArchivedHostFetchResult(
                host = host,
                errorMessage = e.message?.takeIf { it.isNotBlank() }
                    ?: appContext.localizedString(R.string.home_archived_err_device_unreachable),
            )
        }
    }

    override suspend fun unarchive(
        entry: ArchivedSessionEntry,
        operationId: String,
    ) {
        val index = hostPool.hosts.index()
        val owner = resolveArchivedSessionOwner(index, entry)
            ?: throw IllegalStateException(appContext.localizedString(R.string.home_archived_err_device_mismatch))

        val ownerGatewayId = owner.gatewayId.trim()
        if (ownerGatewayId.isNotEmpty() && !ownerGatewayId.equals(entry.target.gatewayId, ignoreCase = true)) {
            throw IllegalStateException(appContext.localizedString(R.string.home_archived_err_device_mismatch))
        }

        val path = MobileWireRoutes.sessionUnarchivePath(entry.target.sessionId)
        val payload = JSONObject().put("operationId", operationId)
        val receipt = try {
            PocketStore(appContext, owner.hostId).use { store ->
                if (ownerGatewayId.isNotEmpty()) {
                    DeviceRoute(appContext, store, ownerGatewayId).post(path, payload)
                } else {
                    PocketHttp.request(appContext, store, "POST", path, payload)
                }
            }
        } catch (_: DestinationRefused) {
            throw IllegalStateException(appContext.localizedString(R.string.home_archived_err_device_mismatch))
        } catch (_: DestinationUnavailable) {
            throw IllegalStateException(appContext.localizedString(R.string.home_archived_err_device_unreachable))
        }

        verifyUnarchiveReceipt(
            receipt = receipt,
            expectedGatewayId = ownerGatewayId,
            expectedSessionId = entry.target.sessionId,
            unconfirmedMessage = appContext.localizedString(R.string.home_archived_err_unconfirmed),
            mismatchMessage = appContext.localizedString(R.string.home_archived_err_device_mismatch),
        )
    }
}

internal class OfflineDemoArchivedGateway(
    private val context: Context? = null,
    private val isZhOverride: Boolean? = null,
    private val store: OfflineDemoArchivedSessionStore = OfflineDemoArchivedSessionStore.shared,
) : ArchivedSessionsGateway {

    private fun resolveHosts(): List<ArchivedHostDescriptor> = when {
        isZhOverride != null -> OfflineDemoPackRepository.archivedHosts(isZhOverride)
        context != null -> OfflineDemoPackRepository.archivedHosts(context)
        else -> OfflineDemoPackRepository.archivedHosts(isZh = false)
    }

    private fun resolveEntries(): List<ArchivedSessionEntry> = when {
        isZhOverride != null -> OfflineDemoPackRepository.archivedSessions(isZhOverride)
        context != null -> OfflineDemoPackRepository.archivedSessions(context)
        else -> OfflineDemoPackRepository.archivedSessions(isZh = false)
    }

    override fun listHosts(): List<ArchivedHostDescriptor> = resolveHosts()

    override suspend fun fetchArchived(
        host: ArchivedHostDescriptor,
        query: String,
        limit: Int,
    ): ArchivedHostFetchResult {
        val trimmed = query.trim()
        val tokens = if (trimmed.isEmpty()) {
            emptyList()
        } else {
            trimmed.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        }
        val filtered = resolveEntries()
            .asSequence()
            .filter { it.hostId == host.hostId && !store.isRestored(it.item.id) }
            .filter { entry ->
                if (tokens.isEmpty()) {
                    true
                } else {
                    val haystack = buildString {
                        append(entry.projection.displayTitle.lowercase(Locale.ROOT)).append(' ')
                        append(entry.projection.preview.lowercase(Locale.ROOT)).append(' ')
                        append(entry.projection.projectName.lowercase(Locale.ROOT)).append(' ')
                        append(entry.projection.agent.lowercase(Locale.ROOT)).append(' ')
                        append(entry.deviceName.lowercase(Locale.ROOT)).append(' ')
                        append(entry.deviceBadge.lowercase(Locale.ROOT)).append(' ')
                        append(entry.item.id.lowercase(Locale.ROOT)).append(' ')
                        append(entry.target.sessionId.lowercase(Locale.ROOT))
                    }
                    tokens.all { it in haystack }
                }
            }
            .take(limit.coerceAtLeast(1))
            .toList()
        return ArchivedHostFetchResult(
            host = host,
            entries = filtered,
            hasMore = false,
        )
    }

    override suspend fun unarchive(entry: ArchivedSessionEntry, operationId: String) {
        store.markRestored(entry)
    }
}
