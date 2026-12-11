package com.lumi.agentpocket

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.lumi.agentpocket.block.host.V3DivBlockHost
import com.lumi.agentpocket.material.engine.UiDesignTokensV3
import com.lumi.agentpocket.material.engine.UiMaterialParamsV3
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import java.net.URI
import java.net.URLDecoder

internal const val POCKET_DIV_SLOT_CHAT_COMPOSER_ABOVE = "chat_composer_above"
internal const val POCKET_DIV_SLOT_CHAT_INSPECTOR_EXTRA = "chat_inspector_extra"

/**
 * Projects any active [UiSkinTokens] (Liquid Glass, Paper Journal, Brushed Metal, or v3:*)
 * into the canonical [UiDesignTokensV3] token table so zero-OTA DivKit extension blocks work
 * identically across every skin family.
 */
internal fun UiSkinTokens.toDesignTokensV3(): UiDesignTokensV3 = UiDesignTokensV3(
    canvasBg = colors.canvasBg,
    surfaceBg = colors.cardBg,
    insetBg = colors.insetBg,
    inkPrimary = colors.inkPrimary,
    inkSecondary = colors.inkSecondary,
    accent = colors.accent,
    divider = colors.divider,
    scrim = colors.scrim,
    cornerRadiusDp = if (skinId.contains("paper", ignoreCase = true)) 8f else 18f,
    material = UiMaterialParamsV3.DEFAULT,
)

internal fun buildChatDivVariables(
    sessionId: String,
    platform: String,
    chatStatus: String,
    sessionWritable: Boolean,
    backgroundActive: Boolean,
    backgroundTaskCount: Int,
    backgroundHeadline: String,
    subagentActive: Int,
    subagentTotal: Int,
    tokens: UiSkinTokens,
): Map<String, Any> = linkedMapOf(
    "session_id" to sessionId,
    "session_platform" to platform,
    "session_status" to chatStatus,
    "session_writable" to sessionWritable,
    "background_active" to backgroundActive,
    "background_task_count" to backgroundTaskCount.coerceAtLeast(0).toLong(),
    "background_headline" to backgroundHeadline,
    "subagent_active" to subagentActive.coerceAtLeast(0).toLong(),
    "subagent_total" to subagentTotal.coerceAtLeast(0).toLong(),
    "skin_id" to tokens.skinId,
    "palette" to tokens.palette,
    "night_mode" to tokens.night,
)

/**
 * Explicit allow-listed native action router for gateway-pushed DivKit blocks.
 * Unknown schemes/paths are rejected safely without executing arbitrary intents or shell commands.
 */
internal fun dispatchPocketDivAction(
    uri: Uri,
    onOpenProgress: (() -> Unit)? = null,
    onOpenSubagents: (() -> Unit)? = null,
    onOpenSessionInfo: (() -> Unit)? = null,
    onRefreshStatus: (() -> Unit)? = null,
    onToast: ((String) -> Unit)? = null,
): Boolean = dispatchPocketDivAction(
    rawUri = uri.toString(),
    onOpenProgress = onOpenProgress,
    onOpenSubagents = onOpenSubagents,
    onOpenSessionInfo = onOpenSessionInfo,
    onRefreshStatus = onRefreshStatus,
    onToast = onToast,
)

internal fun dispatchPocketDivAction(
    rawUri: String,
    onOpenProgress: (() -> Unit)? = null,
    onOpenSubagents: (() -> Unit)? = null,
    onOpenSessionInfo: (() -> Unit)? = null,
    onRefreshStatus: (() -> Unit)? = null,
    onToast: ((String) -> Unit)? = null,
): Boolean {
    val parsed = runCatching { URI(rawUri.trim()) }.getOrNull() ?: return false
    if (!parsed.scheme.equals("pocket", ignoreCase = true)) return false
    if (!parsed.host.equals("action", ignoreCase = true)) return false
    val actionPath = parsed.path.orEmpty().trim('/').lowercase()
    return when (actionPath) {
        "open-progress" -> {
            onOpenProgress?.invoke() ?: return false
            true
        }
        "open-subagents" -> {
            onOpenSubagents?.invoke() ?: return false
            true
        }
        "open-session-info" -> {
            onOpenSessionInfo?.invoke() ?: return false
            true
        }
        "refresh-status" -> {
            onRefreshStatus?.invoke() ?: return false
            true
        }
        "toast" -> {
            val msg = parsed.rawQuery
                ?.split('&')
                ?.firstOrNull { it.startsWith("msg=") }
                ?.substringAfter("msg=")
                ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                ?.trim()
                .orEmpty()
            if (msg.isEmpty() || onToast == null) return false
            onToast(msg.take(120))
            true
        }
        else -> false
    }
}

@Composable
internal fun PocketChatDivSlot(
    slotId: String,
    sessionId: String,
    platform: String,
    chatStatus: String,
    sessionWritable: Boolean,
    backgroundActive: Boolean,
    backgroundTaskCount: Int,
    runProgress: RunProgressModels.RunProgressSnapshot?,
    subagents: SubagentCounts,
    tokens: UiSkinTokens,
    onOpenProgress: () -> Unit,
    onOpenSubagents: () -> Unit,
    onOpenSessionInfo: () -> Unit,
    onRefreshStatus: () -> Unit,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val block = LocalV3DynamicCatalog.current.blockForSlot(slotId) ?: return
    val resolvedBgCount = maxOf(backgroundTaskCount, runProgress?.backgroundTaskCount ?: 0)
    val resolvedBgActive = backgroundActive || resolvedBgCount > 0
    val resolvedBgHeadline = runProgress?.headline?.takeIf { it.isNotBlank() }
        ?: if (resolvedBgCount > 0) "后台 $resolvedBgCount 个任务进行中" else if (resolvedBgActive) "后台任务进行中" else ""
    val v3Tokens = remember(tokens) { tokens.toDesignTokensV3() }
    val extraVars = remember(
        sessionId,
        platform,
        chatStatus,
        sessionWritable,
        resolvedBgActive,
        resolvedBgCount,
        resolvedBgHeadline,
        subagents,
        tokens.skinId,
        tokens.palette,
        tokens.night,
    ) {
        buildChatDivVariables(
            sessionId = sessionId,
            platform = platform,
            chatStatus = chatStatus,
            sessionWritable = sessionWritable,
            backgroundActive = resolvedBgActive,
            backgroundTaskCount = resolvedBgCount,
            backgroundHeadline = resolvedBgHeadline,
            subagentActive = subagents.active,
            subagentTotal = subagents.total,
            tokens = tokens,
        )
    }
    V3DivBlockHost(
        block = block,
        tokens = v3Tokens,
        extraVariables = extraVars,
        onAction = { uri ->
            dispatchPocketDivAction(
                uri = uri,
                onOpenProgress = onOpenProgress,
                onOpenSubagents = onOpenSubagents,
                onOpenSessionInfo = onOpenSessionInfo,
                onRefreshStatus = onRefreshStatus,
                onToast = onToast,
            )
        },
        modifier = modifier,
    )
}

@Composable
internal fun PocketInspectorDivSlot(
    slotId: String,
    sessionId: String,
    platform: String,
    chatStatus: String,
    runProgress: RunProgressModels.RunProgressSnapshot?,
    tokens: UiSkinTokens,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val block = LocalV3DynamicCatalog.current.blockForSlot(slotId) ?: return
    val bgCount = runProgress?.backgroundTaskCount ?: 0
    val bgActive = bgCount > 0 || RunProgressModels.hasActiveBackgroundTasks(runProgress)
    val bgHeadline = runProgress?.headline?.takeIf { it.isNotBlank() }
        ?: if (bgCount > 0) "后台 $bgCount 个任务进行中" else ""
    val v3Tokens = remember(tokens) { tokens.toDesignTokensV3() }
    val extraVars = remember(
        sessionId,
        platform,
        chatStatus,
        bgActive,
        bgCount,
        bgHeadline,
        tokens.skinId,
        tokens.palette,
        tokens.night,
    ) {
        buildChatDivVariables(
            sessionId = sessionId,
            platform = platform,
            chatStatus = chatStatus,
            sessionWritable = true,
            backgroundActive = bgActive,
            backgroundTaskCount = bgCount,
            backgroundHeadline = bgHeadline,
            subagentActive = runProgress?.subagents?.count {
                it.status.lowercase() in setOf("running", "active", "in_progress", "working")
            } ?: 0,
            subagentTotal = runProgress?.subagents?.size ?: 0,
            tokens = tokens,
        )
    }
    V3DivBlockHost(
        block = block,
        tokens = v3Tokens,
        extraVariables = extraVars,
        onAction = { uri -> dispatchPocketDivAction(uri = uri, onToast = onToast) },
        modifier = modifier,
    )
}
