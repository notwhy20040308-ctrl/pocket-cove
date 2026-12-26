package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun PendingApprovalCardBody(
    state: PendingInteractionsState,
    controller: PendingInteractionsController,
    card: PendingInteraction,
    draft: PendingDraft?,
    status: PendingCardStatusModel,
    spec: PendingInteractionSurfaceSpec
) {
    val activeOpRevision = state.data.operations[card.interactionId]?.revision
    val presentation = remember(card, draft, activeOpRevision) {
        buildPendingApprovalPresentation(card, draft, activeOpRevision)
    } ?: return
    var detailExpanded by remember(card.interactionId) { mutableStateOf(false) }
    val bodyScroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 330.dp)
            .verticalScroll(bodyScroll),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Subject + Reason + Detail toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = presentation.subject,
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = if (spec.usesSerifTitle) FontFamily.Serif else FontFamily.Default,
                    color = spec.inkPrimary
                )
                if (presentation.reason.isNotBlank() && presentation.reason != presentation.subject) {
                    Text(
                        text = presentation.reason,
                        fontSize = 12.sp,
                        lineHeight = 16.5.sp,
                        color = spec.inkSecondary
                    )
                }
            }
            if (presentation.hasExpandableDetail) {
                PendingChip(
                    spec = spec,
                    selected = detailExpanded,
                    onClick = {
                        detailExpanded = !detailExpanded
                        if (detailExpanded && state.ready) {
                            controller.openDetail(card.interactionId, state.scopeId)
                        }
                    },
                    horizontalPadding = 8.dp,
                    verticalPadding = 4.dp
                ) {
                    Text(
                        text = stringResource(if (detailExpanded) R.string.chat_pending_hide_detail else R.string.chat_pending_view_detail),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = spec.accent,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = detailExpanded && presentation.hasExpandableDetail,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            PendingApprovalDetailPreview(
                presentation = presentation,
                spec = spec
            )
        }

        if (presentation.hasUnreviewableChanges) {
            Text(
                text = stringResource(R.string.chat_pending_unreviewable_changes_warn),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = spec.warn
            )
        }

        // Dynamic native decision options (NEVER hardcoded!)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (status.canEdit) 1f else 0.62f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            presentation.decisions.forEach { decision ->
                val decisionAccent = when (decision.tone) {
                    PendingDecisionTone.DANGER -> spec.danger
                    PendingDecisionTone.PERSISTENT -> spec.warn
                    PendingDecisionTone.PRIMARY, PendingDecisionTone.ACCENT -> spec.accent
                }
                PendingOptionRowSurface(
                    spec = spec,
                    selected = decision.selected,
                    enabled = status.canEdit,
                    accentOverride = decisionAccent,
                    onClick = {
                        if (status.canEdit) {
                            controller.selectDecision(state.ref(card), decision.id)
                        }
                    }
                ) {
                    PendingRadioGlyph(
                        selected = decision.selected,
                        tint = decisionAccent,
                        mutedTint = spec.inkSecondary.copy(alpha = 0.52f),
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = decision.label,
                            fontSize = 13.sp,
                            fontWeight = if (decision.selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (decision.selected && decision.tone == PendingDecisionTone.DANGER) spec.danger else spec.inkPrimary
                        )
                        // Native scopeLabel displayed clearly BEFORE user selects persistent/session authorization
                        if (!decision.scopeLabel.isNullOrBlank()) {
                            Text(
                                text = stringResource(R.string.chat_pending_scope_label, decision.scopeLabel),
                                fontSize = 11.sp,
                                lineHeight = 14.5.sp,
                                color = if (decision.selected) decisionAccent else spec.inkSecondary
                            )
                        }
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(9.dp))

    // Explicit confirm footer (draft-only selection until confirm button pressed)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val selectedLabel = presentation.decisions.firstOrNull { it.selected }?.label
        Text(
            text = when {
                selectedLabel != null -> stringResource(R.string.chat_pending_selected_fmt, selectedLabel)
                status.phase == PendingCardPhase.SUBMITTING -> stringResource(R.string.chat_pending_submitting_short)
                else -> stringResource(R.string.chat_pending_select_action_first)
            },
            fontSize = 11.5.sp,
            color = spec.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        val confirmButtonLabel = when {
            status.isReconciling -> stringResource(R.string.chat_pending_confirming_short)
            status.phase == PendingCardPhase.SUBMITTING -> stringResource(R.string.chat_pending_submitting_short)
            else -> stringResource(presentation.confirmButtonLabelRes)
        }
        PendingPrimaryButton(
            spec = spec,
            label = confirmButtonLabel,
            enabled = status.canSubmit,
            danger = presentation.confirmIsDanger,
            busy = status.phase == PendingCardPhase.SUBMITTING,
            onClick = {
                if (state.canSubmit(card)) {
                    controller.submit(state.ref(card))
                }
            },
            leading = if (status.phase == PendingCardPhase.SUBMITTING) {
                {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 1.8.dp,
                        color = if (presentation.confirmIsDanger) Color.White else spec.primaryButtonContent
                    )
                }
            } else null
        )
    }
}

@Composable
private fun PendingApprovalDetailPreview(
    presentation: PendingApprovalPresentation,
    spec: PendingInteractionSurfaceSpec
) {
    val liveColor = LocalUiSkinTokens.current.colors.live
    val diffScroll = rememberScrollState()
    PendingDetailBox(spec = spec) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 180.dp)
                .verticalScroll(diffScroll),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (!presentation.cwd.isNullOrBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = stringResource(R.string.chat_pending_detail_cwd),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = spec.inkSecondary
                    )
                    Text(
                        text = presentation.cwd,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = spec.inkPrimary
                    )
                }
            }
            if (!presentation.command.isNullOrBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = stringResource(R.string.chat_pending_detail_command),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = spec.inkSecondary
                    )
                    Text(
                        text = presentation.command,
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = spec.inkPrimary
                    )
                }
            }
            if (presentation.changes.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = stringResource(R.string.chat_pending_detail_changes, presentation.changes.size),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = spec.inkSecondary
                    )
                    presentation.changes.forEach { change ->
                        val (kindRes, kindArg) = pendingChangeKindLabelRes(change.kind)
                        val kindLabel = if (kindArg != null) stringResource(kindRes, kindArg) else stringResource(kindRes)
                        val movePath = change.kind?.movePath
                        val displayPath = if (!movePath.isNullOrBlank()) {
                            "${change.path} → $movePath"
                        } else {
                            change.path.ifBlank { stringResource(R.string.chat_pending_unnamed_file) }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = kindLabel,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = when (change.kind?.type) {
                                    "add" -> liveColor
                                    "delete" -> spec.danger
                                    else -> spec.accent
                                }
                            )
                            Text(
                                text = displayPath,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = spec.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!change.diff.isNullOrBlank()) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                change.diff.lineSequence().take(40).forEach { line ->
                                    val lineColor = when {
                                        line.startsWith("+") && !line.startsWith("+++") -> liveColor
                                        line.startsWith("-") && !line.startsWith("---") -> spec.danger
                                        line.startsWith("@@") -> spec.accent
                                        else -> spec.inkSecondary
                                    }
                                    Text(
                                        text = line,
                                        fontSize = 10.5.sp,
                                        lineHeight = 14.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = lineColor
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
