package com.lumi.agentpocket

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lumi.agentpocket.R

internal class SlashInput(
    val handlesSubmit: Boolean,
    val submit: () -> Unit,
    val keyModifier: Modifier,
    val paletteVisible: Boolean = false,
    val triggerEnabled: Boolean = false,
    val onTriggerSlash: () -> Unit = {}
) {
    val options get() = if (handlesSubmit) KeyboardOptions(imeAction = ImeAction.Go) else KeyboardOptions.Default
    val actions get() = KeyboardActions(onGo = { submit() })
}

@Composable
internal fun SlashComposerSlot(
    state: ChatProjection,
    session: SessionProjection,
    continuity: ChatContinuity,
    paper: Boolean,
    edit: (String) -> Unit,
    model: () -> Unit,
    sendLiteral: () -> Unit,
    canSendLiteral: Boolean
): SlashInput = key(session.id) {
    val controller = LocalSlashController.current
    val hint = SlashCatalogHint.forSession(session.id, LocalSlashHint.current)
    val lifecycle = LocalLifecycleOwner.current
    val channel = state.connMeta.via
    val connectionNonce = controller?.connectionNonce ?: 0
    var namespace by remember(controller, state.chatOpenNonce, channel, connectionNonce) { mutableStateOf("") }
    LaunchedEffect(controller, state.chatOpenNonce, channel, connectionNonce) { namespace = controller?.namespace().orEmpty() }
    val owner = namespace + "|" + session.id
    val receipts = controller?.receipts?.get(owner).orEmpty()
    val refresh = controller?.refresh?.get(owner) ?: 0
    val syncStatus = controller?.syncStates?.get(owner) ?: SlashSyncStatus()
    var snapshot by remember(owner) { mutableStateOf<SlashSnapshot?>(null) }
    LaunchedEffect(owner, hint, refresh, lifecycle, state.connMeta.online, channel, connectionNonce) {
        if (namespace.isEmpty() || controller == null) return@LaunchedEffect
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            controller.restore(owner, session.id)
            controller.load(namespace, hint) { snapshot = it }
        }
    }
    val spec = remember(paper, state.nightMode, state.themePalette) {
        slashMaterial(paper, state.nightMode, state.themePalette)
    }
    val isSlashInput by remember(continuity, state.activeDraft) {
        derivedStateOf { continuity.editorValue(state.activeDraft).text.startsWith("/") }
    }
    val isDraftBlank by remember(continuity, state.activeDraft) {
        derivedStateOf { continuity.editorValue(state.activeDraft).text.isBlank() }
    }
    // Only subscribe to per-character TextFieldValue changes when the user is actively composing a slash command.
    val field = if (isSlashInput) continuity.editorValue(state.activeDraft) else null
    val text = field?.text.orEmpty()
    val hasAttachments = state.pendingAttachments.isNotEmpty()
    val hasBanner = continuity.composerBanner.value != null
    val token = if (isSlashInput) {
        slashToken(text)?.takeIf { !it.contains('/') && !text.contains('\n') && !hasAttachments && !hasBanner }
    } else {
        null
    }
    val commands = remember(snapshot) { SlashCommand.merged(snapshot?.rows) }
    val categories = remember(commands) { slashAvailableCategories(commands) }
    var selectedCategory by remember(owner) { mutableStateOf(SlashCategory.ALL) }
    val activeCategory = if (token.isNullOrEmpty() && selectedCategory in categories) selectedCategory else SlashCategory.ALL
    val matches = remember(commands, token) { token?.let { slashMatches(commands, it) }.orEmpty() }
    val categorizedMatches = remember(matches, activeCategory, token) {
        if (token.isNullOrEmpty()) slashFilterCategory(matches, activeCategory) else matches
    }
    val arguments = token?.let { text.drop(1 + it.length).drop(1) }.orEmpty()
    var dismissed by remember(text, refresh) { mutableStateOf(false) }
    var manualOpen by remember(text, refresh) { mutableStateOf(false) }
    var index by remember(text, activeCategory, categorizedMatches) { mutableIntStateOf(0) }
    var selectedId by rememberSaveable(owner, refresh) { mutableStateOf<String?>(null) }
    val selected = commands.find { it.id == selectedId && text.startsWith("/${it.name} ") }
    SideEffect { if (selectedId != null && selected == null) selectedId = null }
    var confirm by remember(owner, text, refresh) { mutableStateOf<SlashIntent?>(null) }
    var submitted by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var submittedId by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    fun replace(value: String) = continuity.edit(TextFieldValue(value, TextRange(value.length)), state.activeDraft, edit)
    val lastCompletedRunKey = remember(state.lastCompletedRunProgress) {
        state.lastCompletedRunProgress?.let {
            "${it.turnId}|${it.status}|${it.updatedAt.ifBlank { it.lastEventAt }}|${it.turnStartedAt}"
        }.orEmpty()
    }
    val compact = state.runProgress?.compaction ?: state.recentCompaction
    val sessionSignal = remember(
        compact, state.runProgress?.turnId,
        state.chatStatus,
        state.currentTurnId,
        state.justSentNonce,
        lastCompletedRunKey,
        state.sessionContext?.compactionCount,
        state.sessionContext?.lastCompactedAt,
        state.sessionContext?.occupancyPercent(),
        session.updatedAt,
        session.timestampMs,
        state.sessionGoal?.id,
        state.sessionGoal?.status,
        state.sessionGoal?.mode,
        state.sessionGoal?.updatedAt,
        state.sessionGoal?.startedAt,
        state.runProgress?.goal?.id,
        state.runProgress?.goal?.status,
        state.runProgress?.goal?.mode,
        state.runProgress?.goal?.updatedAt,
        state.runProgress?.goal?.startedAt,
        state.runProgress?.updatedAt,
        state.runProgress?.lastEventAt,
        state.lastCompletedRunProgress?.goal?.status,
        state.lastCompletedRunProgress?.goal?.mode,
        state.lastCompletedRunProgress?.updatedAt,
        state.lastCompletedRunProgress?.lastEventAt
    ) {
        fun parseIsoMs(raw: String?): Long? = raw?.trim()?.takeIf { it.isNotEmpty() }?.let {
            runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull()
        }
        val effectiveGoal = state.sessionGoal ?: state.runProgress?.goal
        val liveGoalTs = parseIsoMs(
            effectiveGoal?.updatedAt?.ifBlank { effectiveGoal.startedAt }
                ?: state.runProgress?.updatedAt?.ifBlank { state.runProgress.lastEventAt }
        )
        val completedGoalTs = parseIsoMs(
            state.lastCompletedRunProgress?.goal?.updatedAt?.ifBlank { state.lastCompletedRunProgress.goal.startedAt }
                ?: state.lastCompletedRunProgress?.updatedAt?.ifBlank { state.lastCompletedRunProgress.lastEventAt }
        )
        SlashSessionSignal(
            sessionId = session.id,
            compaction = compact,
            compactionTurnId = state.runProgress?.turnId.orEmpty(),
            chatStatus = state.chatStatus,
            currentTurnId = state.currentTurnId,
            justSentNonce = state.justSentNonce,
            lastCompletedRunKey = lastCompletedRunKey,
            compactionCount = state.sessionContext?.compactionCount,
            lastCompactedAt = state.sessionContext?.lastCompactedAt,
            contextOccupancyPercent = state.sessionContext?.occupancyPercent(),
            sessionUpdatedAt = session.updatedAt,
            sessionTimestampMs = session.timestampMs,
            serverGoalStatus = effectiveGoal?.status,
            serverGoalMode = effectiveGoal?.mode,
            serverGoalId = effectiveGoal?.id?.ifBlank { null },
            serverGoalUpdatedAtMs = liveGoalTs,
            lastCompletedGoalStatus = state.lastCompletedRunProgress?.goal?.status,
            lastCompletedGoalMode = state.lastCompletedRunProgress?.goal?.mode,
            lastCompletedGoalUpdatedAtMs = completedGoalTs
        )
    }
    LaunchedEffect(owner, sessionSignal) {
        controller?.observeSession(owner, sessionSignal)
    }
    LaunchedEffect(receipts) {
        val receipt = receipts.find {
            it.intent.id == submittedId && (
                it.mode == SlashReceipt.Mode.ACCEPTED ||
                    it.mode == SlashReceipt.Mode.COMPLETED ||
                    it.mode == SlashReceipt.Mode.FINISHED
                )
        }
        if (receipt != null) {
            val currentText = continuity.editorValue(state.activeDraft).text
            if (receipt.accepted && submitted == currentText) replace("")
            submitted = null
            submittedId = null
        }
    }
    val selecting = token != null && field != null && field.selection.collapsed && field.selection.end <= 1 + token.length && text.length == 1 + token.length
    val exact = if (token != null) commands.filter { it.name.equals(token, true) } else emptyList()
    val ambiguousArguments = !selecting && selected == null && exact.count { it.args == "text" } > 1
    val showList = (selecting || ambiguousArguments || (manualOpen && token != null)) && !dismissed && confirm == null
    LaunchedEffect(showList, owner, state.connMeta.online) {
        if (namespace.isNotEmpty() && controller != null &&
            shouldAutoRetrySlashSync(showList, state.connMeta.online, snapshot != null, syncStatus)
        ) {
            controller.retrySync(owner)
        }
    }
    fun available(row: SlashCommand) = row.local || (row.executable && controller != null && session.writable &&
        state.connMeta.online && syncStatus.state == SlashSyncState.READY && hint.availability != "unavailable" &&
        receipts.none { it.intent.body.optString("commandId") == row.id && it.blocksResubmit })

    fun choose(row: SlashCommand) {
        if (!available(row)) return
        if (row.local) {
            replace("")
            if (row.id == "session.model") model() else continuity.openOutline { controller?.openOutline?.invoke() }
            return
        }
        val current = snapshot ?: return
        if (row.args == "text" && (text == "/$token" || row.required && arguments.isBlank())) {
            replace("/${row.name} ")
            selectedId = row.id
            return
        }
        if (row.args == "none" && arguments.isNotBlank()) return
        confirm = SlashIntent.create(session.id, current, row, arguments)
    }

    val visibleRows = if (ambiguousArguments) exact.filter { it.args == "text" } else categorizedMatches
    val target = if (showList) visibleRows.getOrNull(index) else selected ?: exact.singleOrNull()
    val handles = token != null && (showList || target != null && (target.args == "text" || arguments.isBlank()))
    val submit: () -> Unit = {
        if (confirm == null && target != null && (showList || target.args == "text" || arguments.isEmpty())) choose(target)
    }
    val triggerDecision = resolveSlashTrigger(
        currentText = if (isSlashInput) text else if (isDraftBlank) "" else "x",
        paletteVisible = showList,
        hasAttachments = hasAttachments,
        hasBanner = hasBanner,
    )
    val onTriggerSlash: () -> Unit = {
        val liveText = continuity.editorValue(state.activeDraft).text
        when (resolveSlashTrigger(liveText, showList, hasAttachments = hasAttachments, hasBanner = hasBanner)) {
            SlashTriggerDecision.INSERT_SLASH -> {
                confirm = null
                dismissed = false
                manualOpen = true
                replace("/")
            }
            SlashTriggerDecision.EXPAND -> {
                confirm = null
                dismissed = false
                manualOpen = true
            }
            SlashTriggerDecision.COLLAPSE -> {
                confirm = null
                dismissed = true
                manualOpen = false
            }
            SlashTriggerDecision.NO_OP -> Unit
        }
    }
    BackHandler(enabled = showList || confirm != null) { confirm = null; dismissed = true; manualOpen = false }

    var collapsedGoalIds by remember(session.id) { mutableStateOf(emptySet<String>()) }
    val progressBarShowsGoal = state.runProgress?.goal != null &&
        isChatSessionRunning(state.chatStatus, state.activeSession?.status, state.runProgress)
    val unifiedGoalCardActive = true // IDEA-030: GoalTaskStatusCard renders the single unified collapsible card above composer

    val activeCompact = state.runProgress?.isCompacting == true
    val barVisible = activeCompact && controller?.visibleCompactBars?.containsValue(session.id) == true
    receipts.forEach {
        if (it.hideCompactStrip(activeCompact, barVisible)) return@forEach
        if (isGoalModeActiveReceipt(it)) {
            if (!unifiedGoalCardActive && !progressBarShowsGoal && it.intent.id !in collapsedGoalIds) {
                GoalModeStatusStrip(
                    spec = spec,
                    submitting = it.mode == SlashReceipt.Mode.BUSY,
                    dismissible = it.isDismissible,
                    night = state.nightMode,
                    palette = state.themePalette,
                    onDismiss = { collapsedGoalIds = collapsedGoalIds + it.intent.id }
                )
            }
        } else {
            val label = when (it.mode) {
                SlashReceipt.Mode.BUSY -> null
                SlashReceipt.Mode.RETRY -> stringResource(R.string.common_retry)
                SlashReceipt.Mode.CHECK -> stringResource(R.string.chat_slash_check_receipt)
                SlashReceipt.Mode.ACCEPTED, SlashReceipt.Mode.COMPLETED, SlashReceipt.Mode.FINISHED ->
                    stringResource(R.string.chat_goal_mode_hide)
            }
            SlashActionStrip(
                spec = spec,
                text = it.message,
                compactAnchor = it.compactStartedAt.ifBlank { state.runProgress?.turnStartedAt.orEmpty() }
                    .takeIf { _ -> it.isCompact && it.observedRunning && it.mode == SlashReceipt.Mode.ACCEPTED },
                action = label,
                click = {
                    if (it.isDismissible) controller?.dismiss(owner, it.intent.id)
                    else controller?.run(owner, it.intent, check = it.mode == SlashReceipt.Mode.CHECK, baseline = sessionSignal)
                },
                leadingAction = true
            )
        }
    }
    val pending = confirm?.takeIf { intent -> commands.any { it.id == intent.body.optString("commandId") &&
        it.revision == intent.body.optString("expectedEntryRevision") && available(it) } }
    SideEffect { if (confirm != null && pending == null) confirm = null }
    if (pending != null) {
        val title = if (pending.name == "compact") {
            stringResource(R.string.chat_slash_confirm_compact, session.displayTitle)
        } else {
            stringResource(R.string.chat_slash_confirm_run, session.displayTitle, pending.name)
        }
        SlashActionStrip(
            spec = spec,
            text = title,
            action = stringResource(
                if (pending.name == "compact") R.string.chat_slash_action_compact else R.string.chat_slash_action_run
            ),
            click = {
                confirm = null
                dismissed = true
                manualOpen = false
                submitted = text
                submittedId = pending.id
                controller?.run(owner, pending, baseline = sessionSignal)
            },
            cancel = { confirm = null }
        )
    }
    SlashCommandPalette(
        visible = showList,
        spec = spec,
        rows = visibleRows,
        totalCount = commands.size,
        token = token.orEmpty(),
        selected = index,
        categories = categories,
        activeCategory = activeCategory,
        onSelectCategory = { selectedCategory = it; index = 0 },
        syncStatus = syncStatus,
        hasCachedCommands = snapshot != null,
        onRetrySync = { controller?.retrySync(owner) },
        available = { available(it) },
        choose = { choose(it) },
        canSendLiteral = canSendLiteral,
        literal = sendLiteral
    )
    val keys = Modifier.onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown || !handles || e.isShiftPressed) return@onPreviewKeyEvent false
        when (e.key) {
            Key.DirectionDown -> if (showList) index = (index + 1).coerceAtMost(visibleRows.lastIndex.coerceAtLeast(0)) else return@onPreviewKeyEvent false
            Key.DirectionUp -> if (showList) index = (index - 1).coerceAtLeast(0) else return@onPreviewKeyEvent false
            Key.Escape -> { confirm = null; dismissed = true; manualOpen = false }
            Key.Enter, Key.NumPadEnter, Key.Tab -> submit()
            else -> return@onPreviewKeyEvent false
        }
        true
    }
    SlashInput(
        handlesSubmit = handles,
        submit = submit,
        keyModifier = keys,
        paletteVisible = showList,
        triggerEnabled = triggerDecision != SlashTriggerDecision.NO_OP,
        onTriggerSlash = onTriggerSlash
    )
}
