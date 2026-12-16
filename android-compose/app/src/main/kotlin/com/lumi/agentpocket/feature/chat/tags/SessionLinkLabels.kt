package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/** The origin is the pane that rendered the message, not necessarily the foreground PC. */
internal class SessionLinkLabels(private val index: HostIndex, private val origin: String) {
    private fun owner(target: DeviceSessionTarget) =
        index.hosts.singleOrNull { it.gatewayId.equals(target.gatewayId, ignoreCase = true) }

    fun title(key: String): String? {
        val target = DeviceReference.parse(key) ?: return SessionTitleRegistry.lookup(origin, key)
        val host = owner(target) ?: return null
        return SessionTitleRegistry.lookup(host.hostId, target.sessionId)
    }

    fun display(key: String, label: String): String {
        val target = DeviceReference.parse(key) ?: return label
        val host = owner(target) ?: return "PC ? · $label"
        if (host.hostId == origin) return label
        val name = host.alias.ifBlank { host.displayShortBadge() }
        val prefix = if (index.hosts.any { it.hostId != host.hostId && it.alias.ifBlank { it.displayShortBadge() }.equals(name, true) }) {
            "$name #${host.slotNumber}"
        } else name
        return if (label.startsWith("$prefix · ")) label else "$prefix · $label"
    }
}

@Composable
internal fun rememberSessionLinkLabels(): SessionLinkLabels {
    val index = LocalHostHubController.current.index
    val origin = LocalToolChatResources.current?.attachmentHostId ?: index.active
    return remember(index, origin) { SessionLinkLabels(index, origin) }
}
