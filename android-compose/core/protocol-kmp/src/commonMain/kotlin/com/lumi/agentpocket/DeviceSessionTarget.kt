package com.lumi.agentpocket

class DeviceSessionTarget(gatewayId: String, val sessionId: String) {
    val gatewayId = gatewayId.trim().lowercase()

    init {
        require(this.gatewayId.isNotEmpty() && sessionKey.matches(sessionId))
    }

    fun resolveHost(gatewayIds: Map<String, String>): String? =
        gatewayIds.entries.singleOrNull { it.value.equals(gatewayId, ignoreCase = true) }?.key

    override fun equals(other: Any?): Boolean =
        other is DeviceSessionTarget && gatewayId == other.gatewayId && sessionId == other.sessionId

    override fun hashCode(): Int = 31 * gatewayId.hashCode() + sessionId.hashCode()

    private companion object {
        val sessionKey = Regex("[a-z][a-z0-9_-]{0,31}:[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}")
    }
}
