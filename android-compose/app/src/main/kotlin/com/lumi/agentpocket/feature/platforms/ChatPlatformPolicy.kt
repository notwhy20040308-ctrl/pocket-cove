package com.lumi.agentpocket

import com.lumi.agentpocket.ui.contract.extension.ChatPlatformExtension
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAction
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAdmission
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnPolicy
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnReceipt
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnRequest
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnTarget
import org.json.JSONObject
import java.util.Locale
import java.util.WeakHashMap

internal enum class RemoteTurnAction(val label: Int) {
    RERUN(R.string.chat_turn_action_rerun),
    EDIT(R.string.chat_turn_action_edit_inplace),
    DELETE(R.string.chat_turn_action_delete),
}

/** An immutable target bound by the platform to its own message identity and authorization. */
internal interface RemoteTurnTarget {
    val supported: Set<RemoteTurnAction>
    val authorized: Set<RemoteTurnAction>
}

internal data class RemoteTurnRequest(
    val sessionId: String,
    val operationId: String,
    val action: RemoteTurnAction,
    val target: RemoteTurnTarget,
    val text: String?,
    val authorization: RemoteTurnWriteAuthorization? = null,
)

internal enum class RemoteTurnStatus { ACCEPTED, QUEUED, APPLIED, COMPLETED, FAILED, UNKNOWN, BLOCKED, MISSING }

internal enum class RemoteTurnAdmission { UNCONFIRMED, NOT_FORWARDED, REGISTERED }

internal data class RemoteTurnReceipt(
    val status: RemoteTurnStatus,
    val retrySameRequest: Boolean,
    val failureLabel: Int?,
    val admission: RemoteTurnAdmission,
) {
    constructor(status: RemoteTurnStatus, retrySameRequest: Boolean, failureLabel: Int?) :
        this(status, retrySameRequest, failureLabel, RemoteTurnAdmission.UNCONFIRMED)
    constructor(status: RemoteTurnStatus, retrySameRequest: Boolean = false) : this(status, retrySameRequest, null)

    companion object {
        val notSent = RemoteTurnReceipt(RemoteTurnStatus.BLOCKED, false, null, RemoteTurnAdmission.NOT_FORWARDED)
    }
}

internal interface RemoteTurnPolicy {
    val requiresLiveWriteTracking: Boolean get() = false
    val requiresSendCapability: Boolean get() = false

    fun target(node: PocketModels.TurnNode): RemoteTurnTarget?
    fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData): Boolean
    fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData, action: RemoteTurnAction): Boolean =
        matches(target, history)

    fun sameWriteIdentity(previous: RemoteTurnTarget, current: RemoteTurnTarget): Boolean = previous == current

    fun findUniqueRowIndex(target: RemoteTurnTarget, history: PocketModels.ConversationMapData): Int = -1

    /** Match a pending write scope across message ID, content, and authorization refreshes. */
    fun sameOperationTarget(previous: RemoteTurnTarget, current: RemoteTurnTarget): Boolean = previous == current

    /** Identify the original source even when its displayed ID or permissions have refreshed. */
    fun sameReceiptSource(previous: RemoteTurnTarget, current: RemoteTurnTarget, sameMessageId: Boolean): Boolean =
        sameMessageId || sameOperationTarget(previous, current)

    /** Finish once on the UI thread. Transport retries receive the original request and operation ID. */
    fun submit(
        inspect: ChatInspectActions,
        request: RemoteTurnRequest,
        finished: (RemoteTurnReceipt) -> Unit,
    )

    val canReadReceipt: Boolean get() = false
    fun readReceipt(inspect: ChatInspectActions, request: RemoteTurnRequest, finished: (RemoteTurnReceipt) -> Unit) {
        finished(RemoteTurnReceipt(RemoteTurnStatus.UNKNOWN))
    }
}

internal data class ChatPlatformPolicy(
    val opensRemoteModelControls: Boolean = false,
    val permissions: ComposerPermissionPlatform? = null,
    val remoteTurns: RemoteTurnPolicy? = null,
    val renderer: PlatformRenderer = GenericFallbackRenderer,
    val declaresGatewayTurnActions: Boolean = false,
) {
    fun hasGatewayTurnActions(capabilities: Collection<String>): Boolean =
        remoteTurns == null && "turnActions" in capabilities

    fun gatewayTurnActionMenuSupport(capabilities: Collection<String>): GatewayTurnActionMenuSupport = when {
        remoteTurns != null -> GatewayTurnActionMenuSupport.SPECIALIZED
        declaresGatewayTurnActions || hasGatewayTurnActions(capabilities) -> GatewayTurnActionMenuSupport.DECLARED
        else -> GatewayTurnActionMenuSupport.UNDECLARED
    }
}

internal enum class GatewayTurnActionMenuSupport {
    SPECIALIZED, DECLARED, UNDECLARED;

    fun hasActionContext(hasObservedActions: Boolean): Boolean =
        this == DECLARED || (this == UNDECLARED && hasObservedActions)
}

/** Native platform capabilities. Optional extensions are bridged via [PocketExtensionRegistry]. */
internal class ChatPlatformRegistry(
    private val platforms: Map<String, ChatPlatformPolicy>,
    private val resolveExtensions: Boolean = false,
) {
    private val extensionPolicyCache = WeakHashMap<ChatPlatformExtension, ChatPlatformPolicy>()

    fun resolve(agent: String?): ChatPlatformPolicy {
        val key = agent?.trim()?.lowercase(Locale.ROOT).orEmpty()
        platforms[key]?.let { return it }
        if (resolveExtensions && key.isNotEmpty()) {
            val ext = PocketExtensionRegistry.resolveChatPlatform(agent = key)
            if (ext != null) return policyForExtension(ext)
        }
        return ChatPlatformPolicy()
    }

    private fun policyForExtension(ext: ChatPlatformExtension): ChatPlatformPolicy =
        synchronized(extensionPolicyCache) {
            extensionPolicyCache.getOrPut(ext) {
                ChatPlatformPolicy(
                    opensRemoteModelControls = ext.opensRemoteModelControls,
                    remoteTurns = ext.remoteTurnPolicy?.let { ExtensionRemoteTurnPolicyAdapter(it, this) },
                    renderer = ExtensionPlatformRendererAdapter(ext),
                    declaresGatewayTurnActions = ext.declaresGatewayTurnActions,
                )
            }
        }

    fun permissions(agent: String?, sessionId: String?): ComposerPermissionPlatform? =
        when {
            isCodexSession(agent, sessionId) -> resolve("codex").permissions
            isAntigravitySession(agent, sessionId) -> resolve("antigravity").permissions
            else -> resolve(agent).permissions
        }

    companion object {
        val Native = ChatPlatformRegistry(
            platforms = mapOf(
                "codex" to ChatPlatformPolicy(
                    permissions = ComposerPermissionPlatform.CODEX,
                    renderer = CodexPlatformRenderer,
                    declaresGatewayTurnActions = true,
                ),
                "antigravity" to ChatPlatformPolicy(
                    permissions = ComposerPermissionPlatform.ANTIGRAVITY,
                    renderer = AntigravityPlatformRenderer,
                    declaresGatewayTurnActions = true,
                ),
            ),
            resolveExtensions = true,
        )
    }
}

internal val LocalChatPlatformRegistry = androidx.compose.runtime.staticCompositionLocalOf { ChatPlatformRegistry.Native }

internal val SessionProjection.chatPlatform: ChatPlatformPolicy
    get() = ChatPlatformRegistry.Native.resolve(agent)

internal val SessionProjection.permissionEditor: ComposerPermissionPlatform?
    get() = ChatPlatformRegistry.Native.permissions(agent, id)

// The native streams still accept a platform key for their existing badge and bubble renderers.
internal val SessionProjection.streamSource: String
    get() = agent

internal data class ExtensionRemoteTurnTargetWrapper(
    val delegate: ExtensionRemoteTurnTarget,
) : RemoteTurnTarget {
    override val supported: Set<RemoteTurnAction>
        get() = delegate.supported.mapTo(linkedSetOf()) { it.toAppAction() }

    override val authorized: Set<RemoteTurnAction>
        get() = delegate.authorized.mapTo(linkedSetOf()) { it.toAppAction() }
}

internal class ExtensionRemoteTurnPolicyAdapter(
    private val extPolicy: ExtensionRemoteTurnPolicy,
    private val registry: ChatPlatformRegistry = ChatPlatformRegistry.Native,
) : RemoteTurnPolicy {
    override val requiresLiveWriteTracking: Boolean get() = extPolicy.requiresLiveWriteTracking
    override val requiresSendCapability: Boolean get() = extPolicy.requiresSendCapability
    override val canReadReceipt: Boolean get() = extPolicy.canReadReceipt

    override fun target(node: PocketModels.TurnNode): RemoteTurnTarget? =
        extPolicy.extractTarget(
            messageId = node.id.orEmpty(),
            role = node.role.orEmpty(),
            status = node.status ?: "final",
            operationId = node.operationId.orEmpty(),
            text = node.fullText.orEmpty(),
            raw = node.raw,
            meta = node.meta,
        )?.let(::ExtensionRemoteTurnTargetWrapper)

    override fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData): Boolean {
        val wrapped = target as? ExtensionRemoteTurnTargetWrapper ?: return false
        return extPolicy.matchesTurn(wrapped.delegate, history.toExtensionTurnJsonList(), null)
    }

    override fun matches(
        target: RemoteTurnTarget,
        history: PocketModels.ConversationMapData,
        action: RemoteTurnAction,
    ): Boolean {
        val wrapped = target as? ExtensionRemoteTurnTargetWrapper ?: return false
        return extPolicy.matchesTurn(wrapped.delegate, history.toExtensionTurnJsonList(), action.toExtensionAction())
    }

    override fun sameWriteIdentity(previous: RemoteTurnTarget, current: RemoteTurnTarget): Boolean =
        previous is ExtensionRemoteTurnTargetWrapper &&
            current is ExtensionRemoteTurnTargetWrapper &&
            extPolicy.sameWriteIdentity(previous.delegate, current.delegate)

    override fun findUniqueRowIndex(target: RemoteTurnTarget, history: PocketModels.ConversationMapData): Int {
        val wrapped = target as? ExtensionRemoteTurnTargetWrapper ?: return -1
        return extPolicy.findUniqueRowIndex(wrapped.delegate, history.toExtensionTurnJsonList())
    }

    override fun sameOperationTarget(previous: RemoteTurnTarget, current: RemoteTurnTarget): Boolean =
        previous is ExtensionRemoteTurnTargetWrapper &&
            current is ExtensionRemoteTurnTargetWrapper &&
            extPolicy.sameOperationTarget(previous.delegate, current.delegate)

    override fun sameReceiptSource(
        previous: RemoteTurnTarget,
        current: RemoteTurnTarget,
        sameMessageId: Boolean,
    ): Boolean = previous is ExtensionRemoteTurnTargetWrapper &&
        current is ExtensionRemoteTurnTargetWrapper &&
        extPolicy.sameReceiptSource(previous.delegate, current.delegate, sameMessageId)

    override fun submit(
        inspect: ChatInspectActions,
        request: RemoteTurnRequest,
        finished: (RemoteTurnReceipt) -> Unit,
    ) {
        val wrapped = request.target as? ExtensionRemoteTurnTargetWrapper
        if (wrapped == null) {
            finished(RemoteTurnReceipt.notSent)
            return
        }
        val allowed = { canSubmitRemoteTurn(request.authorization?.publisher?.value, this, request, registry) }
        if (requiresLiveWriteTracking && !allowed()) {
            finished(RemoteTurnReceipt.notSent)
            return
        }
        val extRequest = ExtensionRemoteTurnRequest(
            sessionId = request.sessionId,
            operationId = request.operationId,
            action = request.action.toExtensionAction(),
            target = wrapped.delegate,
            text = request.text,
            canWrite = if (requiresLiveWriteTracking) allowed else ({ true }),
        )
        extPolicy.submit(extRequest) { receipt ->
            finished(receipt.toAppReceipt())
        }
    }

    override fun readReceipt(
        inspect: ChatInspectActions,
        request: RemoteTurnRequest,
        finished: (RemoteTurnReceipt) -> Unit,
    ) {
        val wrapped = request.target as? ExtensionRemoteTurnTargetWrapper
        if (wrapped == null) {
            finished(RemoteTurnReceipt(RemoteTurnStatus.UNKNOWN))
            return
        }
        val live = request.authorization?.publisher?.value
        if (live != null && (!live.connMeta.online || live.activeSession?.id != request.sessionId)) {
            finished(RemoteTurnReceipt(RemoteTurnStatus.UNKNOWN))
            return
        }
        val extRequest = ExtensionRemoteTurnRequest(
            sessionId = request.sessionId,
            operationId = request.operationId,
            action = request.action.toExtensionAction(),
            target = wrapped.delegate,
            text = request.text,
        )
        extPolicy.readReceipt(extRequest) { receipt ->
            finished(receipt.toAppReceipt())
        }
    }
}

internal fun canSubmitRemoteTurn(
    live: AgentPocketUiState?,
    policy: RemoteTurnPolicy,
    request: RemoteTurnRequest,
    registry: ChatPlatformRegistry = ChatPlatformRegistry.Native,
): Boolean {
    val authorization = request.authorization ?: return false
    if (authorization.revokedReason != null) return false
    if (live == null) return true
    val session = live.activeSession
    val block = when {
        session == null || live.chatOpenNonce != authorization.chatOpenNonce ||
            authorization.publisher !== live.nativeTurnWrites?.publisher -> RemoteTurnBlock.EXPIRED
        session.id != request.sessionId ||
            registry.resolve(session.agent).remoteTurns !== policy ||
            live.mapData.sessionId != request.sessionId -> RemoteTurnBlock.CHANGED
        !live.connMeta.online || live.offlineDemoMode -> RemoteTurnBlock.OFFLINE
        !session.writable -> RemoteTurnBlock.READ_ONLY
        (policy.requiresSendCapability && authorization.publisher != null && "send" !in session.capabilities) ||
            request.action !in request.target.authorized -> RemoteTurnBlock.WITHDRAWN
        policy.matches(request.target, live.mapData, request.action) -> null
        else -> {
            val idx = policy.findUniqueRowIndex(request.target, live.mapData)
            val current = live.mapData.turns.getOrNull(idx)?.let(policy::target)
            if (current != null && request.action !in current.authorized) {
                RemoteTurnBlock.WITHDRAWN
            } else {
                RemoteTurnBlock.CHANGED
            }
        }
    }
    if (block != null) authorization.revoke(block)
    return authorization.revokedReason == null
}

private fun PocketModels.ConversationMapData.toExtensionTurnJsonList(): List<JSONObject> =
    turns.map { it.toExtensionTurnJson() }

private fun PocketModels.TurnNode.toExtensionTurnJson(): JSONObject {
    val obj = JSONObject()
    if (!id.isNullOrEmpty()) obj.put("id", id)
    if (!role.isNullOrEmpty()) obj.put("role", role)
    obj.put("status", status ?: "final")
    if (!operationId.isNullOrEmpty()) obj.put("operationId", operationId)
    obj.put("text", fullText.orEmpty())
    val rawText = raw?.let { r ->
        when {
            r.has("rawText") && !r.isNull("rawText") -> r.opt("rawText") as? String
            r.has("text") && !r.isNull("text") -> r.opt("text") as? String
            else -> null
        }
    }
    if (rawText != null) obj.put("rawText", rawText)
    val resolvedMeta = meta ?: raw?.optJSONObject("meta")
    if (resolvedMeta != null) obj.put("meta", resolvedMeta)
    return obj
}

private fun RemoteTurnAction.toExtensionAction(): ExtensionRemoteTurnAction = when (this) {
    RemoteTurnAction.RERUN -> ExtensionRemoteTurnAction.RERUN
    RemoteTurnAction.EDIT -> ExtensionRemoteTurnAction.EDIT
    RemoteTurnAction.DELETE -> ExtensionRemoteTurnAction.DELETE
}

private fun ExtensionRemoteTurnAction.toAppAction(): RemoteTurnAction = when (this) {
    ExtensionRemoteTurnAction.RERUN -> RemoteTurnAction.RERUN
    ExtensionRemoteTurnAction.EDIT -> RemoteTurnAction.EDIT
    ExtensionRemoteTurnAction.DELETE -> RemoteTurnAction.DELETE
}

private fun ExtensionRemoteTurnReceipt.toAppReceipt(): RemoteTurnReceipt = RemoteTurnReceipt(
    status = when (status) {
        ExtensionRemoteTurnStatus.ACCEPTED -> RemoteTurnStatus.ACCEPTED
        ExtensionRemoteTurnStatus.QUEUED -> RemoteTurnStatus.QUEUED
        ExtensionRemoteTurnStatus.APPLIED -> RemoteTurnStatus.APPLIED
        ExtensionRemoteTurnStatus.COMPLETED -> RemoteTurnStatus.COMPLETED
        ExtensionRemoteTurnStatus.FAILED -> RemoteTurnStatus.FAILED
        ExtensionRemoteTurnStatus.UNKNOWN -> RemoteTurnStatus.UNKNOWN
        ExtensionRemoteTurnStatus.BLOCKED -> RemoteTurnStatus.BLOCKED
        ExtensionRemoteTurnStatus.MISSING -> RemoteTurnStatus.MISSING
    },
    retrySameRequest = retrySameRequest,
    failureLabel = failureLabelRes,
    admission = when (admission) {
        ExtensionRemoteTurnAdmission.UNCONFIRMED -> RemoteTurnAdmission.UNCONFIRMED
        ExtensionRemoteTurnAdmission.NOT_FORWARDED -> RemoteTurnAdmission.NOT_FORWARDED
        ExtensionRemoteTurnAdmission.REGISTERED -> RemoteTurnAdmission.REGISTERED
    },
)
