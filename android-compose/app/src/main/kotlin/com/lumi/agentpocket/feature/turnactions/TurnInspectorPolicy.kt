package com.lumi.agentpocket

internal enum class TurnInspectorAction {
    COPY, QUOTE, PROCESS, CHECK_RECEIPT, EDIT_IN_PLACE, EDIT_AND_RESEND,
    RECALL_AND_EDIT, DISMISS_UNCERTAIN, RETRY_FAILED_SEND, DISMISS_FAILED_SEND, TOGGLE_TUCK
}

/** Shared availability rules for the native detail sheets and the stream's edit entry. */
internal class TurnInspectorPolicy(
    private val platform: ChatPlatformPolicy,
    private val online: Boolean,
    private val writable: Boolean,
    private val canInPlaceEdit: Boolean,
    private val canCancelQueued: Boolean
) {
    fun openInspectorForEdit(node: PocketModels.TurnNode, capabilities: Collection<String>): Boolean =
        platform.hasGatewayTurnActions(capabilities) && !WorkbenchModels.isPendingSend(node.status)

    fun queryGatewayActions(node: PocketModels.TurnNode): Boolean =
        platform.remoteTurns == null && (node.role == "user" || node.role == "assistant") && node.id.isNotBlank() &&
            !WorkbenchModels.isPendingSend(node.status)

    fun remoteTarget(node: PocketModels.TurnNode): RemoteTurnTarget? = platform.remoteTurns?.target(node)

    fun remoteActionBlock(target: RemoteTurnTarget, action: RemoteTurnAction): RemoteTurnBlock? = when {
        !online -> RemoteTurnBlock.OFFLINE
        !writable -> RemoteTurnBlock.READ_ONLY
        action !in target.authorized -> RemoteTurnBlock.WITHDRAWN
        else -> null
    }

    fun dockActions(
        node: PocketModels.TurnNode,
        hasQuestionAnswer: Boolean,
        hasCopyText: Boolean,
        gatewayCoversResend: Boolean
    ): List<TurnInspectorAction> = buildList {
        if (hasCopyText) add(TurnInspectorAction.COPY)
        if (writable && hasCopyText) add(TurnInspectorAction.QUOTE)
        if (node.canViewProcess()) add(TurnInspectorAction.PROCESS)
        if (!writable || node.role != "user" || hasQuestionAnswer || node.fullText.isBlank()) return@buildList
        when {
            node.operationId.isNotEmpty() && WorkbenchModels.isPendingSend(node.status) ->
                add(TurnInspectorAction.CHECK_RECEIPT)
            gatewayCoversResend -> Unit
            canInPlaceEdit && online && node.status !in ChatEditBannerState.NOT_SENT_STATUSES ->
                add(TurnInspectorAction.EDIT_IN_PLACE)
            else -> add(TurnInspectorAction.EDIT_AND_RESEND)
        }
    }

    fun canRecall(node: PocketModels.TurnNode): Boolean =
        node.operationId.isNotEmpty() && node.status in setOf("queued", "accepted") && canCancelQueued

    fun hasUncertainReceipt(node: PocketModels.TurnNode): Boolean =
        node.operationId.isNotEmpty() && node.status == "uncertain"

    fun isFailedLocalSend(node: PocketModels.TurnNode): Boolean =
        node.role == "user" && node.operationId.isNotEmpty() && node.status == "failed"
}
