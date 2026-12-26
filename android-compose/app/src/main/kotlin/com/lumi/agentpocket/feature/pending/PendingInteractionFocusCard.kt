package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun PendingInteractionFocusCard(
    state: PendingInteractionsState,
    controller: PendingInteractionsController,
    items: List<PendingInteraction>,
    focused: FocusedPendingCard,
    night: Boolean,
    palette: String,
    paper: Boolean,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    onSelectCard: (String) -> Unit,
    showCollapseControl: Boolean = true,
    sessionLabelOverride: String? = null
) {
    val card = focused.card
    val hasDetail = card.approval != null || card.question != null
    val spec = remember(paper, night, palette) { resolvePendingInteractionSurfaceSpec(paper, night, palette) }
    val status = remember(state, card) { resolvePendingCardStatus(state, card) }
    val draft = state.activeDraft(card)
    val headerAccent = when {
        status.isError -> spec.danger
        card.kind == "approval" -> spec.sealAccent
        else -> spec.accent
    }

    LaunchedEffect(card.interactionId, card.revision, state.scopeId, state.ready, hasDetail) {
        if (!hasDetail && state.ready && state.scopeId.isNotEmpty()) {
            controller.openDetail(card.interactionId, state.scopeId)
        }
    }

    PendingCardSurface(spec = if (collapsed) spec.copy(cardCornerDp = 24f) else spec, emphasizedAccent = headerAccent) {
        // Header row: status dot + badge + 1/N pager + collapse toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (status.phase == PendingCardPhase.READ_ONLY) spec.warn else headerAccent)
            )
            if (card.kind == "approval") {
                PendingShieldGlyph(tint = headerAccent, modifier = Modifier.size(13.dp))
            } else {
                SculptedStarburstIcon(tint = headerAccent, modifier = Modifier.size(12.dp))
            }
            Text(
                text = stringResource(
                    when (card.kind) {
                        "approval" -> R.string.chat_pending_kind_approval
                        "question" -> R.string.chat_pending_kind_question
                        else -> R.string.chat_pending_kind_confirm
                    }
                ),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = if (spec.usesSerifTitle) FontFamily.Serif else FontFamily.Default,
                color = spec.inkPrimary,
                maxLines = 1,
                softWrap = false
            )
            val tag = sessionLabelOverride ?: platformName(card.platform)
            Text(
                text = if (collapsed) card.summary.ifBlank { tag } else "· $tag",
                fontSize = 11.sp,
                color = spec.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            if (focused.total > 1) {
                PendingCardPagerPill(
                    spec = spec,
                    index = focused.index,
                    total = focused.total,
                    onPrev = {
                        val prevIdx = (focused.index - 1 + focused.total) % focused.total
                        onSelectCard(items[prevIdx].interactionId)
                    },
                    onNext = {
                        val nextIdx = (focused.index + 1) % focused.total
                        onSelectCard(items[nextIdx].interactionId)
                    }
                )
            }

            if (card.kind == "question") {
                var menu by remember(card.interactionId) { mutableStateOf(false) }
                val ref = state.ref(card)
                Box {
                    PendingChip(spec, enabled = state.ready && card.interactionId !in state.data.operations,
                        onClick = { menu = true }, horizontalPadding = 7.dp, verticalPadding = 3.dp) {
                        Icon(Icons.Rounded.MoreVert, stringResource(R.string.chat_topbar_more_actions),
                            tint = spec.inkPrimary, modifier = Modifier.size(14.dp))
                    }
                    AdaptiveDropdownMenu(menu, { menu = false }, night, palette, paper = paper) {
                        AdaptiveDropdownMenuItem(stringResource(R.string.chat_pending_skip_notice), {
                            menu = false
                            controller.dismiss(ref, PendingDismissMode.SKIP)
                        })
                        AdaptiveDropdownMenuItem(stringResource(R.string.common_delete), {
                            menu = false
                            controller.dismiss(ref, PendingDismissMode.DELETE)
                        })
                    }
                }
            }
            if (showCollapseControl) {
                PendingChip(
                    spec = spec,
                    onClick = onToggleCollapsed,
                    horizontalPadding = 7.dp,
                    verticalPadding = 3.dp
                ) {
                    Icon(
                        imageVector = if (collapsed) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(if (collapsed) R.string.chat_pending_expand_desc else R.string.chat_pending_collapse_desc),
                        tint = spec.inkSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        if (collapsed) return@PendingCardSurface

        Spacer(Modifier.height(8.dp))

        when {
            status.phase == PendingCardPhase.LOADING_DETAIL -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 1.8.dp,
                        color = spec.accent
                    )
                    Text(
                        text = card.summary.ifBlank { stringResource(R.string.chat_pending_loading_detail) },
                        fontSize = 12.5.sp,
                        color = spec.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    PendingChip(
                        spec = spec,
                        onClick = { controller.openDetail(card.interactionId, state.scopeId) }
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.chat_pending_retry_load_desc), tint = spec.accent, modifier = Modifier.size(13.dp))
                        Text(stringResource(R.string.common_retry), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = spec.accent)
                    }
                }
            }
            card.kind == "approval" && card.approval != null -> {
                PendingApprovalCardBody(
                    state = state,
                    controller = controller,
                    card = card,
                    draft = draft,
                    status = status,
                    spec = spec
                )
            }
            card.kind == "question" && card.question != null -> {
                PendingQuestionGroupCardBody(
                    state = state,
                    controller = controller,
                    card = card,
                    draft = draft,
                    status = status,
                    spec = spec
                )
            }
            else -> {
                Text(
                    text = card.summary.ifBlank { stringResource(R.string.chat_pending_unsupported_mobile) },
                    fontSize = 12.5.sp,
                    color = spec.inkSecondary
                )
            }
        }

        // Status / Read-only / Reconciling / Retry / Conflict banner
        PendingCardStatusFooter(
            state = state,
            controller = controller,
            card = card,
            status = status,
            spec = spec
        )
    }
}

@Composable
private fun PendingCardStatusFooter(
    state: PendingInteractionsState,
    controller: PendingInteractionsController,
    card: PendingInteraction,
    status: PendingCardStatusModel,
    spec: PendingInteractionSurfaceSpec
) {
    if (status.phase == PendingCardPhase.SUBMITTING && !status.canCheckReceipt && !status.isWarning && !status.isError) {
        return
    }
    val line = status.statusLineRes?.let { res ->
        if (status.statusLineArg != null) stringResource(res, status.statusLineArg) else stringResource(res)
    } ?: status.statusLine ?: return
    Spacer(Modifier.height(7.dp))
    val tint = when {
        status.isError -> spec.danger
        status.isWarning -> spec.warn
        else -> spec.inkSecondary
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (status.phase == PendingCardPhase.READ_ONLY) {
            PendingLockGlyph(tint = tint, modifier = Modifier.size(12.5.dp))
        }
        Text(
            text = line,
            fontSize = 11.sp,
            lineHeight = 14.5.sp,
            color = tint,
            modifier = Modifier.weight(1f)
        )
        val opId = status.operationId
        when {
            status.canCheckReceipt && opId != null -> {
                PendingChip(spec = spec, onClick = { controller.readReceipt(state.ref(card), opId) }) {
                    Text(stringResource(R.string.chat_turn_check_receipt), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = spec.accent)
                }
            }
            status.canRetry && opId != null -> {
                PendingChip(spec = spec, selected = true, accentOverride = spec.warn, onClick = { controller.retry(state.ref(card), opId) }) {
                    Text(stringResource(R.string.chat_pending_resubmit), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = spec.warn)
                }
            }
            status.canReopenConflict && opId != null -> {
                PendingChip(spec = spec, selected = true, accentOverride = spec.danger, onClick = { controller.reopenAfterConflict(state.ref(card), opId) }) {
                    Text(stringResource(R.string.chat_pending_refresh_refill), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = spec.danger)
                }
            }
            status.phase == PendingCardPhase.READ_ONLY -> {
                PendingChip(spec = spec, onClick = { controller.refresh() }) {
                    Text(stringResource(R.string.common_refresh), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = spec.accent)
                }
            }
        }
    }
}

@Composable
private fun PendingCardPagerPill(
    spec: PendingInteractionSurfaceSpec,
    index: Int,
    total: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit
) {
    val prevDesc = stringResource(R.string.chat_pending_prev_item_desc)
    val nextDesc = stringResource(R.string.chat_pending_next_item_desc)
    PendingChip(spec = spec, horizontalPadding = 0.dp, verticalPadding = 0.dp) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                .semantics { contentDescription = prevDesc }
                .clickable(role = Role.Button, onClick = onPrev)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                contentDescription = null,
                tint = spec.inkSecondary,
                modifier = Modifier.size(15.dp)
            )
        }
        Text(
            text = "${index + 1}/$total",
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            color = spec.inkPrimary,
            maxLines = 1,
            softWrap = false
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                .semantics { contentDescription = nextDesc }
                .clickable(role = Role.Button, onClick = onNext)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = spec.inkSecondary,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}
