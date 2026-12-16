package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import org.json.JSONObject
import java.time.Instant
import java.util.Locale

internal enum class NetworkLinkState {
    REACHABLE,
    OFFLINE,
    UNKNOWN,
}

internal enum class NetworkRouteKind {
    DIRECT,
    RELAY,
    LOCAL,
    UNKNOWN,
}

internal enum class GatewayServiceState {
    ONLINE,
    OFFLINE,
    UNKNOWN,
}

internal enum class SshMaintenanceState {
    RUNNING,
    GRANTED,
    STOPPED,
    MISSING,
    PENDING,
    UNAVAILABLE,
    UNKNOWN,
    ;

    val isAvailable: Boolean
        get() = this == RUNNING || this == GRANTED
}

internal enum class MaintenanceBadgeTone {
    LIVE,
    WARN,
    DANGER,
    NEUTRAL,
}

internal sealed interface ObservationFreshness {
    data object NotObserved : ObservationFreshness
    data object JustNow : ObservationFreshness
    data class SecondsAgo(val seconds: Long) : ObservationFreshness
    data class MinutesAgo(val minutes: Long) : ObservationFreshness
    data class HoursAgo(val hours: Long) : ObservationFreshness
    data object Stale : ObservationFreshness
}

@Immutable
internal data class NetworkObservation(
    val state: NetworkLinkState = NetworkLinkState.UNKNOWN,
    val route: NetworkRouteKind = NetworkRouteKind.UNKNOWN,
    val rttMs: Long? = null,
    val address: String = "",
    val observedAtMs: Long = 0L,
)

@Immutable
internal data class GatewayObservation(
    val state: GatewayServiceState = GatewayServiceState.UNKNOWN,
    val version: String = "",
    val gatewayId: String = "",
    val observedAtMs: Long = 0L,
)

@Immutable
internal data class SshObservation(
    val state: SshMaintenanceState = SshMaintenanceState.UNKNOWN,
    val authorized: Boolean? = null,
    val observedAtMs: Long = 0L,
) {
    val available: Boolean
        get() = state.isAvailable
}

@Immutable
internal data class DeviceMaintenanceStatus(
    val network: NetworkObservation = NetworkObservation(),
    val gateway: GatewayObservation = GatewayObservation(),
    val ssh: SshObservation = SshObservation(),
    val observedAtMs: Long = 0L,
) {
    fun latestObservedAtMs(): Long = maxOf(
        observedAtMs,
        network.observedAtMs,
        gateway.observedAtMs,
        ssh.observedAtMs,
    )

    fun isDimensionStale(
        dimensionObservedAtMs: Long,
        nowMs: Long,
        staleThresholdMs: Long = MaintenanceStatusModel.DEFAULT_STALE_THRESHOLD_MS,
    ): Boolean {
        if (dimensionObservedAtMs <= 0L || nowMs <= 0L) return false
        return (nowMs - dimensionObservedAtMs) >= staleThresholdMs
    }

    fun isStale(
        nowMs: Long,
        staleThresholdMs: Long = MaintenanceStatusModel.DEFAULT_STALE_THRESHOLD_MS,
    ): Boolean {
        val latest = latestObservedAtMs()
        if (latest <= 0L || nowMs <= 0L) return false
        return (nowMs - latest) >= staleThresholdMs
    }

    fun canMaintainViaSsh(): Boolean =
        ssh.available && network.state != NetworkLinkState.OFFLINE

    fun canCollaborateViaGateway(): Boolean =
        gateway.state == GatewayServiceState.ONLINE

    fun sshAvailableWhileGatewayOffline(): Boolean =
        gateway.state == GatewayServiceState.OFFLINE && ssh.available
}

internal object MaintenanceStatusModel {
    const val DEFAULT_STALE_THRESHOLD_MS: Long = 5L * 60L * 1000L
    const val STORE_KEY_CACHED_STATUS: String = "maintenance_status_json"

    fun parseTimestampMs(raw: Any?): Long {
        when (raw) {
            is Number -> {
                val value = raw.toLong()
                return if (value > 0L) value else 0L
            }
            is String -> {
                val clean = raw.trim()
                if (clean.isEmpty()) return 0L
                clean.toLongOrNull()?.let { numeric ->
                    if (numeric > 0L) return numeric
                }
                return runCatching { Instant.parse(clean).toEpochMilli() }
                    .getOrDefault(0L)
                    .coerceAtLeast(0L)
            }
            else -> return 0L
        }
    }

    fun fromJsonString(raw: String?, fallbackNowMs: Long = 0L): DeviceMaintenanceStatus? {
        if (raw.isNullOrBlank()) return null
        return runCatching { fromJson(JSONObject(raw), fallbackNowMs) }.getOrNull()
    }

    /**
     * Parses the gateway's 3-dimension maintenance status payload while keeping
     * network, gateway, and SSH strictly independent (gateway offline never masks SSH).
     */
    fun fromJson(json: JSONObject?, fallbackNowMs: Long = 0L): DeviceMaintenanceStatus {
        if (json == null) return DeviceMaintenanceStatus(observedAtMs = fallbackNowMs.coerceAtLeast(0L))
        val topTs = readTimestamp(json, fallbackNowMs.coerceAtLeast(0L))

        val netJson = json.optJSONObject("network")
        val netState = parseNetworkState(netJson?.optString("state"))
        val netRoute = parseNetworkRoute(netJson?.optString("route"))
        val netRtt = if (netState == NetworkLinkState.REACHABLE) {
            readNonNegativeLong(netJson, "rttMs")
        } else {
            null
        }
        val netAddr = readCleanString(netJson, "address")
        val netTs = readTimestamp(netJson, topTs)

        val gwJson = json.optJSONObject("gateway")
        val gwState = parseGatewayState(gwJson?.optString("state"))
        val gwVersion = if (gwState == GatewayServiceState.ONLINE) readCleanString(gwJson, "version") else ""
        val gwId = readCleanString(gwJson, "gatewayId").lowercase(Locale.ROOT)
        val gwTs = readTimestamp(gwJson, topTs)

        val sshJson = json.optJSONObject("ssh")
        val sshState = parseSshState(sshJson?.optString("state"))
        val sshAuth = if (sshJson != null && sshJson.has("authorized") && !sshJson.isNull("authorized")) {
            sshJson.optBoolean("authorized")
        } else {
            when (sshState) {
                SshMaintenanceState.GRANTED -> true
                SshMaintenanceState.PENDING -> false
                else -> null
            }
        }
        val sshTs = readTimestamp(sshJson, topTs)

        val effectiveTopTs = maxOf(topTs, netTs, gwTs, sshTs)
        return DeviceMaintenanceStatus(
            network = NetworkObservation(
                state = netState,
                route = netRoute,
                rttMs = netRtt,
                address = netAddr,
                observedAtMs = netTs,
            ),
            gateway = GatewayObservation(
                state = gwState,
                version = gwVersion,
                gatewayId = gwId,
                observedAtMs = gwTs,
            ),
            ssh = SshObservation(
                state = sshState,
                authorized = sshAuth,
                observedAtMs = sshTs,
            ),
            observedAtMs = effectiveTopTs,
        )
    }

    /**
     * Derives device maintenance status from local HostEntry connectivity signals plus any
     * independent cached maintenance observation. Never conflates gateway offline with SSH
     * unavailable, and never infers SSH availability from gateway online state.
     */
    fun deriveFromHostEntry(
        entry: HostEntry,
        online: Boolean,
        rttMs: Long = entry.lastRttMs,
        channelHint: String = "",
        cached: DeviceMaintenanceStatus? = null,
        nowMs: Long = 0L,
    ): DeviceMaintenanceStatus {
        val liveTs = if (nowMs > 0L) nowMs else entry.lastConnectedAt.coerceAtLeast(0L)
        val routeFromChannel = routeFromChannelHint(channelHint)
        val effectiveRoute = if (routeFromChannel != NetworkRouteKind.UNKNOWN) {
            routeFromChannel
        } else {
            cached?.network?.route ?: NetworkRouteKind.UNKNOWN
        }
        val effectiveGatewayId = entry.gatewayId.trim().lowercase(Locale.ROOT)
            .ifEmpty { cached?.gateway?.gatewayId.orEmpty() }

        val gateway = when {
            online -> GatewayObservation(
                state = GatewayServiceState.ONLINE,
                version = cached?.gateway?.version.orEmpty(),
                gatewayId = effectiveGatewayId,
                observedAtMs = liveTs,
            )
            cached != null && cached.gateway.state == GatewayServiceState.OFFLINE -> cached.gateway.copy(
                gatewayId = effectiveGatewayId,
            )
            entry.lastConnectedAt > 0L || entry.gatewayId.isNotBlank() -> GatewayObservation(
                state = GatewayServiceState.OFFLINE,
                version = "",
                gatewayId = effectiveGatewayId,
                observedAtMs = maxOf(entry.lastConnectedAt, cached?.gateway?.observedAtMs ?: 0L),
            )
            else -> GatewayObservation(
                state = GatewayServiceState.UNKNOWN,
                version = "",
                gatewayId = effectiveGatewayId,
                observedAtMs = cached?.gateway?.observedAtMs ?: 0L,
            )
        }

        val network = when {
            online -> NetworkObservation(
                state = NetworkLinkState.REACHABLE,
                route = effectiveRoute,
                rttMs = rttMs.takeIf { it >= 0L } ?: cached?.network?.rttMs,
                address = cached?.network?.address.orEmpty(),
                observedAtMs = liveTs,
            )
            cached != null && cached.network.state != NetworkLinkState.UNKNOWN -> cached.network
            else -> NetworkObservation(
                state = NetworkLinkState.UNKNOWN,
                route = effectiveRoute,
                rttMs = null,
                address = cached?.network?.address.orEmpty(),
                observedAtMs = maxOf(entry.lastConnectedAt, cached?.network?.observedAtMs ?: 0L),
            )
        }

        // SSH is strictly independent of gateway reachability: never infer from `online`.
        val ssh = cached?.ssh ?: SshObservation(
            state = SshMaintenanceState.UNKNOWN,
            authorized = null,
            observedAtMs = 0L,
        )

        val topTs = maxOf(
            cached?.observedAtMs ?: 0L,
            network.observedAtMs,
            gateway.observedAtMs,
            ssh.observedAtMs,
        )
        return DeviceMaintenanceStatus(
            network = network,
            gateway = gateway,
            ssh = ssh,
            observedAtMs = topTs,
        )
    }

    fun mergeIndependent(
        base: DeviceMaintenanceStatus,
        network: NetworkObservation? = null,
        gateway: GatewayObservation? = null,
        ssh: SshObservation? = null,
    ): DeviceMaintenanceStatus {
        val nextNet = network ?: base.network
        val nextGw = gateway ?: base.gateway
        val nextSsh = ssh ?: base.ssh
        return DeviceMaintenanceStatus(
            network = nextNet,
            gateway = nextGw,
            ssh = nextSsh,
            observedAtMs = maxOf(base.observedAtMs, nextNet.observedAtMs, nextGw.observedAtMs, nextSsh.observedAtMs),
        )
    }

    fun badgeToneFor(state: NetworkLinkState): MaintenanceBadgeTone = when (state) {
        NetworkLinkState.REACHABLE -> MaintenanceBadgeTone.LIVE
        NetworkLinkState.OFFLINE -> MaintenanceBadgeTone.DANGER
        NetworkLinkState.UNKNOWN -> MaintenanceBadgeTone.NEUTRAL
    }

    fun badgeToneFor(state: GatewayServiceState): MaintenanceBadgeTone = when (state) {
        GatewayServiceState.ONLINE -> MaintenanceBadgeTone.LIVE
        GatewayServiceState.OFFLINE -> MaintenanceBadgeTone.DANGER
        GatewayServiceState.UNKNOWN -> MaintenanceBadgeTone.NEUTRAL
    }

    fun badgeToneFor(state: SshMaintenanceState): MaintenanceBadgeTone = when (state) {
        SshMaintenanceState.RUNNING,
        SshMaintenanceState.GRANTED,
        -> MaintenanceBadgeTone.LIVE
        SshMaintenanceState.PENDING -> MaintenanceBadgeTone.WARN
        SshMaintenanceState.STOPPED,
        SshMaintenanceState.MISSING,
        SshMaintenanceState.UNAVAILABLE,
        -> MaintenanceBadgeTone.DANGER
        SshMaintenanceState.UNKNOWN -> MaintenanceBadgeTone.NEUTRAL
    }

    fun freshnessBucket(
        observedAtMs: Long,
        nowMs: Long,
        staleThresholdMs: Long = DEFAULT_STALE_THRESHOLD_MS,
    ): ObservationFreshness {
        if (observedAtMs <= 0L) return ObservationFreshness.NotObserved
        if (nowMs <= 0L || nowMs <= observedAtMs) return ObservationFreshness.JustNow
        val ageMs = nowMs - observedAtMs
        if (ageMs >= staleThresholdMs) return ObservationFreshness.Stale
        val seconds = ageMs / 1_000L
        return when {
            seconds < 10L -> ObservationFreshness.JustNow
            seconds < 60L -> ObservationFreshness.SecondsAgo(seconds)
            seconds < 3600L -> ObservationFreshness.MinutesAgo(seconds / 60L)
            else -> ObservationFreshness.HoursAgo(seconds / 3600L)
        }
    }

    private fun readTimestamp(json: JSONObject?, fallbackMs: Long): Long {
        if (json == null) return fallbackMs
        if (json.has("observedAt") && !json.isNull("observedAt")) {
            val parsed = parseTimestampMs(json.opt("observedAt"))
            if (parsed > 0L) return parsed
        }
        if (json.has("observedAtMs") && !json.isNull("observedAtMs")) {
            val parsed = parseTimestampMs(json.opt("observedAtMs"))
            if (parsed > 0L) return parsed
        }
        return fallbackMs
    }

    private fun readCleanString(json: JSONObject?, key: String): String {
        if (json == null || !json.has(key) || json.isNull(key)) return ""
        return json.optString(key, "").trim()
    }

    private fun readNonNegativeLong(json: JSONObject?, key: String): Long? {
        if (json == null || !json.has(key) || json.isNull(key)) return null
        val raw = json.opt(key)
        return when (raw) {
            is Number -> {
                val value = raw.toLong()
                if (value >= 0L) value else null
            }
            else -> null
        }
    }

    private fun parseNetworkState(raw: String?): NetworkLinkState = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "reachable", "online", "direct", "relay" -> NetworkLinkState.REACHABLE
        "offline", "unreachable" -> NetworkLinkState.OFFLINE
        else -> NetworkLinkState.UNKNOWN
    }

    private fun parseNetworkRoute(raw: String?): NetworkRouteKind = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "direct", "tailscale", "lan" -> NetworkRouteKind.DIRECT
        "relay" -> NetworkRouteKind.RELAY
        "local", "loopback" -> NetworkRouteKind.LOCAL
        else -> NetworkRouteKind.UNKNOWN
    }

    private fun routeFromChannelHint(channel: String): NetworkRouteKind = when (channel.trim().lowercase(Locale.ROOT)) {
        "tailscale", "lan", "public", "direct" -> NetworkRouteKind.DIRECT
        "relay" -> NetworkRouteKind.RELAY
        "local", "loopback" -> NetworkRouteKind.LOCAL
        else -> NetworkRouteKind.UNKNOWN
    }

    private fun parseGatewayState(raw: String?): GatewayServiceState = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "online", "ready" -> GatewayServiceState.ONLINE
        "offline", "unreachable", "stopped" -> GatewayServiceState.OFFLINE
        else -> GatewayServiceState.UNKNOWN
    }

    private fun parseSshState(raw: String?): SshMaintenanceState = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "running" -> SshMaintenanceState.RUNNING
        "granted", "available", "configured" -> SshMaintenanceState.GRANTED
        "stopped" -> SshMaintenanceState.STOPPED
        "missing" -> SshMaintenanceState.MISSING
        "pending", "requested" -> SshMaintenanceState.PENDING
        "unavailable" -> SshMaintenanceState.UNAVAILABLE
        else -> SshMaintenanceState.UNKNOWN
    }
}

/**
 * Single-component dual-skin maintenance observation strip displaying three strictly
 * independent dimensions (Network / Gateway / SSH) plus observation freshness.
 * Uses exclusively [LocalUiSurfaceProvider] and [LocalUiSkinTokens] with zero skin branching.
 */
@Composable
internal fun MaintenanceStatusCard(
    status: DeviceMaintenanceStatus,
    nowMs: Long,
    modifier: Modifier = Modifier,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
) {
    val netTone = MaintenanceStatusModel.badgeToneFor(status.network.state)
    val gwTone = MaintenanceStatusModel.badgeToneFor(status.gateway.state)
    val sshTone = MaintenanceStatusModel.badgeToneFor(status.ssh.state)

    // Keep at most one tinted alert capsule in the 3-badge strip (color budget).
    val alertCount = listOf(netTone, gwTone, sshTone)
        .count { it == MaintenanceBadgeTone.DANGER || it == MaintenanceBadgeTone.WARN }
    val allowSingleAlertTint = alertCount == 1

    val netValue = buildNetworkValueText(status.network)
    val gwValue = buildGatewayValueText(status.gateway)
    val sshValue = buildSshValueText(status.ssh)
    val freshnessText = buildFreshnessText(status.latestObservedAtMs(), nowMs)
    val stale = status.isStale(nowMs)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MaintenanceDimensionPill(
                label = stringResource(R.string.maint_status_network_label),
                value = netValue,
                tone = netTone,
                tintBackground = allowSingleAlertTint && (netTone == MaintenanceBadgeTone.DANGER || netTone == MaintenanceBadgeTone.WARN),
                tokens = tokens,
                modifier = Modifier.weight(1f),
            )
            MaintenanceDimensionPill(
                label = stringResource(R.string.maint_status_gateway_label),
                value = gwValue,
                tone = gwTone,
                tintBackground = allowSingleAlertTint && (gwTone == MaintenanceBadgeTone.DANGER || gwTone == MaintenanceBadgeTone.WARN),
                tokens = tokens,
                modifier = Modifier.weight(1f),
            )
            MaintenanceDimensionPill(
                label = stringResource(R.string.maint_status_ssh_label),
                value = sshValue,
                tone = sshTone,
                tintBackground = allowSingleAlertTint && (sshTone == MaintenanceBadgeTone.DANGER || sshTone == MaintenanceBadgeTone.WARN),
                tokens = tokens,
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (status.sshAvailableWhileGatewayOffline()) {
                Text(
                    text = stringResource(R.string.maint_status_ssh_ready_offline_gw),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = tokens.colors.live,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Box(Modifier.weight(1f))
            }
            Text(
                text = freshnessText,
                fontSize = 10.5.sp,
                color = if (stale) tokens.colors.warn else tokens.colors.inkSecondary.copy(alpha = 0.85f),
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MaintenanceDimensionPill(
    label: String,
    value: String,
    tone: MaintenanceBadgeTone,
    tintBackground: Boolean,
    tokens: UiSkinTokens,
    modifier: Modifier = Modifier,
) {
    val provider = LocalUiSurfaceProvider.current
    val toneColor = resolveToneColor(tone, tokens)
    val valueColor = when (tone) {
        MaintenanceBadgeTone.DANGER -> tokens.colors.danger
        MaintenanceBadgeTone.WARN -> tokens.colors.warn
        MaintenanceBadgeTone.LIVE -> tokens.colors.inkPrimary
        MaintenanceBadgeTone.NEUTRAL -> tokens.colors.inkSecondary
    }
    Column(
        modifier = with(provider) {
            modifier
                .surfaceRole(
                    role = UiSurfaceRole.INSET,
                    tokens = tokens,
                    shape = tokens.shapes.input,
                    tint = if (tintBackground) toneColor else Color.Unspecified,
                    active = false,
                )
                .padding(horizontal = 8.dp, vertical = 5.dp)
        },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(toneColor),
            )
            Text(
                text = label,
                fontSize = 10.sp,
                color = tokens.colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = value,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun resolveToneColor(tone: MaintenanceBadgeTone, tokens: UiSkinTokens): Color = when (tone) {
    MaintenanceBadgeTone.LIVE -> tokens.colors.live
    MaintenanceBadgeTone.WARN -> tokens.colors.warn
    MaintenanceBadgeTone.DANGER -> tokens.colors.danger
    MaintenanceBadgeTone.NEUTRAL -> tokens.colors.inkSecondary.copy(alpha = 0.55f)
}

@Composable
private fun buildNetworkValueText(obs: NetworkObservation): String {
    if (obs.state == NetworkLinkState.OFFLINE) return stringResource(R.string.maint_status_net_offline)
    if (obs.state == NetworkLinkState.UNKNOWN) return stringResource(R.string.maint_status_net_unknown)
    val routeLabel = when (obs.route) {
        NetworkRouteKind.DIRECT -> stringResource(R.string.maint_status_net_direct)
        NetworkRouteKind.RELAY -> stringResource(R.string.maint_status_net_relay)
        NetworkRouteKind.LOCAL -> stringResource(R.string.maint_status_net_local)
        NetworkRouteKind.UNKNOWN -> stringResource(R.string.maint_status_net_reachable)
    }
    return obs.rttMs?.let { "$routeLabel · ${it}ms" } ?: routeLabel
}

@Composable
private fun buildGatewayValueText(obs: GatewayObservation): String = when (obs.state) {
    GatewayServiceState.ONLINE -> if (obs.version.isNotBlank()) "v${obs.version}" else stringResource(R.string.maint_status_gw_online)
    GatewayServiceState.OFFLINE -> stringResource(R.string.maint_status_gw_offline)
    GatewayServiceState.UNKNOWN -> stringResource(R.string.maint_status_gw_unknown)
}

@Composable
private fun buildSshValueText(obs: SshObservation): String = when (obs.state) {
    SshMaintenanceState.RUNNING -> stringResource(R.string.maint_status_ssh_running)
    SshMaintenanceState.GRANTED -> stringResource(R.string.maint_status_ssh_granted)
    SshMaintenanceState.STOPPED -> stringResource(R.string.maint_status_ssh_stopped)
    SshMaintenanceState.MISSING -> stringResource(R.string.maint_status_ssh_missing)
    SshMaintenanceState.PENDING -> stringResource(R.string.maint_status_ssh_pending)
    SshMaintenanceState.UNAVAILABLE -> stringResource(R.string.maint_status_ssh_unavailable)
    SshMaintenanceState.UNKNOWN -> stringResource(R.string.maint_status_ssh_unknown)
}

@Composable
private fun buildFreshnessText(observedAtMs: Long, nowMs: Long): String =
    when (val freshness = MaintenanceStatusModel.freshnessBucket(observedAtMs, nowMs)) {
        ObservationFreshness.NotObserved -> stringResource(R.string.maint_status_not_observed)
        ObservationFreshness.JustNow -> stringResource(R.string.maint_status_observed_just_now)
        is ObservationFreshness.SecondsAgo -> stringResource(R.string.maint_status_observed_seconds, freshness.seconds)
        is ObservationFreshness.MinutesAgo -> stringResource(R.string.maint_status_observed_minutes, freshness.minutes)
        is ObservationFreshness.HoursAgo -> stringResource(R.string.maint_status_observed_hours, freshness.hours)
        ObservationFreshness.Stale -> stringResource(R.string.maint_status_observed_stale)
    }
