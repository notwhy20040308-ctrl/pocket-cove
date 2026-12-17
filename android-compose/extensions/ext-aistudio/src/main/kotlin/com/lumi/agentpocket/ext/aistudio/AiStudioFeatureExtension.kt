package com.lumi.agentpocket.ext.aistudio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lumi.agentpocket.ui.contract.extension.ChatPlatformExtension
import com.lumi.agentpocket.ui.contract.extension.ExtensionHostServices
import com.lumi.agentpocket.ui.contract.extension.ExtensionMessagePresentation
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteModelSummary
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAction
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnPolicy
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnReceipt
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnRequest
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnTarget
import com.lumi.agentpocket.ui.contract.extension.ExtensionRoleIcon
import com.lumi.agentpocket.ui.contract.extension.PocketFeatureExtension
import com.lumi.agentpocket.ui.contract.extension.PocketFeatureRuntime
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.util.Locale

public final class AiStudioFeatureExtension : PocketFeatureExtension {
    override val id: String = EXTENSION_ID
    override val priority: Int = 30

    override fun createRuntime(host: ExtensionHostServices): PocketFeatureRuntime {
        val controller = AiStudioController(host)
        val platform = AiStudioChatPlatformExtension(controller)
        return AiStudioFeatureRuntime(
            controller = controller,
            chatPlatforms = listOf(platform),
            roleIcons = listOf(AiStudioRoleIcon),
        )
    }

    public companion object {
        public const val EXTENSION_ID: String = "ext_aistudio"
        public const val PLATFORM_ID: String = "aistudio"
    }
}

private class AiStudioFeatureRuntime(
    private val controller: AiStudioController,
    override val chatPlatforms: List<ChatPlatformExtension>,
    override val roleIcons: List<ExtensionRoleIcon>,
) : PocketFeatureRuntime {
    override fun onHostChanged(hostId: String) {
        controller.clearSessions()
    }
}

internal class AiStudioRemoteTurnPolicy(
    private val controller: AiStudioController,
) : ExtensionRemoteTurnPolicy {
    override val requiresLiveWriteTracking: Boolean = true
    override val requiresSendCapability: Boolean = true
    override val canReadReceipt: Boolean = true

    override fun extractTarget(
        messageId: String,
        role: String,
        text: String,
        raw: JSONObject?,
        meta: JSONObject?,
    ): ExtensionRemoteTurnTarget? = extractTarget(
        messageId = messageId,
        role = role,
        status = raw?.optString("status", "final") ?: "final",
        operationId = raw?.optString("operationId", "") ?: "",
        text = text,
        raw = raw,
        meta = meta,
    )

    override fun extractTarget(
        messageId: String,
        role: String,
        status: String,
        operationId: String,
        text: String,
        raw: JSONObject?,
        meta: JSONObject?,
    ): ExtensionRemoteTurnTarget? = AiStudioTurnSnapshot.fromFields(
        messageId = messageId,
        role = role,
        status = status,
        operationId = operationId,
        text = text,
        raw = raw,
        meta = meta,
    )

    override fun matchesTurn(
        target: ExtensionRemoteTurnTarget,
        turns: List<JSONObject>,
        action: ExtensionRemoteTurnAction?,
    ): Boolean {
        if (target !is AiStudioTurnSnapshot) return false
        return if (action == null) {
            target.matches(turns)
        } else {
            target.matches(turns, action.aiStudioAction())
        }
    }

    override fun sameWriteIdentity(
        previous: ExtensionRemoteTurnTarget,
        current: ExtensionRemoteTurnTarget,
    ): Boolean = previous is AiStudioTurnSnapshot &&
        current is AiStudioTurnSnapshot &&
        previous.sameWriteIdentity(current)

    override fun findUniqueRowIndex(
        target: ExtensionRemoteTurnTarget,
        turns: List<JSONObject>,
    ): Int = if (target is AiStudioTurnSnapshot) target.findUniqueRow(turns) else -1

    override fun sameOperationTarget(
        previous: ExtensionRemoteTurnTarget,
        current: ExtensionRemoteTurnTarget,
    ): Boolean = previous is AiStudioTurnSnapshot &&
        current is AiStudioTurnSnapshot &&
        previous.nativeIndex == current.nativeIndex

    override fun sameReceiptSource(
        previous: ExtensionRemoteTurnTarget,
        current: ExtensionRemoteTurnTarget,
        sameMessageId: Boolean,
    ): Boolean = previous is AiStudioTurnSnapshot &&
        current is AiStudioTurnSnapshot &&
        previous.role == current.role &&
        previous.nativeIndex == current.nativeIndex

    override fun submit(
        request: ExtensionRemoteTurnRequest,
        onFinished: (ExtensionRemoteTurnReceipt) -> Unit,
    ) {
        val target = request.target as? AiStudioTurnSnapshot
        if (target == null) {
            onFinished(ExtensionRemoteTurnReceipt.NotSent)
            return
        }
        val command = AiStudioTurnCommand(
            sessionId = request.sessionId,
            operationId = request.operationId,
            action = request.action.aiStudioAction(),
            target = target,
            text = request.text,
        )
        controller.performTurnAction(command, request.canWrite, onFinished)
    }

    override fun readReceipt(
        request: ExtensionRemoteTurnRequest,
        onFinished: (ExtensionRemoteTurnReceipt) -> Unit,
    ) {
        val target = request.target as? AiStudioTurnSnapshot
        if (target == null) {
            onFinished(ExtensionRemoteTurnReceipt(com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus.UNKNOWN))
            return
        }
        val command = AiStudioTurnCommand(
            sessionId = request.sessionId,
            operationId = request.operationId,
            action = request.action.aiStudioAction(),
            target = target,
            text = request.text,
        )
        controller.readTurnReceipt(command, onFinished)
    }
}

internal class AiStudioChatPlatformExtension(
    private val controller: AiStudioController,
) : ChatPlatformExtension {
    override val platformId: String = AiStudioFeatureExtension.PLATFORM_ID
    override val aliases: Set<String> = setOf("ai_studio", "ai-studio", "gemini")
    override val displayName: String = "AI Studio"
    override val displayNameRes: Int = R.string.aistudio_platform_name
    override val defaultAccentHex: String = "#3E689B"
    override val opensRemoteModelControls: Boolean = true
    override val remoteModelControlsLabelRes: Int = R.string.aistudio_controls_menu_label
    override val declaresGatewayTurnActions: Boolean = false
    override val showTelemetryTopStrip: Boolean = false
    override val allowsAttachments: Boolean = false
    override val companionBubbleStyle: Boolean = false
    override val hideBucketsTabWhenUnsupported: Boolean = true
    override val optimisticMessageIdSkipPrefix: String = "studio-"
    override val remoteTurnPolicy: ExtensionRemoteTurnPolicy = AiStudioRemoteTurnPolicy(controller)

    override fun matchesSession(agent: String?, sessionId: String?): Boolean {
        val cleanAgent = agent?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (cleanAgent == platformId || cleanAgent in aliases) return true
        val sid = sessionId?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return sid.startsWith("aistudio:") || sid.startsWith("ai-studio:")
    }

    override fun modelScopeHint(scope: String): String = "请在 AI Studio 网页端切换"

    override fun modelScopeHintRes(scope: String): Int = R.string.aistudio_scope_web

    override fun shouldShowTelemetryStrip(
        capabilities: Collection<String>?,
        hasModelSettings: Boolean,
        hasContextData: Boolean,
        hasModelId: Boolean,
        isFixture: Boolean,
    ): Boolean = isFixture || hasModelSettings || hasContextData

    override fun inspectMessage(
        role: String,
        raw: JSONObject?,
        meta: JSONObject?,
        isUser: Boolean,
    ): ExtensionMessagePresentation? {
        if (isUser) return null
        val parsed = parseTurnMeta(meta ?: raw?.optJSONObject("meta"))
        if (!parsed.hasThoughts && !parsed.thoughtsStreaming) return null
        return ExtensionMessagePresentation(
            thoughts = parsed.thoughts,
            thoughtsStreaming = parsed.thoughtsStreaming,
        )
    }

    override fun remoteModelSummary(sessionId: String): StateFlow<ExtensionRemoteModelSummary?> =
        controller.summaryState(sessionId)

    override fun refreshRemoteModelControls(sessionId: String) {
        controller.fetchStudioConfig(sessionId)
    }

    @Composable
    override fun RemoteModelControlsSheet(
        sessionId: String,
        onDismiss: () -> Unit,
        onOpenTagRules: (() -> Unit)?,
    ) {
        val uiState = controller.sessionState(sessionId).collectAsStateWithLifecycle().value
        LaunchedEffect(sessionId) {
            if (uiState.config == null && !uiState.loading) {
                controller.fetchStudioConfig(sessionId)
            }
        }
        AiStudioControlSheet(
            config = uiState.config,
            loading = uiState.loading,
            saving = uiState.saving,
            onRefresh = { controller.fetchStudioConfig(sessionId) },
            onSave = { before, after ->
                controller.patchStudioConfig(sessionId, before, after) { ok ->
                    if (ok) onDismiss()
                }
            },
            onOpenTagRules = onOpenTagRules,
            onDismiss = onDismiss,
        )
    }
}
