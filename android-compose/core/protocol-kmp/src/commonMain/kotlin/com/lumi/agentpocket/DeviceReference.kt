package com.lumi.agentpocket

/** Qualified reference used in Markdown and navigation. Bare references retain their origin. */
object DeviceReference {
    private val uuid = Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    private val session = Regex("([a-zA-Z][a-zA-Z0-9_-]{0,31}):([A-Za-z0-9_-][A-Za-z0-9_.-]{0,159})")
    private val code = Regex("[a-zA-Z0-9]{1,6}")

    fun shortCode(input: String): String? = input.trim().takeIf(code::matches)?.uppercase()

    fun parse(key: String): DeviceSessionTarget? {
        if (!key.startsWith("gateway/")) return null
        val rest = key.removePrefix("gateway/")
        val id = rest.substringBefore('/')
        if (!uuid.matches(id)) return null
        val (platform, native) = session.matchEntire(rest.substringAfter('/', ""))?.destructured ?: return null
        if (".." in native) return null
        val normalized = if (uuid.matches(native)) native.lowercase() else native
        return DeviceSessionTarget(id, platform.lowercase() + ":" + normalized)
    }

    fun key(target: DeviceSessionTarget): String {
        val value = "gateway/" + target.gatewayId + "/" + target.sessionId
        require(parse(value) != null)
        return value
    }

    fun href(target: DeviceSessionTarget): String = "conversation://" + key(target)
}
