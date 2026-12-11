package com.lumi.agentpocket.ui.contract.extension

import android.content.Context
import androidx.compose.runtime.Composable

/**
 * Frozen B0 extension point for platform-specific live run-progress payloads rendered
 * inside inline chat strips and detail sheets without coupling `:app` to private schemas.
 */
public interface RunProgressExtension {
    public val extensionKey: String

    public fun matches(
        platform: String,
        extensions: Map<String, Map<String, Any?>>,
    ): Boolean = extensionKey in extensions

    public fun hasContent(payload: Map<String, Any?>): Boolean = payload.isNotEmpty()

    public fun resolveCompactHeadline(payload: Map<String, Any?>): String? = null

    public fun formatArchivedTrace(
        payload: Map<String, Any?>,
        context: Context? = null,
    ): String? = null

    public fun needsLiveCountdownTicker(
        payload: Map<String, Any?>,
        nowMs: Long,
    ): Boolean = false

    @Composable
    public fun InlineBlock(
        payload: Map<String, Any?>,
        nowMs: Long,
        onClick: () -> Unit,
    )

    @Composable
    public fun DetailBlock(
        payload: Map<String, Any?>,
        nowMs: Long,
    )
}
