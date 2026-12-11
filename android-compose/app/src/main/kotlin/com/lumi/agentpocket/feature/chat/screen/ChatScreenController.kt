package com.lumi.agentpocket

import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal class ChatPanelState(
    val remoteTurnOperations: MutableMap<Triple<String, String, RemoteTurnAction>, RemoteTurnConfirmation> = mutableStateMapOf()
) {
    var sessionInfo by mutableStateOf(false)
    var remoteModelControls by mutableStateOf(false)
    var permissions by mutableStateOf<ComposerPermissionPlatform?>(null)
    var xmlRules by mutableStateOf(false)
    var renameDraft by mutableStateOf<String?>(null)
    var remoteTurnConfirmation by mutableStateOf<RemoteTurnConfirmation?>(null)
    var remoteTurnReselection: RemoteTurnConfirmation? = null
}

internal enum class RemoteTurnBlock(val label: Int) {
    OFFLINE(R.string.remote_turn_offline), READ_ONLY(R.string.remote_turn_read_only),
    WITHDRAWN(R.string.remote_turn_withdrawn), CHANGED(R.string.remote_turn_changed), EXPIRED(R.string.remote_turn_expired),
    SOURCE_MISSING(R.string.remote_turn_source_missing)
}

internal enum class RemoteTurnReceiptCheck(val label: Int) {
    UNCONFIRMED(R.string.remote_turn_receipt_unconfirmed),
    NOT_FOUND(R.string.remote_turn_receipt_not_found),
    MAY_STILL_ARRIVE(R.string.remote_turn_receipt_may_arrive),
    EARLIER_ADMISSION(R.string.remote_turn_receipt_previously_accepted),
    RETENTION_EXPIRED(R.string.remote_turn_receipt_retention_expired)
}

internal class RemoteTurnWriteAuthorization(val chatOpenNonce: Long, val publisher: PocketUiStatePublisher? = null) {
    private val revoked = AtomicReference<RemoteTurnBlock?>(null)
    val revokedReason: RemoteTurnBlock? get() = revoked.get()

    fun revoke(reason: RemoteTurnBlock) {
        revoked.compareAndSet(null, reason)
    }
}

internal class RemoteTurnConfirmation(
    val sessionId: String,
    val action: RemoteTurnAction,
    val policy: RemoteTurnPolicy,
    val target: RemoteTurnTarget,
    val messageId: String,
    val originalText: String,
    val messageDeliveryId: String,
    val replacesOperationIds: Set<String> = emptySet(),
    val requiresRerunConfirmation: Boolean = false,
    chatOpenNonce: Long = 0L,
    publisher: PocketUiStatePublisher? = null
) {
    val authorization = RemoteTurnWriteAuthorization(chatOpenNonce, publisher)
    val key = Triple(sessionId, messageId, action)
    val draft = mutableStateOf(originalText)
    var busy by mutableStateOf(false)
    var request by mutableStateOf<RemoteTurnRequest?>(null)
    var receipt by mutableStateOf<RemoteTurnReceipt?>(null)
    var receiptCheck by mutableStateOf<RemoteTurnReceiptCheck?>(null)
        private set
    var revoked by mutableStateOf<RemoteTurnBlock?>(null)
        private set
    var registered by mutableStateOf(false)
        private set
    private var firstAttemptMillis: Long? = null
    private var mayHaveBeenForwarded = false

    val receiptReadUnconfirmed: Boolean get() = receiptCheck == RemoteTurnReceiptCheck.UNCONFIRMED
    val canReselectMissing: Boolean
        get() = !busy && revoked != null && receiptCheck == RemoteTurnReceiptCheck.NOT_FOUND
    val canCheckUnsent: Boolean
        get() = receipt?.let { it.status == RemoteTurnStatus.BLOCKED && it.admission == RemoteTurnAdmission.NOT_FORWARDED } == true &&
            receiptCheck != RemoteTurnReceiptCheck.NOT_FOUND

    fun revoke(reason: RemoteTurnBlock?) {
        if (reason != null) authorization.revoke(reason)
        revoked = authorization.revokedReason
    }

    fun beginPost(now: Long) {
        if (firstAttemptMillis == null) firstAttemptMillis = now
        receiptCheck = null
        busy = true
    }

    fun beginReceiptCheck() {
        receiptCheck = null
        busy = true
    }

    fun recordPost(receipt: RemoteTurnReceipt) {
        if (receipt.status != RemoteTurnStatus.BLOCKED) {
            val rejectedOnlyThisAttempt = receipt.status == RemoteTurnStatus.FAILED &&
                receipt.admission != RemoteTurnAdmission.REGISTERED && mayHaveBeenForwarded
            if (receipt.admission != RemoteTurnAdmission.NOT_FORWARDED) mayHaveBeenForwarded = true
            recordKnownReceipt(receipt)
            if (rejectedOnlyThisAttempt) receiptCheck = RemoteTurnReceiptCheck.UNCONFIRMED
            else this.receipt = receipt
        } else if (this.receipt == null) {
            this.receipt = receipt
        }
        busy = false
        if (this.receipt?.retrySameRequest != true) authorization.publisher?.stopTrackingNativeWrite(authorization)
    }

    fun recordReceiptCheck(checked: RemoteTurnReceipt, now: Long) {
        recordKnownReceipt(checked)
        val known = receipt?.status
        receiptCheck = when (checked.status) {
            RemoteTurnStatus.MISSING -> when {
                registered -> RemoteTurnReceiptCheck.EARLIER_ADMISSION
                firstAttemptMillis?.let { now - it in 0 until RECEIPT_RETENTION_MILLIS } != true ->
                    RemoteTurnReceiptCheck.RETENTION_EXPIRED
                mayHaveBeenForwarded -> RemoteTurnReceiptCheck.MAY_STILL_ARRIVE
                else -> RemoteTurnReceiptCheck.NOT_FOUND
            }
            RemoteTurnStatus.UNKNOWN, RemoteTurnStatus.BLOCKED -> RemoteTurnReceiptCheck.UNCONFIRMED
            else -> {
                val stale = checked.status == RemoteTurnStatus.ACCEPTED &&
                    (known == RemoteTurnStatus.QUEUED || known == RemoteTurnStatus.APPLIED) ||
                    checked.status == RemoteTurnStatus.QUEUED && known == RemoteTurnStatus.APPLIED
                if (!stale) receipt = checked
                null
            }
        }
        busy = false
        if (registered || hasTerminalReceipt) authorization.publisher?.stopTrackingNativeWrite(authorization)
    }

    private fun recordKnownReceipt(value: RemoteTurnReceipt) {
        if (value.admission == RemoteTurnAdmission.REGISTERED ||
            value.status in setOf(RemoteTurnStatus.ACCEPTED, RemoteTurnStatus.QUEUED,
                RemoteTurnStatus.APPLIED, RemoteTurnStatus.COMPLETED)
        ) registered = true
    }

    private companion object {
        // The gateway prunes completed lifecycle records 24 hours after admission.
        val RECEIPT_RETENTION_MILLIS = TimeUnit.HOURS.toMillis(24)
    }

    val hasTerminalReceipt: Boolean get() = request != null && when (receipt?.status) {
        RemoteTurnStatus.COMPLETED, RemoteTurnStatus.FAILED, RemoteTurnStatus.BLOCKED -> true
        else -> false
    }
    val isUnsettled: Boolean get() = request != null && !hasTerminalReceipt && !canReselectMissing
}

internal class ChatScreenController(
    val state: ChatProjection,
    val orchestrator: ChatPortOrchestrator,
    private val reEditAppendToast: String,
    val openExternalLink: (String) -> Unit,
    val search: InChatSearchController,
    private val registry: ChatPlatformRegistry = ChatPlatformRegistry.Native,
    private val readCurrentState: () -> ChatProjection = { state },
    val panels: ChatPanelState = orchestrator.continuity.chatPanels,
    private val receiptClock: () -> Long = SystemClock::elapsedRealtime
) {
    val snapshot = orchestrator.snapshot
    val session = snapshot.session
    val actions = orchestrator.actions
    val continuity = orchestrator.continuity
    val platform = registry.resolve(session.agent)
    val turnPolicy = TurnInspectorPolicy(
        platform, state.connMeta.online && !state.offlineDemoMode, session.writable, snapshot.canInPlaceEdit,
        state.sendControls.canCancelQueued
    )

    fun reEdit(node: PocketModels.TurnNode, preferInPlace: Boolean? = null) {
        val transition = if (preferInPlace == null) orchestrator.startReEdit(node)
            else orchestrator.startReEdit(node, preferInPlace)
        if (transition is ChatReEditTransition.EnterBanner && !transition.banner.inPlace) {
            actions.shell.toast(reEditAppendToast)
        }
    }

    fun inspectTurn(node: PocketModels.TurnNode) {
        continuity.turnInspectorSelection.value = TurnInspectorSelection.from(session.id, node)
    }

    fun canRecallTurn(node: PocketModels.TurnNode): Boolean =
        turnPolicy.canRecall(node) && node.operationId !in state.busyQueuedOperations &&
            state.queuedOperations.any { it.operationId == node.operationId && it.canCancel != false }

    fun reEditFromStream(node: PocketModels.TurnNode) {
        if (continuity.edgeArcActive.value) return
        if (turnPolicy.openInspectorForEdit(node, session.capabilities)) inspectTurn(node)
        else reEdit(node)
    }

    fun quoteFromStream(node: PocketModels.TurnNode) {
        if (!continuity.edgeArcActive.value) orchestrator.startQuote(node)
    }

    fun openSearch() {
        if (snapshot.chromeState.isTopTucked) orchestrator.untuckTop()
        search.onOpen()
    }

    fun openPermissionEditor() {
        panels.permissions = registry.permissions(session.agent, session.id)
    }

    fun openRemoteModelControls() {
        if (!platform.opensRemoteModelControls) return
        PocketExtensionRegistry.resolveChatPlatform(session.agent, session.id)
            ?.refreshRemoteModelControls(session.id)
        panels.remoteModelControls = true
    }

    fun openModelPanel() {
        when {
            platform.opensRemoteModelControls -> openRemoteModelControls()
            snapshot.hasModelSettings || state.modelSettings != null -> openQuickModel()
            else -> openContextPanel()
        }
    }

    fun openSlashModel() {
        if (platform.opensRemoteModelControls) openRemoteModelControls() else openQuickModel()
    }

    private fun openQuickModel() {
        if (snapshot.hasModelSettings && state.modelSettings == null) actions.inspect.fetchModelSettings()
        continuity.showQuickModelSheet.value = true
    }

    fun openContextPanel() {
        if (snapshot.hasModelSettings && state.modelSettings == null) actions.inspect.fetchModelSettings()
        actions.queue.refreshStatus()
        continuity.showModelSettingsSheet.value = true
    }

    fun selectRemoteTurnAction(node: PocketModels.TurnNode, action: RemoteTurnAction) {
        if (node.id.isNullOrBlank() || panels.remoteTurnConfirmation?.sessionId == session.id) return
        val policy = platform.remoteTurns ?: return
        val target = policy.target(node)
        val live = readCurrentState()
        val matches = remoteTurnOperationsFor(node.id, node.remoteTurnDeliveryId(), policy, target).filter { it.action == action }
        val replacement = matches.singleOrNull {
            it === panels.remoteTurnReselection && remoteTurnReselectionSource(it, live)?.id == node.id
        }
        val previous = matches.firstOrNull { it.isUnsettled }
            ?: matches.firstOrNull { it !== replacement }
        if (previous != null) {
            openRemoteTurnReceipt(previous)
            return
        }
        if (target == null || action !in target.authorized) return
        val publisher = if (policy.requiresLiveWriteTracking) live.nativeTurnWrites?.publisher else null
        val selection = RemoteTurnConfirmation(
            session.id, action, policy, target, node.id, node.fullText.orEmpty(), node.remoteTurnDeliveryId(),
            replacesOperationIds = setOfNotNull(replacement?.request?.operationId),
            requiresRerunConfirmation = action == RemoteTurnAction.RERUN && replacement?.canReselectMissing == true,
            chatOpenNonce = live.chatOpenNonce,
            publisher = publisher
        )
        if (remoteTurnBlock(selection, live) != null) return
        if (policy.requiresLiveWriteTracking && publisher != null &&
            !publisher.trackNativeWrite(selection.authorization, session.id, policy, target, action)
        ) return
        if (replacement != null && action == RemoteTurnAction.EDIT &&
            (replacement.canReselectMissing ||
                replacement.receipt?.status in setOf(RemoteTurnStatus.FAILED, RemoteTurnStatus.BLOCKED))
        ) selection.draft.value = replacement.draft.value
        panels.remoteTurnReselection = null
        continuity.turnInspectorSelection.value = null
        panels.remoteTurnConfirmation = selection
        if (action == RemoteTurnAction.RERUN && !selection.requiresRerunConfirmation) confirmRemoteTurn(selection, null)
    }

    private fun remoteTurnBlock(
        confirmation: RemoteTurnConfirmation, live: ChatProjection,
        verifyTarget: Boolean = confirmation.authorization.publisher == null
    ): RemoteTurnBlock? {
        val current = live.activeSession ?: return RemoteTurnBlock.CHANGED
        if (current.id != confirmation.sessionId || live.mapData.sessionId != current.id ||
            registry.resolve(current.agent).remoteTurns !== confirmation.policy
        ) return RemoteTurnBlock.CHANGED
        if (live.chatOpenNonce != confirmation.authorization.chatOpenNonce) return RemoteTurnBlock.EXPIRED
        if (!live.connMeta.online || live.offlineDemoMode) return RemoteTurnBlock.OFFLINE
        if (!current.writable) return RemoteTurnBlock.READ_ONLY
        val publisher = confirmation.authorization.publisher
        if (publisher != null && live.nativeTurnWrites?.publisher !== publisher) return RemoteTurnBlock.EXPIRED
        if (publisher != null && confirmation.policy.requiresSendCapability && "send" !in current.capabilities) {
            return RemoteTurnBlock.WITHDRAWN
        }
        if (!verifyTarget) return null
        val row = live.mapData.turns.singleOrNull { it.id == confirmation.messageId } ?: return RemoteTurnBlock.CHANGED
        val target = confirmation.policy.target(row) ?: return RemoteTurnBlock.CHANGED
        if (confirmation.action !in target.authorized) return RemoteTurnBlock.WITHDRAWN
        if (!confirmation.policy.matches(confirmation.target, live.mapData, confirmation.action)) return RemoteTurnBlock.CHANGED
        return null
    }

    fun remoteTurnBlock(confirmation: RemoteTurnConfirmation): RemoteTurnBlock? =
        remoteTurnBlock(confirmation, readCurrentState()) ?: confirmation.authorization.revokedReason?.let { RemoteTurnBlock.EXPIRED }

    fun remoteTurnReceipts(messageId: String): List<RemoteTurnConfirmation> =
        panels.remoteTurnOperations.values.filter { it.sessionId == session.id && it.messageId == messageId }

    fun pendingRemoteTurns(): List<RemoteTurnConfirmation> =
        panels.remoteTurnOperations.values.filter { it.sessionId == session.id && it.isUnsettled }

    fun sessionRemoteTurnReceipts(): List<RemoteTurnConfirmation> =
        panels.remoteTurnOperations.values.filter { it.sessionId == session.id && it.request != null }

    fun pendingRemoteTurns(node: PocketModels.TurnNode): List<RemoteTurnConfirmation> {
        val policy = platform.remoteTurns ?: return emptyList()
        return remoteTurnOperationsFor(node.id.orEmpty(), node.remoteTurnDeliveryId(), policy, policy.target(node))
            .filter { it.isUnsettled }
    }

    private fun remoteTurnOperationsFor(
        messageId: String, deliveryId: String, policy: RemoteTurnPolicy, target: RemoteTurnTarget?
    ) =
        panels.remoteTurnOperations.values.filter {
            it.sessionId == session.id && (it.messageId == messageId ||
                deliveryId.isNotEmpty() && it.messageDeliveryId == deliveryId ||
                target != null && policy.sameOperationTarget(it.target, target))
        }

    fun remoteTurnConflict(confirmation: RemoteTurnConfirmation): RemoteTurnConfirmation? {
        val other = remoteTurnOperationsFor(
            confirmation.messageId, confirmation.messageDeliveryId, confirmation.policy, confirmation.target
        ).filter { it !== confirmation && it.action == confirmation.action }
        return other.firstOrNull { it.isUnsettled } ?: if (confirmation.request == null) {
            other.firstOrNull { it.request?.operationId !in confirmation.replacesOperationIds }
        } else null
    }

    fun openRemoteTurnReceipt(confirmation: RemoteTurnConfirmation) {
        if (confirmation.sessionId != session.id || readCurrentState().activeSession?.id != confirmation.sessionId ||
            panels.remoteTurnOperations[confirmation.key] !== confirmation
        ) return
        continuity.turnInspectorSelection.value = null
        panels.remoteTurnReselection = null
        panels.remoteTurnConfirmation = confirmation
    }

    fun observeRemoteTurnConfirmation() {
        val live = readCurrentState()
        val opened = panels.remoteTurnConfirmation
        opened?.let { if (it.revoked == null) it.revoke(remoteTurnBlock(it, live)) }
        for (operation in panels.remoteTurnOperations.values) {
            if (operation !== opened && operation.revoked == null && operation.isUnsettled &&
                (operation.receipt == null || operation.receipt?.retrySameRequest == true)
            ) {
                operation.revoke(remoteTurnBlock(operation, live))
            }
        }
    }

    fun canConfirm(confirmation: RemoteTurnConfirmation): Boolean =
        panels.remoteTurnConfirmation === confirmation && !confirmation.busy &&
            confirmation.authorization.revokedReason == null &&
            remoteTurnBlock(confirmation, readCurrentState()) == null && remoteTurnConflict(confirmation) == null &&
            (confirmation.request == null || confirmation.isUnsettled && !confirmation.registered &&
                confirmation.receipt?.retrySameRequest == true)

    fun canReadRemoteTurn(confirmation: RemoteTurnConfirmation): Boolean {
        val live = readCurrentState()
        return confirmation.policy.canReadReceipt && confirmation.request != null &&
            (!confirmation.hasTerminalReceipt || confirmation.canCheckUnsent) && !confirmation.busy &&
            live.connMeta.online && !live.offlineDemoMode && live.activeSession?.id == confirmation.sessionId
    }

    fun readRemoteTurnReceipt(confirmation: RemoteTurnConfirmation) {
        if (panels.remoteTurnConfirmation !== confirmation || !canReadRemoteTurn(confirmation)) return
        val request = confirmation.request ?: return
        observeRemoteTurnConfirmation()
        confirmation.beginReceiptCheck()
        confirmation.policy.readReceipt(actions.inspect, request) { receipt ->
            confirmation.recordReceiptCheck(receipt, receiptClock())
        }
    }

    fun dismissRemoteTurn(confirmation: RemoteTurnConfirmation) {
        if (panels.remoteTurnConfirmation !== confirmation) return
        if (confirmation.request == null) confirmation.authorization.publisher?.stopTrackingNativeWrite(confirmation.authorization)
        panels.remoteTurnConfirmation = null
    }

    fun acknowledgeRemoteTurn(confirmation: RemoteTurnConfirmation) {
        if (panels.remoteTurnConfirmation !== confirmation || !confirmation.hasTerminalReceipt || confirmation.busy ||
            confirmation.sessionId != session.id || readCurrentState().activeSession?.id != session.id ||
            panels.remoteTurnOperations[confirmation.key] !== confirmation
        ) return
        panels.remoteTurnOperations.remove(confirmation.key)
        dismissRemoteTurn(confirmation)
    }

    private fun remoteTurnReselectionSource(
        confirmation: RemoteTurnConfirmation, live: ChatProjection
    ): PocketModels.TurnNode? {
        if (live.activeSession?.id != confirmation.sessionId || live.mapData.sessionId != confirmation.sessionId) return null
        return live.mapData.turns.singleOrNull { row ->
            if (row.fullText.orEmpty() != confirmation.originalText) return@singleOrNull false
            val deliveryId = row.remoteTurnDeliveryId()
            if (confirmation.messageDeliveryId.isNotEmpty() && deliveryId.isNotEmpty() &&
                confirmation.messageDeliveryId != deliveryId
            ) return@singleOrNull false
            val sameId = row.id == confirmation.messageId
            val sameDelivery = deliveryId.isNotEmpty() && deliveryId == confirmation.messageDeliveryId
            val target = confirmation.policy.target(row) ?: return@singleOrNull false
            confirmation.policy.sameReceiptSource(confirmation.target, target, sameId || sameDelivery)
        }
    }

    private fun remoteTurnReselectionBlock(
        confirmation: RemoteTurnConfirmation, live: ChatProjection, row: PocketModels.TurnNode?
    ): RemoteTurnBlock? {
        val current = live.activeSession ?: return RemoteTurnBlock.SOURCE_MISSING
        if (current.id != confirmation.sessionId || registry.resolve(current.agent).remoteTurns !== confirmation.policy) {
            return RemoteTurnBlock.SOURCE_MISSING
        }
        val target = row?.let(confirmation.policy::target) ?: return RemoteTurnBlock.SOURCE_MISSING
        if (!live.connMeta.online || live.offlineDemoMode) return RemoteTurnBlock.OFFLINE
        if (!current.writable) return RemoteTurnBlock.READ_ONLY
        if (confirmation.action !in target.authorized ||
            confirmation.policy.requiresSendCapability && live.nativeTurnWrites != null && "send" !in current.capabilities
        ) return RemoteTurnBlock.WITHDRAWN
        if (!confirmation.policy.matches(target, live.mapData, confirmation.action)) return RemoteTurnBlock.CHANGED
        return null
    }

    fun remoteTurnReselectionBlock(confirmation: RemoteTurnConfirmation): RemoteTurnBlock? {
        val live = readCurrentState()
        return remoteTurnReselectionBlock(confirmation, live, remoteTurnReselectionSource(confirmation, live))
    }

    fun reselectRemoteTurn(confirmation: RemoteTurnConfirmation) {
        if (panels.remoteTurnConfirmation !== confirmation || confirmation.isUnsettled || confirmation.busy) return
        val live = readCurrentState()
        val row = remoteTurnReselectionSource(confirmation, live)
        if (row == null || remoteTurnReselectionBlock(confirmation, live, row) != null) return
        panels.remoteTurnReselection = confirmation.takeIf { panels.remoteTurnOperations[it.key] === it }
        panels.remoteTurnConfirmation = null
        inspectTurn(row)
    }

    fun confirmRemoteTurn(confirmation: RemoteTurnConfirmation, edited: String?) {
        if (panels.remoteTurnConfirmation !== confirmation || confirmation.busy) return
        remoteTurnConflict(confirmation)?.let {
            openRemoteTurnReceipt(it)
            return
        }
        observeRemoteTurnConfirmation()
        if (!canConfirm(confirmation)) return
        if (confirmation.authorization.publisher != null) {
            remoteTurnBlock(confirmation, readCurrentState(), verifyTarget = true)?.let { reason ->
                confirmation.revoke(reason)
                return
            }
        }
        if (confirmation.revoked != null) return
        val request = confirmation.request ?: run {
            val text = edited.takeIf { confirmation.action == RemoteTurnAction.EDIT }
            if (confirmation.action == RemoteTurnAction.EDIT && (text.isNullOrBlank() || text == confirmation.originalText)) return
            if (text != null) confirmation.draft.value = text
            RemoteTurnRequest(confirmation.sessionId, "op-${UUID.randomUUID()}", confirmation.action,
                confirmation.target, text, confirmation.authorization)
        }
        confirmation.request = request
        confirmation.beginPost(receiptClock())
        // Claim the logical target before invoking any platform code that can outlive this controller.
        panels.remoteTurnOperations.entries.removeAll { (_, previous) ->
            previous.sessionId == confirmation.sessionId &&
                (previous.hasTerminalReceipt || previous.canReselectMissing) &&
                previous.request?.operationId in confirmation.replacesOperationIds
        }
        panels.remoteTurnOperations[confirmation.key] = confirmation
        confirmation.policy.submit(actions.inspect, request) { receipt ->
            if (receipt.status == RemoteTurnStatus.BLOCKED) {
                confirmation.revoke(remoteTurnBlock(confirmation) ?: RemoteTurnBlock.CHANGED)
            }
            confirmation.recordPost(receipt)
        }
    }
}

private fun PocketModels.TurnNode.remoteTurnDeliveryId(): String = if (role == "user") operationId.orEmpty() else ""

@Composable
internal fun rememberChatScreenController(
    state: ChatProjection,
    orchestrator: ChatPortOrchestrator
): ChatScreenController = rememberChatScreenController(state, orchestrator, orchestrator.continuity.chatPanels)

@Composable
internal fun rememberChatScreenController(
    state: ChatProjection,
    orchestrator: ChatPortOrchestrator,
    panels: ChatPanelState
): ChatScreenController {
    val ctx = LocalContext.current
    val shell = orchestrator.actions.shell
    val inspect = orchestrator.actions.inspect
    val openExternalLink: (String) -> Unit = remember(ctx, shell) {
        { href -> SafeExternalLink.openExternalHttpsLink(ctx, href, shell::toast) }
    }
    val search = rememberInChatSearchController(
        sessionId = orchestrator.sessionId,
        turns = state.mapData.turns,
        continuity = orchestrator.continuity,
        onJumpToMessage = orchestrator::requestJumpToMessage,
        onJumpToUnloadedAnchor = inspect::jumpToUnloadedAnchor,
        onSearchRemote = inspect::searchSessionMessages
    )
    val latestState = rememberUpdatedState(state)
    val controller = ChatScreenController(
        state, orchestrator, stringResource(R.string.chat_turn_edit_resend_append_only_toast),
        openExternalLink, search, LocalChatPlatformRegistry.current,
        readCurrentState = { latestState.value }, panels = panels
    )
    SideEffect { controller.observeRemoteTurnConfirmation() }
    return controller
}
