package com.lumi.agentpocket

import java.util.Locale

internal enum class RemoteTurnAction(val label: Int) {
    RERUN(R.string.chat_turn_action_rerun),
    EDIT(R.string.chat_turn_action_edit_inplace),
    DELETE(R.string.chat_turn_action_delete)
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
    val authorization: RemoteTurnWriteAuthorization? = null
)

internal enum class RemoteTurnStatus { ACCEPTED, QUEUED, APPLIED, COMPLETED, FAILED, UNKNOWN, BLOCKED, MISSING }

internal enum class RemoteTurnAdmission { UNCONFIRMED, NOT_FORWARDED, REGISTERED }

internal data class RemoteTurnReceipt(
    val status: RemoteTurnStatus,
    val retrySameRequest: Boolean,
    val failureLabel: Int?,
    val admission: RemoteTurnAdmission
) {
    constructor(status: RemoteTurnStatus, retrySameRequest: Boolean, failureLabel: Int?) :
        this(status, retrySameRequest, failureLabel, RemoteTurnAdmission.UNCONFIRMED)
    constructor(status: RemoteTurnStatus, retrySameRequest: Boolean = false) : this(status, retrySameRequest, null)

    companion object {
        val notSent = RemoteTurnReceipt(RemoteTurnStatus.BLOCKED, false, null, RemoteTurnAdmission.NOT_FORWARDED)
    }
}

internal interface RemoteTurnPolicy {
    fun target(node: PocketModels.TurnNode): RemoteTurnTarget?
    fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData): Boolean
    fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData, action: RemoteTurnAction): Boolean =
        matches(target, history)

    /** Match a pending write scope across message ID, content, and authorization refreshes. */
    fun sameOperationTarget(previous: RemoteTurnTarget, current: RemoteTurnTarget): Boolean = previous == current

    /** Identify the original source even when its displayed ID or permissions have refreshed. */
    fun sameReceiptSource(previous: RemoteTurnTarget, current: RemoteTurnTarget, sameMessageId: Boolean): Boolean =
        sameMessageId || sameOperationTarget(previous, current)

    /** Finish once on the UI thread. Transport retries receive the original request and operation ID. */
    fun submit(
        inspect: ChatInspectActions,
        request: RemoteTurnRequest,
        finished: (RemoteTurnReceipt) -> Unit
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
    val declaresGatewayTurnActions: Boolean = false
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

/** Native platform capabilities. A theme or stream policy has no registration path here. */
internal class ChatPlatformRegistry(private val platforms: Map<String, ChatPlatformPolicy>) {
    fun resolve(agent: String?): ChatPlatformPolicy =
        platforms[agent?.trim()?.lowercase(Locale.ROOT)] ?: ChatPlatformPolicy()

    fun permissions(agent: String?, sessionId: String?): ComposerPermissionPlatform? =
        when {
            isCodexSession(agent, sessionId) -> resolve("codex").permissions
            isAntigravitySession(agent, sessionId) -> resolve("antigravity").permissions
            else -> resolve(agent).permissions
        }

    companion object {
        val Native = ChatPlatformRegistry(
            mapOf(
                "codex" to ChatPlatformPolicy(permissions = ComposerPermissionPlatform.CODEX, renderer = CodexPlatformRenderer,
                    declaresGatewayTurnActions = true),
                "antigravity" to ChatPlatformPolicy(permissions = ComposerPermissionPlatform.ANTIGRAVITY, renderer = AntigravityPlatformRenderer,
                    declaresGatewayTurnActions = true),
                "aistudio" to ChatPlatformPolicy(opensRemoteModelControls = true, remoteTurns = AiStudioRemoteTurns, renderer = AiStudioPlatformRenderer),
                "lumi" to ChatPlatformPolicy(renderer = LumiPlatformRenderer, declaresGatewayTurnActions = true)
            )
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

private object AiStudioRemoteTurns : RemoteTurnPolicy {
    override fun target(node: PocketModels.TurnNode) = AiStudioTurnSnapshot.from(node)

    override fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData) =
        target is AiStudioTurnSnapshot && target.matches(history)

    override fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData, action: RemoteTurnAction) =
        target is AiStudioTurnSnapshot && target.matches(history, action.aiStudioAction())

    // The gateway executes against the native index and can reuse its synthesized message ID.
    override fun sameOperationTarget(previous: RemoteTurnTarget, current: RemoteTurnTarget) =
        previous is AiStudioTurnSnapshot && current is AiStudioTurnSnapshot && previous.nativeIndex == current.nativeIndex

    override fun sameReceiptSource(previous: RemoteTurnTarget, current: RemoteTurnTarget, sameMessageId: Boolean) =
        previous is AiStudioTurnSnapshot && current is AiStudioTurnSnapshot &&
            previous.role == current.role && previous.nativeIndex == current.nativeIndex

    override val canReadReceipt: Boolean get() = true

    override fun submit(
        inspect: ChatInspectActions,
        request: RemoteTurnRequest,
        finished: (RemoteTurnReceipt) -> Unit
    ) = inspect.performAiStudioTurnAction(command(request), finished)

    override fun readReceipt(inspect: ChatInspectActions, request: RemoteTurnRequest, finished: (RemoteTurnReceipt) -> Unit) =
        inspect.readAiStudioTurnReceipt(command(request), finished)

    private fun command(request: RemoteTurnRequest) = AiStudioTurnCommand(
        request.sessionId, request.operationId, request.action.aiStudioAction(),
        request.target as AiStudioTurnSnapshot, request.text, request.authorization
    )
}
