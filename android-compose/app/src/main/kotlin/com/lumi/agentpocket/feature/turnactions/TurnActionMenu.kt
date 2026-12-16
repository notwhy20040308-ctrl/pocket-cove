package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketSwitch
import java.util.LinkedHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal class TurnActionSnapshotCache {
    private data class Key(val sessionId: String, val anchor: TurnActionAnchor)
    private data class Cached(val signal: TurnActionRefreshSignal, val snapshot: TurnActionSnapshot)
    private class Entry(var read: Long = 0, var cached: Cached? = null)
    private var nextRead = 0L
    private val entries = object : LinkedHashMap<Key, Entry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Entry>?): Boolean = size > 48
    }

    @Synchronized
    fun peek(
        sessionId: String, anchor: TurnActionAnchor,
        refreshKey: TurnActionRefreshSignal?, platformAgent: String?
    ): TurnActionSnapshot? = entries[Key(sessionId, anchor)]?.cached?.takeIf {
        (refreshKey == null || it.signal == refreshKey) &&
            (platformAgent == null || it.signal.platformAgent == platformAgent)
    }?.snapshot

    @Synchronized
    fun begin(sessionId: String, anchor: TurnActionAnchor): Long =
        (++nextRead).also { entries.getOrPut(Key(sessionId, anchor), ::Entry).read = it }

    @Synchronized
    fun isCurrent(sessionId: String, anchor: TurnActionAnchor, read: Long): Boolean =
        entries[Key(sessionId, anchor)]?.read == read

    @Synchronized
    fun finish(
        sessionId: String, anchor: TurnActionAnchor, reading: Long,
        snapshot: TurnActionSnapshot, signal: TurnActionRefreshSignal
    ): Boolean {
        val entry = entries[Key(sessionId, anchor)] ?: return false
        if (entry.read != reading) return false
        entry.cached = Cached(signal, snapshot)
        return true
    }
}

internal class TurnActionHost(
    val client: TurnActionClient,
    private val currentRefresh: () -> TurnActionRefreshSignal? = { null },
    private val findReceipt: (Boolean) -> (() -> Unit)? = { null },
    val cache: TurnActionSnapshotCache = TurnActionSnapshotCache(),
    private val onSelect: (TurnActionConfirmation) -> Unit
) {
    fun pendingReceipt(forSelection: Boolean = false): (() -> Unit)? = findReceipt(forSelection)

    fun select(selection: String, refreshKey: TurnActionRefreshSignal): Boolean {
        val live = currentRefresh()
        if (live != refreshKey) return false
        val confirmation = TurnActionConfirmation(selection, refreshKey)
        if (!confirmation.allowsSubmission(live)) return false
        onSelect(confirmation)
        return true
    }

    fun peek(
        sessionId: String, messageId: String?, refreshKey: TurnActionRefreshSignal? = null, platformAgent: String? = null
    ): TurnActionSnapshot? = cache.peek(sessionId, TurnActionAnchor(messageId = messageId), refreshKey, platformAgent)

    fun rememberSnapshot(
        sessionId: String, messageId: String?, snapshot: TurnActionSnapshot, refreshKey: TurnActionRefreshSignal
    ) {
        val anchor = TurnActionAnchor(messageId = messageId)
        cache.finish(sessionId, anchor, cache.begin(sessionId, anchor), snapshot, refreshKey)
    }
}
internal val LocalTurnActions = staticCompositionLocalOf<TurnActionHost?> { null }

private enum class TurnActionRowPhase { LOADING, READY, ERROR }

@Composable
internal fun TurnBubbleActionItems(
    sessionId: String,
    node: PocketModels.TurnNode,
    mapData: PocketModels.ConversationMapData?,
    paper: Boolean = false,
    refreshKey: TurnActionRefreshSignal,
    onEditResendCoveredChanged: ((Boolean) -> Unit)? = null,
    dismiss: () -> Unit
) {
    val target = resolveTurnActionTarget(sessionId, node, mapData)
    if (target !is TurnActionTargetResolution.Resolved) {
        SideEffect { onEditResendCoveredChanged?.invoke(node.role == "user") }
        val label = if (target == TurnActionTargetResolution.MissingTurnId) R.string.turn_actions_target_missing_turn_id
            else R.string.turn_actions_target_not_found
        TurnActionNoticeText(stringResource(label))
        return
    }

    val source = TurnActionSource(node.id, node.role)
    val rows = rememberTurnActionRows(sessionId, target.anchor, refreshKey, dismiss, source)
    if (rows == null) {
        SideEffect { onEditResendCoveredChanged?.invoke(false) }
        return
    }
    val turnId = target.anchor.turnId
    val candidates = turnId?.let { rows.freshSnapshot?.candidatesFor(it) }.orEmpty()
    if (candidates.isEmpty()) {
        SideEffect { onEditResendCoveredChanged?.invoke(rows.coversEditResend) }
        ScopedTurnActionRows(rows, paper)
        return
    }

    val clicked = target.clickedUserMessageId
    if (clicked != null) {
        if (candidates.any { it.messageId == clicked }) {
            ChosenTurnActionRows(sessionId, TurnActionAnchor(turnId, clicked), source, paper, refreshKey,
                onEditResendCoveredChanged, dismiss)
        } else {
            SideEffect { onEditResendCoveredChanged?.invoke(true) }
            TurnActionNoticeText(stringResource(R.string.turn_actions_target_not_found))
        }
    } else {
        key(refreshKey, candidates) {
            val skinTokens = LocalUiSkinTokens.current
            rows.accessBlock?.let { TurnActionNoticeText(stringResource(it.reasonRes)) }
            TurnActionCandidatePicker(
                sessionId = sessionId,
                candidates = candidates.withLocalLabels(sessionId, mapData),
                source = source,
                paper = paper,
                pillShape = skinTokens.shapes.chip,
                refreshKey = refreshKey,
                onEditResendCoveredChanged = onEditResendCoveredChanged,
                dismiss = dismiss
            )
        }
    }
}

@Composable
private fun ChosenTurnActionRows(
    sessionId: String, anchor: TurnActionAnchor, source: TurnActionSource, paper: Boolean, refreshKey: TurnActionRefreshSignal,
    onEditResendCoveredChanged: ((Boolean) -> Unit)?, dismiss: () -> Unit
) {
    val rows = rememberTurnActionRows(sessionId, anchor, refreshKey, dismiss, source = source) ?: return
    SideEffect { onEditResendCoveredChanged?.invoke(rows.coversEditResend) }
    ScopedTurnActionRows(rows, paper)
}

@Composable
private fun ScopedTurnActionRows(rows: TurnActionRowsState, paper: Boolean) {
    if (rows.targetUnconfirmed) {
        TurnActionNoticeText(stringResource(R.string.turn_actions_target_not_found))
    }
    if (rows.capabilities.isEmpty()) {
        rows.accessBlock?.let { TurnActionNoticeText(stringResource(it.reasonRes)) }
    }
    TurnActionRows(rows, paper)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TurnActionCandidatePicker(
    sessionId: String,
    candidates: List<TurnActionUserCandidate>,
    source: TurnActionSource,
    paper: Boolean,
    pillShape: androidx.compose.ui.graphics.Shape,
    refreshKey: TurnActionRefreshSignal,
    onEditResendCoveredChanged: ((Boolean) -> Unit)?,
    dismiss: () -> Unit
) {
    var selectedId by remember(sessionId, candidates.map { it.messageId }) { mutableStateOf<String?>(null) }
    val selected = candidates.firstOrNull { it.messageId == selectedId }
    val labels = candidates.map { candidate ->
        val text = PocketModels.truncate(candidate.previewText.replace('\n', ' ').trim(), 26)
        listOf(candidate.reference, text).filter { it.isNotBlank() }.joinToString(" · ")
    }
    val labelCounts = labels.groupingBy { it }.eachCount()
    if (selected == null) {
        SideEffect { onEditResendCoveredChanged?.invoke(false) }
    }
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val accent = skinTokens.colors.accent
    val mutedInk = skinTokens.colors.inkSecondary
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = stringResource(R.string.turn_actions_pick_user_input, candidates.size),
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = mutedInk
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().selectableGroup()
        ) {
            candidates.forEachIndexed { idx, candidate ->
                val isSelected = candidate.messageId == selected?.messageId
                val fallbackLabel = stringResource(R.string.turn_actions_user_input_fallback, idx + 1)
                val preview = labels[idx]
                val label = when {
                    preview.isBlank() -> "$fallbackLabel · ${candidate.messageId.takeLast(16)}"
                    labelCounts.getValue(preview) > 1 -> "$fallbackLabel · $preview"
                    else -> preview
                }
                val fg = if (isSelected) accent else skinTokens.colors.inkPrimary.copy(alpha = 0.84f)
                val chipMod = with(surfaceProvider) {
                    Modifier
                        .heightIn(min = 30.dp)
                        .controlPillSurface(
                            tokens = skinTokens,
                            shape = pillShape,
                            active = isSelected,
                            tint = accent,
                        )
                        .selectable(selected = isSelected, enabled = refreshKey.accessBlock == null, role = Role.RadioButton) {
                            selectedId = candidate.messageId
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                }
                Box(
                    modifier = chipMod,
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = label,
                        fontSize = 11.5.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (selected != null) {
            ChosenTurnActionRows(
                sessionId = sessionId,
                anchor = TurnActionAnchor(selected.turnId, selected.messageId),
                source = source,
                paper = paper,
                refreshKey = refreshKey,
                onEditResendCoveredChanged = onEditResendCoveredChanged,
                dismiss = dismiss
            )
        }
    }
}

@Composable
private fun TurnActionNoticeText(text: String) {
    val skinTokens = LocalUiSkinTokens.current
    Text(
        text = text,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        color = skinTokens.colors.inkSecondary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TurnActionItems(
    sessionId: String,
    messageId: String?,
    paper: Boolean = false,
    refreshKey: TurnActionRefreshSignal,
    onEditResendCoveredChanged: ((Boolean) -> Unit)? = null,
    dismiss: () -> Unit
) {
    val state = rememberTurnActionRows(sessionId, TurnActionAnchor(messageId = messageId), refreshKey, dismiss)
    SideEffect { onEditResendCoveredChanged?.invoke(state?.coversEditResend == true) }
    val pendingReceipt = LocalTurnActions.current?.pendingReceipt()
    if (messageId == null && pendingReceipt != null) {
        AdaptiveDropdownMenuItem(stringResource(R.string.turn_actions_open_pending), {
            pendingReceipt()
            dismiss()
        })
    }
    if (state == null) return
    if (messageId == null) {
        SessionTurnActionMenuItems(state, paper)
    } else {
        TurnActionRows(state, paper)
    }
}

@Composable
private fun SessionTurnActionMenuItems(state: TurnActionRowsState, @Suppress("UNUSED_PARAMETER") paper: Boolean) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val pillShape = skinTokens.shapes.chip
    if (state.capabilities.isNotEmpty()) {
        val ink = skinTokens.colors.inkPrimary
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (capability in state.capabilities) {
                val enabled = state.selectionEnabled && capability.available
                val itemMod = with(surfaceProvider) {
                    Modifier
                        .weight(1f)
                        .heightIn(min = 32.dp)
                        .controlPillSurface(
                            tokens = skinTokens,
                            shape = pillShape,
                            active = false,
                            tint = skinTokens.colors.accent,
                        )
                        .clickable(enabled = enabled) { state.select(capability.action) }
                        .padding(horizontal = 6.dp, vertical = 5.dp)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = itemMod,
                ) {
                    Text(
                        text = stringResource(capability.action.label),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = ink.copy(alpha = if (enabled) 0.92f else 0.38f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
    if (state.loadError != null) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            state.loadError.let { TurnActionLoadErrorRow(it, pillShape, state.retry) }
        }
    }
}

@Composable
private fun turnActionUnavailableSummary(state: TurnActionRowsState): String? {
    state.accessBlock?.let { return stringResource(it.reasonRes) }
    if (state.capabilities.isEmpty()) return null
    val ctx = LocalContext.current
    return formatTurnActionUnavailableSummary(
        capabilities = state.capabilities,
        labelOf = { ctx.getString(it.label) },
        genericReason = ctx.getString(R.string.turn_actions_unavailable_generic),
        formatAll = { reason -> ctx.getString(R.string.turn_actions_unavailable_all, reason) },
        formatItem = { labels, reason ->
            ctx.getString(R.string.turn_actions_unavailable_item, labels, reason)
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TurnActionRows(state: TurnActionRowsState, @Suppress("UNUSED_PARAMETER") paper: Boolean) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val bubbleCapabilities = state.capabilities
    val loadError = state.loadError
    val pillShape = skinTokens.shapes.chip
    val rowPhase = when {
        bubbleCapabilities.isNotEmpty() -> TurnActionRowPhase.READY
        state.waiting -> TurnActionRowPhase.LOADING
        loadError != null -> TurnActionRowPhase.ERROR
        else -> TurnActionRowPhase.LOADING
    }

    // Reserve a single compact 34dp horizontal row from frame 0 so async capability loading
    // crossfades in place instead of making the sheet jump taller mid-entrance.
    AnimatedVisibility(
        visible = state.waiting || bubbleCapabilities.isNotEmpty() || loadError != null,
        enter = fadeIn(tween(180)) + expandVertically(tween(220)),
        exit = fadeOut(tween(150)) + shrinkVertically(tween(180))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .heightIn(min = 34.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Crossfade(
                targetState = rowPhase,
                animationSpec = tween(durationMillis = 220),
                label = "turnActionRowFade"
            ) { phase ->
                when (phase) {
                    TurnActionRowPhase.LOADING -> {
                        var showSlowRetry by remember(state) { mutableStateOf(false) }
                        LaunchedEffect(state) {
                            showSlowRetry = false
                            kotlinx.coroutines.delay(2200L)
                            showSlowRetry = true
                        }
                        val loadingMod = with(surfaceProvider) {
                            Modifier
                                .height(34.dp)
                                .controlPillSurface(
                                    tokens = skinTokens,
                                    shape = pillShape,
                                    active = false,
                                    tint = skinTokens.colors.accent,
                                )
                                .padding(horizontal = 12.dp)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                modifier = loadingMod,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(13.dp),
                                    strokeWidth = 1.6.dp,
                                    color = skinTokens.colors.inkSecondary,
                                )
                                Text(
                                    text = stringResource(R.string.turn_actions_loading_status),
                                    fontSize = 12.sp,
                                    color = skinTokens.colors.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (showSlowRetry) {
                                val retryMod = with(surfaceProvider) {
                                    Modifier
                                        .height(34.dp)
                                        .controlPillSurface(
                                            tokens = skinTokens,
                                            shape = pillShape,
                                            active = true,
                                            tint = skinTokens.colors.accent,
                                        )
                                        .clickable(role = Role.Button, onClick = state.retry)
                                        .padding(horizontal = 12.dp)
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = retryMod,
                                ) {
                                    Text(
                                        text = stringResource(R.string.turn_actions_retry_load),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = skinTokens.colors.accent,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    TurnActionRowPhase.ERROR -> {
                        TurnActionLoadErrorRow(
                            error = loadError.orEmpty(),
                            pillShape = pillShape,
                            onRetry = state.retry
                        )
                    }

                    TurnActionRowPhase.READY -> {
                        val unavailableSummary = turnActionUnavailableSummary(state)
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                bubbleCapabilities.forEach { capability ->
                                    val action = capability.action
                                    val enabled = state.selectionEnabled && capability.available
                                    val select = { state.select(action) }
                                    val semanticTint = if (action == TurnAction.rollbackTurn) {
                                        skinTokens.colors.warn
                                    } else {
                                        skinTokens.colors.accent
                                    }
                                    val tint = if (enabled) {
                                        semanticTint
                                    } else {
                                        skinTokens.colors.inkSecondary.copy(alpha = 0.65f)
                                    }
                                    val chipMod = with(surfaceProvider) {
                                        Modifier
                                            .height(34.dp)
                                            .chipSurface(
                                                tokens = skinTokens,
                                                tint = semanticTint,
                                                selected = enabled,
                                            )
                                            .then(
                                                if (enabled) {
                                                    Modifier.clickable(onClick = select)
                                                } else {
                                                    Modifier.semantics { disabled() }
                                                }
                                            )
                                            .padding(horizontal = 12.dp)
                                    }
                                    Row(
                                        modifier = chipMod,
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        when (action) {
                                            TurnAction.retryTurn -> TurnRetryIcon(tint)
                                            TurnAction.editAndResend -> TurnEditIcon(tint)
                                            TurnAction.rollbackTurn -> TurnRollbackIcon(tint)
                                            TurnAction.resetSession -> TurnRetryIcon(tint)
                                        }
                                        Text(
                                            text = stringResource(action.label),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = tint
                                        )
                                    }
                                }
                            }
                            if (!unavailableSummary.isNullOrBlank()) {
                                Text(
                                    text = unavailableSummary,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = skinTokens.colors.inkSecondary
                                )
                            }
                            val refreshErr = loadError
                            if (!refreshErr.isNullOrBlank()) {
                                TurnActionLoadErrorRow(
                                    error = refreshErr,
                                    pillShape = pillShape,
                                    onRetry = state.retry
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TurnActionLoadErrorRow(
    error: String,
    pillShape: androidx.compose.ui.graphics.Shape,
    onRetry: () -> Unit
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val retryTint = skinTokens.colors.accent
    val retryMod = with(surfaceProvider) {
        Modifier
            .height(28.dp)
            .controlPillSurface(
                tokens = skinTokens,
                shape = pillShape,
                active = true,
                tint = retryTint,
            )
            .clickable(onClick = onRetry)
            .padding(horizontal = 10.dp)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = stringResource(R.string.turn_actions_load_failed, error),
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = skinTokens.colors.danger.copy(alpha = 0.90f),
            modifier = Modifier.weight(1f)
        )
        Row(
            modifier = retryMod,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TurnRetryIcon(retryTint)
            Text(
                text = stringResource(R.string.turn_actions_retry_load),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = retryTint
            )
        }
    }
}

@Composable
internal fun ProvideTurnActions(
    sessionId: String, client: TurnActionClient, night: Boolean, palette: String,
    refreshSignal: TurnActionRefreshSignal,
    finished: (JSONObject) -> Unit,
    confirmationState: TurnActionConfirmationState = remember(sessionId) { TurnActionConfirmationState() },
    readCurrentRefresh: (() -> TurnActionRefreshSignal?)? = null,
    content: @Composable () -> Unit
) {
    val latestSignal by rememberUpdatedState(refreshSignal)
    val latestRead by rememberUpdatedState(readCurrentRefresh)
    val currentRefresh = remember {
        { latestRead.let { read -> if (read == null) latestSignal else read() } }
    }
    val host = remember(client, sessionId, confirmationState) {
        TurnActionHost(
            client, currentRefresh,
            findReceipt = { forSelection ->
                if (confirmationState.hidden && confirmationState.current?.sessionId == sessionId &&
                    confirmationState.current?.hasAttempt == true && (!forSelection || confirmationState.blocksSelection)
                ) confirmationState::reopen else null
            },
            cache = confirmationState.snapshotCache,
            onSelect = confirmationState::select
        )
    }
    CompositionLocalProvider(LocalTurnActions provides host, content = content)
    val confirmation = confirmationState.current ?: return
    if (confirmation.sessionId != sessionId) return
    SideEffect { confirmation.expireIfOutdated(refreshSignal) }
    LaunchedEffect(confirmation, confirmation.settledResult) {
        val result = confirmation.settledResult ?: return@LaunchedEffect
        if (!confirmation.receiptOnly && confirmationState.current === confirmation) {
            confirmationState.current = null
            finished(result)
        }
    }
    if (confirmationState.hidden) return
    key(confirmation) {
        val action = confirmation.action
        val snapshot = confirmation.snapshot
        val ctx = LocalContext.current
        val colors = rememberUiSkinTokens(night, palette)
        val canRevertResend = confirmation.canRevertResend
        val hasFileReverts = confirmation.hasFileReverts
        val isMultiInput = confirmation.isMultiInput
        val willRevertNow = confirmation.willRevertNow
        val hasMultiInputLossWarning = confirmation.hasMultiInputLossWarning
        val accessBlock = refreshSignal.accessBlock
        val editsUnlocked = { confirmation.body == null && !confirmation.busy }
        val canEdit = editsUnlocked() && !confirmation.expired && accessBlock == null
        val dismiss = { confirmationState.dismiss(confirmation) }

        DisposableEffect(confirmation) {
            onDispose { confirmation.discardUnclaimedWork() }
        }
        val work = confirmation.work
        LaunchedEffect(work) {
            if (work == null || !work.claim()) return@LaunchedEffect
            val owner = coroutineContext
            // Let a POST already handed to the transport record its result, even if this dialog
            // remounts. The original owner must still be active before any new POST can start.
            withContext(NonCancellable + Dispatchers.IO) {
                val stillCurrent = {
                    owner.isActive && !confirmationState.hidden &&
                        confirmationState.current === confirmation && confirmation.work === work
                }
                try {
                    if (!stillCurrent()) return@withContext
                    when (work.kind) {
                        TurnActionWorkKind.SUBMIT ->
                            client.submitConfirmed(confirmation, currentRefresh, stillCurrent)?.let(confirmation::recordReceipt)
                        TurnActionWorkKind.CHECK_RECEIPT ->
                            if (currentRefresh()?.online == true) confirmation.recordReceipt(client.lookupReceipt(confirmation))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: PocketHttp.WriteNotAuthorized) {
                    confirmation.expireForChangedSource()
                } catch (e: TurnActionContractUnavailable) {
                    confirmation.recordError(ctx.getString(R.string.turn_actions_native_gateway_required))
                } catch (e: Exception) {
                    confirmation.recordError(PocketErrorHumanizer.format(e, context = ctx))
                } finally {
                    confirmation.finishWork(work)
                }
            }
        }

        val surfaceProvider = LocalUiSurfaceProvider.current
        val skinTokens = colors
        val dialogBg = if (skinTokens.colors.modalBg.alpha >= 0.99f) {
            skinTokens.colors.modalBg
        } else {
            skinTokens.colors.modalBg.copy(alpha = 0.96f)
        }
        val dialogFills = listOf(dialogBg)
        fun readable(preferred: Color) = ContrastGuard.surfaceInk(
            preferred.compositeOver(dialogBg), skinTokens.colors.inkPrimary, dialogFills, minRatio = 7.0
        )
        val supportingInk = readable(skinTokens.colors.inkSecondary)
        val dangerColor = readable(skinTokens.colors.danger)
        val confirmColor = if (
            action == TurnAction.rollbackTurn ||
            action == TurnAction.resetSession ||
            (willRevertNow && hasFileReverts) ||
            hasMultiInputLossWarning
        ) {
            dangerColor
        } else {
            readable(skinTokens.colors.accent)
        }
        val chipShape = skinTokens.shapes.chip
        LocalizedAlertDialog(
            onDismissRequest = dismiss,
            shape = skinTokens.shapes.dialog,
            containerColor = dialogBg, textContentColor = skinTokens.colors.inkPrimary, titleContentColor = skinTokens.colors.inkPrimary,
            title = { Text(stringResource(action.label), color = skinTokens.colors.inkPrimary, fontFamily = skinTokens.typography.titleFont) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (action) {
                        TurnAction.editAndResend -> {
                            if (snapshot.turnInputs.size > 1) {
                                Text(
                                    text = stringResource(R.string.turn_edit_draft_picker_label),
                                    color = skinTokens.colors.inkSecondary,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    snapshot.turnInputs.forEachIndexed { idx, draft ->
                                        val active = idx == confirmation.selectedDraftIndex
                                        val label = if (idx == 0) {
                                            stringResource(R.string.turn_edit_draft_primary)
                                        } else {
                                            stringResource(R.string.turn_edit_draft_followup, draft.index)
                                        }
                                        val fg = if (active) readable(skinTokens.colors.accent) else supportingInk
                                        val draftChipMod = with(surfaceProvider) {
                                            Modifier
                                                .controlPillSurface(
                                                    tokens = skinTokens,
                                                    shape = chipShape,
                                                    active = active,
                                                    tint = skinTokens.colors.accent,
                                                )
                                                .clickable(enabled = canEdit) {
                                                    if (editsUnlocked()) {
                                                        confirmation.selectedDraftIndex = idx
                                                        confirmation.edited = draft.text
                                                    }
                                                }
                                                .padding(horizontal = 9.dp, vertical = 4.dp)
                                        }
                                        Box(modifier = draftChipMod) {
                                            Text(
                                                text = label,
                                                fontSize = 11.5.sp,
                                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                                color = fg
                                            )
                                        }
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = confirmation.edited,
                                onValueChange = { if (editsUnlocked()) confirmation.edited = it },
                                enabled = canEdit,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = colors.colors.accent,
                                    unfocusedBorderColor = colors.colors.divider,
                                    focusedTextColor = colors.colors.inkPrimary,
                                    unfocusedTextColor = colors.colors.inkPrimary,
                                    cursorColor = colors.colors.accent
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (canRevertResend) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = canEdit) {
                                            if (editsUnlocked()) confirmation.revertOriginal = !confirmation.revertOriginal
                                        }
                                        .padding(top = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(R.string.turn_edit_revert_toggle),
                                        color = colors.colors.inkPrimary,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                                    )
                                    PocketSwitch(
                                        checked = confirmation.revertOriginal,
                                        onCheckedChange = { if (editsUnlocked()) confirmation.revertOriginal = it },
                                        enabled = canEdit,
                                        accentColor = colors.colors.accent,
                                    )
                                }
                            }
                            val hintText = when {
                                !canRevertResend || !confirmation.revertOriginal -> stringResource(R.string.turn_edit_append_hint)
                                isMultiInput && hasFileReverts -> stringResource(
                                    R.string.turn_edit_revert_multi_files_hint,
                                    snapshot.userInputCount,
                                    snapshot.fileChanges.size
                                )
                                isMultiInput -> stringResource(R.string.turn_edit_revert_multi_hint, snapshot.userInputCount)
                                hasFileReverts -> stringResource(R.string.turn_edit_revert_files_hint, snapshot.fileChanges.size)
                                else -> stringResource(R.string.turn_edit_revert_hint)
                            }
                            Text(
                                text = hintText,
                                color = if (willRevertNow && hasFileReverts) dangerColor else supportingInk,
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (hasMultiInputLossWarning) {
                                TurnMultiInputLossWarningCard(
                                    title = stringResource(R.string.turn_multi_input_loss_title, snapshot.userInputCount),
                                    body = stringResource(
                                        R.string.turn_multi_input_loss_edit_body,
                                        snapshot.userInputCount,
                                        (snapshot.userInputCount - 1).coerceAtLeast(1)
                                    ),
                                    dangerColor = dangerColor,
                                    tokens = skinTokens
                                )
                            }
                            if (willRevertNow && hasFileReverts) {
                                TurnRevertFileList(snapshot.fileChanges, dangerColor, supportingInk)
                            }
                        }
                        TurnAction.rollbackTurn -> {
                            Text(
                                text = when {
                                    isMultiInput && hasFileReverts -> stringResource(
                                        R.string.turn_confirm_rollback_multi_files,
                                        snapshot.userInputCount,
                                        snapshot.fileChanges.size
                                    )
                                    isMultiInput -> stringResource(R.string.turn_confirm_rollback_multi, snapshot.userInputCount)
                                    hasFileReverts -> stringResource(R.string.turn_confirm_rollback_files, snapshot.fileChanges.size)
                                    else -> stringResource(R.string.turn_confirm_rollback)
                                },
                                color = if (hasFileReverts) dangerColor else supportingInk
                            )
                            if (hasMultiInputLossWarning) {
                                TurnMultiInputLossWarningCard(
                                    title = stringResource(R.string.turn_multi_input_loss_title, snapshot.userInputCount),
                                    body = stringResource(
                                        R.string.turn_multi_input_loss_rollback_body,
                                        snapshot.userInputCount
                                    ),
                                    dangerColor = dangerColor,
                                    tokens = skinTokens
                                )
                            }
                            if (hasFileReverts) {
                                TurnRevertFileList(snapshot.fileChanges, dangerColor, supportingInk)
                            }
                        }
                        TurnAction.resetSession -> Text(stringResource(R.string.turn_confirm_reset), color = supportingInk)
                        TurnAction.retryTurn -> {
                            val hintText = when {
                                !canRevertResend -> stringResource(R.string.turn_requeue)
                                hasFileReverts -> stringResource(R.string.turn_retry_revert_files_hint, snapshot.fileChanges.size)
                                else -> stringResource(R.string.turn_retry_revert_hint)
                            }
                            Text(
                                text = hintText,
                                color = if (canRevertResend && hasFileReverts) dangerColor else supportingInk
                            )
                            if (canRevertResend && hasFileReverts) {
                                TurnRevertFileList(snapshot.fileChanges, dangerColor, supportingInk)
                            }
                        }
                    }
                    accessBlock?.let { Text(stringResource(it.reasonRes), color = supportingInk) }
                    if (confirmation.result == null && (confirmation.expired || confirmation.retryWindowClosed)) {
                        val reason = when {
                            confirmation.rollbackPlanChanged -> R.string.turn_actions_rollback_plan_changed
                            confirmation.hasAttempt -> R.string.turn_actions_previous_confirmation_expired
                            else -> R.string.turn_actions_selection_expired
                        }
                        Text(stringResource(reason), color = supportingInk)
                    }
                    confirmation.receipt?.let { receipt ->
                        val status = when (receipt.state) {
                            TurnActionReceiptState.UNKNOWN -> R.string.turn_actions_receipt_unknown
                            TurnActionReceiptState.MISSING -> if (confirmation.canReselectAfterMissing)
                                R.string.turn_actions_receipt_missing_reselect else R.string.turn_actions_receipt_missing
                            TurnActionReceiptState.ACCEPTED -> R.string.turn_actions_receipt_accepted
                            TurnActionReceiptState.EXECUTING -> R.string.turn_actions_receipt_executing
                            TurnActionReceiptState.REJECTED -> R.string.turn_actions_receipt_rejected
                            TurnActionReceiptState.COMPLETED -> R.string.turn_actions_receipt_completed
                        }
                        Text(stringResource(status), color = supportingInk)
                        if (confirmation.hasAttempt) {
                            SelectionContainer {
                                Text(
                                    stringResource(R.string.turn_actions_operation_reference, confirmation.operationId),
                                    color = supportingInk
                                )
                            }
                        }
                        receipt.reason?.takeIf { it.isNotBlank() }?.let { Text(it, color = dangerColor) }
                    }
                    if (confirmation.error.isNotBlank()) Text(confirmation.error, color = dangerColor)
                }
            },
            dismissButton = {
                if (confirmation.result == null && confirmation.hasAttempt && !confirmation.busy && !canEdit) {
                    PocketButton(
                        text = stringResource(R.string.turn_actions_discard_receipt),
                        onClick = { confirmationState.discard(confirmation) },
                        tone = PocketButtonTone.GHOST,
                        compact = true,
                        accentColor = if (confirmation.needsReceipt) dangerColor else supportingInk,
                    )
                }
                TextButton(
                    onClick = dismiss,
                    enabled = !confirmation.busy,
                    colors = ButtonDefaults.textButtonColors(contentColor = supportingInk)
                ) {
                    Text(stringResource(if (confirmation.hasAttempt) R.string.common_close else android.R.string.cancel))
                }
            },
            confirmButton = confirm@{
                if (confirmation.result != null) return@confirm
                val canSubmit = confirmation.allowsSubmission(refreshSignal)
                val checkReceipt = confirmation.hasAttempt && !canSubmit
                val kind = if (checkReceipt) TurnActionWorkKind.CHECK_RECEIPT else TurnActionWorkKind.SUBMIT
                TextButton(
                    onClick = { confirmation.schedule(kind, currentRefresh()) },
                    enabled = !confirmation.busy && refreshSignal.online && (checkReceipt || canSubmit && confirmation.validText),
                    colors = ButtonDefaults.textButtonColors(contentColor = confirmColor)
                ) {
                    val label = when {
                        confirmation.sending -> R.string.turn_submitting
                        confirmation.busy -> R.string.turn_actions_checking_receipt
                        checkReceipt -> R.string.turn_actions_check_receipt
                        confirmation.hasAttempt -> R.string.turn_actions_retry_same
                        hasMultiInputLossWarning && action == TurnAction.rollbackTurn -> R.string.turn_confirm_rollback_multi_cta
                        hasMultiInputLossWarning && action == TurnAction.editAndResend -> R.string.turn_confirm_edit_multi_cta
                        else -> android.R.string.ok
                    }
                    Text(stringResource(label))
                }
            }
        )
    }
}

@Composable
private fun TurnMultiInputLossWarningCard(
    title: String,
    body: String,
    dangerColor: Color,
    tokens: UiSkinTokens
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val cardMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurfaceWithNote(
                tokens = tokens,
                elevated = false,
                accentEdge = dangerColor,
                shape = tokens.shapes.card,
                note = true,
            )
            .padding(horizontal = 10.dp, vertical = 8.dp)
    }
    Column(
        modifier = cardMod,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = "⚠ $title",
            color = dangerColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 16.sp
        )
        Text(
            text = body,
            color = tokens.colors.inkPrimary.copy(alpha = 0.87f),
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
    }
}

@Composable
private fun TurnRevertFileList(files: List<RollbackFileChange>, accent: Color, muted: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.padding(top = 2.dp)) {
        files.take(6).forEach { file ->
            Text(
                text = "• ${file.path} (${file.action})",
                color = accent,
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace
            )
        }
        if (files.size > 6) {
            Text(
                text = stringResource(R.string.turn_file_more, files.size),
                color = muted,
                fontSize = 11.sp
            )
        }
    }
}
