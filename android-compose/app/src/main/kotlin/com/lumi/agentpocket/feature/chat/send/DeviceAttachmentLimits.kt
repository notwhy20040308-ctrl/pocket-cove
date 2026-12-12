package com.lumi.agentpocket

/** The limit comes from the verified endpoint, never from the currently visible PC. */
internal object DeviceAttachmentLimits {
    const val REGULAR = 20 * 1024 * 1024
    const val CHUNKED = 64 * 1024 * 1024

    fun peer(advertisedBytes: Long?): Int =
        advertisedBytes?.takeIf { it >= REGULAR }?.coerceAtMost(CHUNKED.toLong())?.toInt() ?: REGULAR
}
