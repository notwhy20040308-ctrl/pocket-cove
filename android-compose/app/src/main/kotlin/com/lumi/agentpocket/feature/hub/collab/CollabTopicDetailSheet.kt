package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CollabTopicDetailSheet(
    summary: CollabTopicSummary,
    collabOffline: Boolean,
    night: Boolean,
    palette: String,
    actions: HubSheetActions,
    onJumpToAnchor: (CollabJumpTarget) -> Unit,
    onDismiss: () -> Unit,
) {
    val theme = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    var detail by remember(summary.id) { mutableStateOf<CollabTopicDetail?>(null) }
    var loadingDetail by remember(summary.id) { mutableStateOf(true) }
    var detailError by remember(summary.id) { mutableStateOf<String?>(null) }
    var reloadNonce by remember(summary.id) { mutableStateOf(0) }
    var showHistory by remember(summary.id) { mutableStateOf(false) }
    var showNewDecision by remember(summary.id) { mutableStateOf(false) }
    var newDecisionScope by remember(summary.id) { mutableStateOf("") }
    var newDecisionSummary by remember(summary.id) { mutableStateOf("") }
    var noteDraft by remember(summary.id) { mutableStateOf("") }
    var rejectingHandoff by remember(summary.id) { mutableStateOf<CollabHandoff?>(null) }
    var customResolvingConflict by remember(summary.id) { mutableStateOf<CollabConflictScope?>(null) }
    var withdrawingDecision by remember(summary.id) { mutableStateOf<CollabDecision?>(null) }

    LaunchedEffect(summary.id, reloadNonce) {
        loadingDetail = true
        detailError = null
        actions.onLoadCollabDetail(summary.id) { loaded, err ->
            if (loaded != null) {
                detail = loaded
                detailError = null
            } else {
                detailError = err
            }
            loadingDetail = false
        }
    }

    val activeSummary = detail?.summary ?: summary
    val writesEnabled = !collabOffline
    val canResolve = writesEnabled && activeSummary.can("conflict_resolve")
    val canSetDecision = writesEnabled && activeSummary.can("decision_set")
    val canWithdrawDecision = writesEnabled && activeSummary.can("decision_withdraw")
    val canAccept = writesEnabled && activeSummary.can("handoff_accept")
    val canReject = writesEnabled && activeSummary.can("handoff_reject")
    val canNote = writesEnabled && activeSummary.can("note")

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        cornerRadius = 28.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HubComposerHeader(
                title = activeSummary.title,
                theme = theme,
                night = night,
                badgeText = activeSummary.linkedBadge() ?: activeSummary.id,
                badgeColor = if (activeSummary.effectiveHasConflict) theme.colors.danger else theme.colors.accent,
                badgeMonospace = true,
                onDismiss = onDismiss,
            )

            if (collabOffline) {
                CollabOfflineBanner(
                    loading = loadingDetail,
                    theme = theme,
                    onRetry = { reloadNonce++ },
                )
            } else if (!detailError.isNullOrBlank()) {
                Text(
                    text = detailError.orEmpty(),
                    fontSize = 11.5.sp,
                    color = theme.colors.warn,
                    maxLines = 2,
                )
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (loadingDetail && detail == null) {
                    item("loading") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 1.6.dp,
                                color = theme.colors.accent,
                            )
                            Text(
                                text = stringResource(R.string.hub_collab_loading_detail),
                                fontSize = 12.sp,
                                color = theme.colors.inkSecondary,
                            )
                        }
                    }
                }

                // 1. Conflicts needing director ruling
                if (activeSummary.conflictScopes.isNotEmpty()) {
                    item("conflicts_section") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.hub_collab_section_conflicts_fmt, activeSummary.conflictScopes.size),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = theme.colors.danger,
                            )
                            activeSummary.conflictScopes.forEach { conflict ->
                                CollabConflictResolutionCard(
                                    conflict = conflict,
                                    canResolve = canResolve,
                                    night = night,
                                    theme = theme,
                                    onKeepHead = {
                                        actions.onResolveCollabConflict(
                                            activeSummary.id,
                                            conflict.scopeKey,
                                            conflict.headEntryId,
                                            conflict.candidates.map { it.entryId },
                                            conflict.headEntryId,
                                            conflict.headSummary,
                                        ) { ok -> if (ok) reloadNonce++ }
                                    },
                                    onPickCandidate = { candidate ->
                                        actions.onResolveCollabConflict(
                                            activeSummary.id,
                                            conflict.scopeKey,
                                            conflict.headEntryId,
                                            conflict.candidates.map { it.entryId },
                                            candidate.entryId,
                                            candidate.summary,
                                        ) { ok -> if (ok) reloadNonce++ }
                                    },
                                    onWriteCustom = { customResolvingConflict = conflict },
                                )
                            }
                        }
                    }
                }

                // 2. Active Decisions + Expandable History
                item("decisions_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.hub_collab_section_confirmed_fmt, activeSummary.activeDecisions.size),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = theme.colors.inkPrimary,
                            )
                            if (canSetDecision) {
                                HubActionChip(
                                    label = stringResource(R.string.hub_collab_add_decision_cta),
                                    color = theme.colors.accent,
                                    night = night,
                                    tokens = theme,
                                    onClick = { showNewDecision = !showNewDecision },
                                )
                            }
                        }

                        if (showNewDecision && canSetDecision) {
                            val inputMod = with(surfaceProvider) {
                                Modifier
                                    .fillMaxWidth()
                                    .cardSurface(tokens = theme, elevated = false, accentEdge = theme.colors.accent)
                                    .padding(10.dp)
                            }
                            Column(modifier = inputMod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                HubComposerTextField(
                                    value = newDecisionScope,
                                    onValueChange = { newDecisionScope = it },
                                    placeholder = stringResource(R.string.hub_collab_decision_scope_placeholder),
                                    theme = theme,
                                    night = night,
                                    singleLine = true,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                )
                                HubInsetDivider(night = night, theme = theme, startInset = 0.dp)
                                HubComposerTextField(
                                    value = newDecisionSummary,
                                    onValueChange = { newDecisionSummary = it },
                                    placeholder = stringResource(R.string.hub_collab_decision_summary_placeholder),
                                    theme = theme,
                                    night = night,
                                    minLines = 2,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    HubActionChip(
                                        label = stringResource(R.string.hub_collab_save_decision_cta),
                                        color = theme.colors.accent,
                                        night = night,
                                        primary = true,
                                        onColor = theme.colors.onAccent,
                                        tokens = theme,
                                        onClick = {
                                            val existingHead = activeSummary.activeDecisions
                                                .firstOrNull { it.scopeKey == newDecisionScope.trim() }
                                                ?.entryId
                                            actions.onSetCollabDecision(
                                                activeSummary.id,
                                                newDecisionScope,
                                                newDecisionSummary,
                                                existingHead,
                                            ) { ok ->
                                                if (ok) {
                                                    newDecisionScope = ""
                                                    newDecisionSummary = ""
                                                    showNewDecision = false
                                                    reloadNonce++
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        HubGroupCard(night = night, theme = theme) {
                            if (activeSummary.activeDecisions.isEmpty()) {
                                OverviewEmptyRow(stringResource(R.string.hub_collab_empty_decisions), theme)
                            } else {
                                activeSummary.activeDecisions.forEachIndexed { idx, decision ->
                                    if (idx > 0) HubInsetDivider(night = night, theme = theme, startInset = 12.dp)
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            HubTagPill(decision.scopeKey, theme.colors.live, night, monospace = true, tokens = theme)
                                            if (decision.authorRole.isNotBlank()) {
                                                Text(
                                                    text = decision.authorRole,
                                                    fontSize = 10.5.sp,
                                                    color = theme.colors.inkSecondary,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                        Text(
                                            text = decision.summary,
                                            fontSize = 12.5.sp,
                                            lineHeight = 17.5.sp,
                                            color = theme.colors.inkPrimary,
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            decision.sourceAnchor?.toJumpTarget()?.let { target ->
                                                HubActionChip(
                                                    label = stringResource(
                                                        R.string.hub_collab_anchor_link_fmt,
                                                        decision.sourceAnchor.displayLabel(),
                                                    ),
                                                    color = theme.colors.accent,
                                                    night = night,
                                                    tokens = theme,
                                                    onClick = { onJumpToAnchor(target) },
                                                )
                                            }
                                            if (canWithdrawDecision) {
                                                HubActionChip(
                                                    label = stringResource(R.string.hub_collab_action_withdraw),
                                                    color = theme.colors.danger,
                                                    night = night,
                                                    tokens = theme,
                                                    onClick = { withdrawingDecision = decision },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        val history = detail?.decisionHistory.orEmpty()
                        if (history.isNotEmpty()) {
                            Text(
                                text = stringResource(
                                    if (showHistory) R.string.hub_collab_hide_history_fmt else R.string.hub_collab_show_history_fmt,
                                    history.size,
                                ),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = theme.colors.accent,
                                modifier = Modifier
                                    .clickable { showHistory = !showHistory }
                                    .padding(vertical = 2.dp),
                            )
                            if (showHistory) {
                                HubGroupCard(night = night, theme = theme) {
                                    history.forEachIndexed { idx, old ->
                                        if (idx > 0) HubInsetDivider(night = night, theme = theme, startInset = 12.dp)
                                        Column(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                HubTagPill(
                                                    label = stringResource(
                                                        if (old.isWithdrawn()) R.string.hub_collab_history_withdrawn
                                                        else R.string.hub_collab_history_superseded
                                                    ),
                                                    color = theme.colors.inkSecondary,
                                                    night = night,
                                                    tokens = theme,
                                                )
                                                Text(
                                                    text = old.scopeKey,
                                                    fontSize = 10.5.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = theme.colors.inkSecondary,
                                                )
                                            }
                                            Text(
                                                text = old.summary,
                                                fontSize = 12.sp,
                                                color = theme.colors.inkSecondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Parallel Handoffs
                item("handoffs_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(
                            text = stringResource(R.string.hub_collab_section_handoffs_fmt, activeSummary.handoffs.size),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = theme.colors.inkPrimary,
                        )
                        if (activeSummary.handoffs.isEmpty()) {
                            HubGroupCard(night = night, theme = theme) {
                                OverviewEmptyRow(stringResource(R.string.hub_collab_empty_handoffs), theme)
                            }
                        } else {
                            activeSummary.handoffs.forEach { handoff ->
                                CollabHandoffDetailCard(
                                    handoff = handoff,
                                    canAccept = canAccept,
                                    canReject = canReject,
                                    night = night,
                                    theme = theme,
                                    onJumpToAnchor = onJumpToAnchor,
                                    onAccept = {
                                        actions.onAcceptCollabHandoff(
                                            activeSummary.id,
                                            handoff.handoffId,
                                            handoff.deliveryVersion.coerceAtLeast(1),
                                            "",
                                        ) { ok -> if (ok) reloadNonce++ }
                                    },
                                    onReject = { rejectingHandoff = handoff },
                                )
                            }
                        }
                    }
                }

                // 4. Members & Delivery Status
                if (activeSummary.members.isNotEmpty() || !detail?.deliveries.isNullOrEmpty()) {
                    item("members_section") {
                        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text(
                                text = stringResource(R.string.hub_collab_section_members_fmt, activeSummary.members.size),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = theme.colors.inkPrimary,
                            )
                            HubGroupCard(night = night, theme = theme) {
                                activeSummary.members.forEachIndexed { idx, member ->
                                    if (idx > 0) HubInsetDivider(night = night, theme = theme, startInset = 12.dp)
                                    val latestDelivery = detail?.deliveries
                                        ?.lastOrNull { it.targetSessionId == member.sessionId }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                onJumpToAnchor(
                                                    CollabJumpTarget(
                                                        gatewayId = member.gatewayId.ifBlank { null },
                                                        sessionId = member.sessionId,
                                                    )
                                                )
                                            }
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (member.isRunning()) theme.colors.live
                                                    else theme.colors.inkSecondary.copy(alpha = 0.45f)
                                                )
                                        )
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = member.displayName(),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = theme.colors.inkPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = stringResource(
                                                    R.string.hub_collab_member_progress_fmt,
                                                    member.lastReadSeq,
                                                    activeSummary.latestSeq,
                                                    member.ackedDecisions.size,
                                                ),
                                                fontSize = 10.5.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = theme.colors.inkSecondary,
                                            )
                                        }
                                        latestDelivery?.let { d ->
                                            HubTagPill(
                                                label = deliveryStatusLabel(d.status),
                                                color = if (d.status == "delivered") theme.colors.live else theme.colors.warn,
                                                night = night,
                                                tokens = theme,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 5. Quick Note Composer
                if (canNote) {
                    item("note_composer") {
                        val boxMod = with(surfaceProvider) {
                            Modifier
                                .fillMaxWidth()
                                .cardSurface(tokens = theme, elevated = false)
                                .padding(10.dp)
                        }
                        Row(
                            modifier = boxMod,
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            HubComposerTextField(
                                value = noteDraft,
                                onValueChange = { noteDraft = it },
                                placeholder = stringResource(R.string.hub_collab_note_placeholder),
                                theme = theme,
                                night = night,
                                modifier = Modifier.weight(1f),
                                maxLines = 3,
                            )
                            HubActionChip(
                                label = stringResource(R.string.hub_collab_send_note_cta),
                                color = theme.colors.accent,
                                night = night,
                                primary = noteDraft.isNotBlank(),
                                onColor = theme.colors.onAccent,
                                tokens = theme,
                                onClick = {
                                    if (noteDraft.isNotBlank()) {
                                        val payload = noteDraft
                                        actions.onPostCollabNote(activeSummary.id, payload) { ok ->
                                            if (ok) {
                                                noteDraft = ""
                                                reloadNonce++
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    rejectingHandoff?.let { target ->
        CollabRejectHandoffDialog(
            handoff = target,
            night = night,
            theme = theme,
            onDismiss = { rejectingHandoff = null },
            onConfirm = { reason, nextStep ->
                rejectingHandoff = null
                actions.onRejectCollabHandoff(
                    activeSummary.id,
                    target.handoffId,
                    target.deliveryVersion.coerceAtLeast(1),
                    reason,
                    nextStep,
                ) { ok -> if (ok) reloadNonce++ }
            },
        )
    }

    customResolvingConflict?.let { conflict ->
        CollabCustomResolveDialog(
            conflict = conflict,
            night = night,
            theme = theme,
            onDismiss = { customResolvingConflict = null },
            onConfirm = { ruling ->
                customResolvingConflict = null
                actions.onResolveCollabConflict(
                    activeSummary.id,
                    conflict.scopeKey,
                    conflict.headEntryId,
                    conflict.candidates.map { it.entryId },
                    null,
                    ruling,
                ) { ok -> if (ok) reloadNonce++ }
            },
        )
    }

    withdrawingDecision?.let { decision ->
        LocalizedAlertDialog(
            onDismissRequest = { withdrawingDecision = null },
            shape = theme.shapes.dialog,
            title = { Text(stringResource(R.string.hub_collab_withdraw_dialog_title), fontFamily = theme.typography.titleFont) },
            text = {
                Text(
                    text = stringResource(R.string.hub_collab_withdraw_dialog_body, decision.scopeKey, decision.summary),
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
            },
            confirmButton = {
                PocketButton(
                    text = stringResource(R.string.hub_collab_action_withdraw),
                    tone = PocketButtonTone.DANGER,
                    compact = true,
                    onClick = {
                        withdrawingDecision = null
                        actions.onWithdrawCollabDecision(
                            activeSummary.id,
                            decision.scopeKey,
                            decision.entryId,
                            "",
                        ) { ok -> if (ok) reloadNonce++ }
                    },
                )
            },
            dismissButton = {
                PocketButton(
                    text = stringResource(R.string.common_cancel),
                    tone = PocketButtonTone.GHOST,
                    compact = true,
                    onClick = { withdrawingDecision = null },
                )
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollabConflictResolutionCard(
    conflict: CollabConflictScope,
    canResolve: Boolean,
    night: Boolean,
    theme: UiSkinTokens,
    onKeepHead: () -> Unit,
    onPickCandidate: (CollabConflictCandidate) -> Unit,
    onWriteCustom: () -> Unit,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val cardMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurfaceWithNote(
                tokens = theme,
                elevated = true,
                accentEdge = theme.colors.danger,
                shape = theme.shapes.card,
                note = true,
            )
            .padding(12.dp)
    }
    Column(modifier = cardMod, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        HubTagPill(conflict.scopeKey, theme.colors.danger, night, monospace = true, tokens = theme)
        Text(
            text = stringResource(R.string.hub_collab_conflict_head_fmt, conflict.headSummary),
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = theme.colors.inkPrimary,
        )
        conflict.candidates.forEachIndexed { idx, candidate ->
            Text(
                text = stringResource(R.string.hub_collab_conflict_candidate_fmt, idx + 1, candidate.summary),
                fontSize = 12.sp,
                color = theme.colors.inkSecondary,
            )
        }
        if (canResolve) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                HubActionChip(
                    label = stringResource(R.string.hub_collab_keep_head_cta),
                    color = theme.colors.accent,
                    night = night,
                    primary = true,
                    onColor = theme.colors.onAccent,
                    tokens = theme,
                    onClick = onKeepHead,
                )
                conflict.candidates.forEachIndexed { idx, candidate ->
                    HubActionChip(
                        label = stringResource(R.string.hub_collab_pick_candidate_fmt, idx + 1),
                        color = theme.colors.warn,
                        night = night,
                        tokens = theme,
                        onClick = { onPickCandidate(candidate) },
                    )
                }
                HubActionChip(
                    label = stringResource(R.string.hub_collab_write_ruling_cta),
                    color = theme.colors.inkPrimary,
                    night = night,
                    tokens = theme,
                    onClick = onWriteCustom,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollabHandoffDetailCard(
    handoff: CollabHandoff,
    canAccept: Boolean,
    canReject: Boolean,
    night: Boolean,
    theme: UiSkinTokens,
    onJumpToAnchor: (CollabJumpTarget) -> Unit,
    onAccept: () -> Unit,
    onReject: () -> Unit,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val (stateLabel, stateColor) = resolveHandoffStateVisual(handoff, theme)
    val cardMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(
                tokens = theme,
                elevated = handoff.isDelivered(),
                accentEdge = if (handoff.isDelivered() || handoff.hasStaleInputs()) stateColor else null,
            )
            .padding(12.dp)
    }
    Column(modifier = cardMod, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = handoff.title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = theme.colors.inkPrimary,
                modifier = Modifier.weight(1f),
            )
            HubTagPill("v${handoff.version}", theme.colors.inkSecondary, night, monospace = true, tokens = theme)
            HubTagPill(stateLabel, stateColor, night, tokens = theme)
        }
        val assigneeLine = buildString {
            append(handoff.assigneeRole.ifBlank { handoff.assigneeSessionId?.let { BacklogModels.shortSessionTag(it) } ?: stringResource(R.string.hub_collab_unassigned) })
            handoff.liveAssignee?.status?.takeIf { it.isNotBlank() }?.let { st ->
                append(" · ")
                append(st)
            }
        }
        Text(
            text = assigneeLine,
            fontSize = 11.5.sp,
            color = theme.colors.inkSecondary,
        )
        if (handoff.hasStaleInputs()) {
            Text(
                text = stringResource(R.string.hub_collab_handoff_stale_notice),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = theme.colors.warn,
            )
        }
        if (!handoff.rejectionReason.isNullOrBlank()) {
            Text(
                text = stringResource(
                    R.string.hub_collab_rejection_detail_fmt,
                    handoff.rejectionReason,
                    handoff.rejectionNextStep.orEmpty(),
                ),
                fontSize = 11.5.sp,
                color = theme.colors.danger,
            )
        }
        if (handoff.artifacts.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                handoff.artifacts.forEach { artifact ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = artifact.displayName(),
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = theme.colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        val (hashLabel, hashColor) = when {
                            artifact.isVerified() -> stringResource(R.string.hub_collab_sha_verified) to theme.colors.live
                            artifact.isChangedOnDisk() -> stringResource(R.string.hub_collab_sha_changed) to theme.colors.danger
                            else -> stringResource(R.string.hub_collab_sha_unavailable) to theme.colors.inkSecondary
                        }
                        HubTagPill(hashLabel, hashColor, night, tokens = theme)
                    }
                }
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (handoff.isDelivered() && !handoff.hasStaleInputs() && canAccept) {
                HubActionChip(
                    label = stringResource(R.string.hub_action_approve),
                    color = theme.colors.live,
                    night = night,
                    primary = true,
                    onColor = theme.colors.onAccent,
                    tokens = theme,
                    onClick = onAccept,
                )
            }
            if (handoff.isDelivered() && canReject) {
                HubActionChip(
                    label = stringResource(R.string.hub_action_reject),
                    color = theme.colors.danger,
                    night = night,
                    tokens = theme,
                    onClick = onReject,
                )
            }
            handoff.assigneeJumpTarget()?.let { target ->
                HubActionChip(
                    label = stringResource(R.string.hub_swarm_action_view_session),
                    color = theme.colors.accent,
                    night = night,
                    tokens = theme,
                    onClick = { onJumpToAnchor(target) },
                )
            }
        }
    }
}

@Composable
private fun CollabRejectHandoffDialog(
    handoff: CollabHandoff,
    night: Boolean,
    theme: UiSkinTokens,
    onDismiss: () -> Unit,
    onConfirm: (reason: String, nextStep: String) -> Unit,
) {
    var reason by remember(handoff.handoffId) { mutableStateOf("") }
    var nextStep by remember(handoff.handoffId) { mutableStateOf("") }
    val valid = reason.isNotBlank() && nextStep.isNotBlank()

    LocalizedAlertDialog(
        onDismissRequest = onDismiss,
        shape = theme.shapes.dialog,
        title = { Text(stringResource(R.string.hub_collab_reject_dialog_title, handoff.title), fontFamily = theme.typography.titleFont) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HubComposerTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    placeholder = stringResource(R.string.hub_collab_reject_reason_placeholder),
                    theme = theme,
                    night = night,
                    minLines = 2,
                )
                HubInsetDivider(night = night, theme = theme, startInset = 0.dp)
                HubComposerTextField(
                    value = nextStep,
                    onValueChange = { nextStep = it },
                    placeholder = stringResource(R.string.hub_collab_reject_next_placeholder),
                    theme = theme,
                    night = night,
                    minLines = 2,
                )
            }
        },
        confirmButton = {
            PocketButton(
                text = stringResource(R.string.hub_action_reject),
                tone = PocketButtonTone.DANGER,
                enabled = valid,
                compact = true,
                onClick = { onConfirm(reason, nextStep) },
            )
        },
        dismissButton = {
            PocketButton(
                text = stringResource(R.string.common_cancel),
                tone = PocketButtonTone.GHOST,
                compact = true,
                onClick = onDismiss,
            )
        },
    )
}

@Composable
private fun CollabCustomResolveDialog(
    conflict: CollabConflictScope,
    night: Boolean,
    theme: UiSkinTokens,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var ruling by remember(conflict.scopeKey) { mutableStateOf("") }
    LocalizedAlertDialog(
        onDismissRequest = onDismiss,
        shape = theme.shapes.dialog,
        title = { Text(stringResource(R.string.hub_collab_ruling_dialog_title, conflict.scopeKey), fontFamily = theme.typography.titleFont) },
        text = {
            HubComposerTextField(
                value = ruling,
                onValueChange = { ruling = it },
                placeholder = stringResource(R.string.hub_collab_ruling_placeholder),
                theme = theme,
                night = night,
                minLines = 3,
            )
        },
        confirmButton = {
            PocketButton(
                text = stringResource(R.string.hub_collab_action_resolve),
                tone = PocketButtonTone.PRIMARY,
                enabled = ruling.isNotBlank(),
                compact = true,
                onClick = { onConfirm(ruling) },
            )
        },
        dismissButton = {
            PocketButton(
                text = stringResource(R.string.common_cancel),
                tone = PocketButtonTone.GHOST,
                compact = true,
                onClick = onDismiss,
            )
        },
    )
}

@Composable
private fun deliveryStatusLabel(status: String): String = when (status.trim().lowercase()) {
    "delivered" -> stringResource(R.string.hub_collab_delivery_delivered)
    "queued", "dispatching", "pending" -> stringResource(R.string.hub_collab_delivery_queued)
    "unroutable" -> stringResource(R.string.hub_collab_delivery_unroutable)
    "delivery_uncertain" -> stringResource(R.string.hub_collab_delivery_uncertain)
    "obsolete" -> stringResource(R.string.hub_collab_delivery_obsolete)
    else -> status
}
