package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Host-provided controller for cross-platform pending interactions (ISS-222).
 * Skins and screens pass `paper: Boolean` explicitly with zero implicit skin CompositionLocal reads.
 */
internal val LocalPendingInteractionsController = staticCompositionLocalOf<PendingInteractionsController?> { null }

/**
 * Chat composer dock showing pending interactions for [sessionId].
 * Renders 0px when the session has no pending cards.
 */
@Composable
internal fun PendingInteractionChatDock(
    sessionId: String,
    night: Boolean,
    palette: String,
    paper: Boolean,
    onToast: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val controller = LocalPendingInteractionsController.current ?: return
    val state by controller.state.collectAsState()
    val items = remember(state.data.cards, sessionId) { state.items(sessionId) }
    var selectedId by remember(sessionId) { mutableStateOf<String?>(null) }
    var collapsed by remember(sessionId) { mutableStateOf(false) }
    var previousFocused by remember(sessionId) { mutableStateOf<PendingInteraction?>(null) }

    val ctx = LocalContext.current
    val focused = remember(items, selectedId) { resolveFocusedPendingCard(items, selectedId) }

    LaunchedEffect(items, state.outcomes) {
        val noticeRes = detectSettledPendingInteractionNoticeRes(previousFocused, items, state.outcomes)
        if (noticeRes != null) onToast(ctx.getString(noticeRes))
        val cur = focused?.card
        if (cur != null && cur.interactionId != previousFocused?.interactionId) {
            collapsed = false
            selectedId = cur.interactionId
        }
        previousFocused = cur
    }

    AnimatedVisibility(
        visible = focused != null,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
        modifier = modifier.fillMaxWidth()
    ) {
        focused?.let { focus ->
            Box(modifier = Modifier.fillMaxWidth().padding(bottom = 7.dp)) {
                PendingInteractionFocusCard(
                    state = state,
                    controller = controller,
                    items = items,
                    focused = focus,
                    night = night,
                    palette = palette,
                    paper = paper,
                    collapsed = collapsed,
                    onToggleCollapsed = { collapsed = !collapsed },
                    onSelectCard = { selectedId = it }
                )
            }
        }
    }
}

/**
 * Compact Home / Directory reminder strip when global `state.items()` is non-empty.
 * Tapping the strip jumps directly to the matching session (or opens the quick-handle sheet);
 * tapping "处理" opens the quick-handle modal sheet right on Home.
 */
@Composable
internal fun PendingInteractionHomeBanner(
    sessions: List<SessionProjection>,
    night: Boolean,
    palette: String,
    paper: Boolean,
    onOpenSession: (SessionProjection) -> Unit,
    onToast: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val controller = LocalPendingInteractionsController.current ?: return
    val state by controller.state.collectAsState()
    val items = remember(state.data.cards) { state.items() }
    val model = remember(items, sessions) { buildPendingHomeBannerModel(items, sessions) }
    var showSheet by remember { mutableStateOf(false) }
    var sheetSelectedId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(items.isEmpty()) {
        if (items.isEmpty()) showSheet = false
    }

    if (model == null) return
    val spec = remember(paper, night, palette) { resolvePendingInteractionSurfaceSpec(paper, night, palette) }
    val localizedBadgeTitle = stringResource(model.badgeTitleRes, model.totalCount)
    val localizedSummaryText = model.fallbackSummaryRes?.let { stringResource(it) } ?: model.summaryText
    val bannerDesc = stringResource(R.string.chat_pending_home_banner_desc, localizedBadgeTitle, model.sessionTitle)

    PendingHomeBannerSurface(
        spec = spec,
        onClick = {
            val matched = model.matchedSession
            if (matched != null) {
                onOpenSession(matched)
            } else {
                sheetSelectedId = model.primaryCard.interactionId
                showSheet = true
            }
        },
        modifier = modifier.semantics { contentDescription = bannerDesc }
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(spec.sealAccent.copy(alpha = if (night) 0.20f else 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            SculptedStarburstIcon(
                tint = spec.sealAccent,
                modifier = Modifier.size(13.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(spec.sealAccent)
                )
                Text(
                    text = localizedBadgeTitle,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = if (spec.usesSerifTitle) FontFamily.Serif else FontFamily.Default,
                    color = spec.inkPrimary,
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = model.sessionTitle,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = spec.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            Text(
                text = localizedSummaryText,
                fontSize = 11.5.sp,
                color = spec.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        PendingChip(
            spec = spec,
            selected = true,
            accentOverride = spec.sealAccent,
            onClick = {
                sheetSelectedId = model.primaryCard.interactionId
                showSheet = true
            },
            horizontalPadding = 9.dp,
            verticalPadding = 5.dp
        ) {
            Text(
                text = stringResource(R.string.chat_pending_action_handle),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = spec.sealAccent,
                maxLines = 1,
                softWrap = false
            )
        }
        if (model.matchedSession != null) {
            Spacer(Modifier.width(2.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = stringResource(R.string.chat_pending_enter_session),
                tint = spec.inkSecondary,
                modifier = Modifier.size(16.dp)
            )
        }
    }

    if (showSheet && items.isNotEmpty()) {
        val focused = resolveFocusedPendingCard(items, sheetSelectedId) ?: return
        val activeMatchedSession = sessions.firstOrNull { it.id == focused.card.sessionId }
        PendingModalSheet(
            paper = paper,
            night = night,
            palette = palette,
            onDismissRequest = { showSheet = false }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SculptedStarburstIcon(tint = spec.sealAccent, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = stringResource(R.string.chat_pending_sheet_title, focused.index + 1, focused.total),
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = if (spec.usesSerifTitle) FontFamily.Serif else FontFamily.Default,
                        color = spec.inkPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    if (activeMatchedSession != null) {
                        PendingChip(
                            spec = spec,
                            selected = false,
                            onClick = {
                                showSheet = false
                                onOpenSession(activeMatchedSession)
                            }
                        ) {
                            Text(
                                text = stringResource(R.string.chat_pending_enter_session),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = spec.accent,
                                maxLines = 1
                            )
                        }
                    }
                }
                PendingInteractionFocusCard(
                    state = state,
                    controller = controller,
                    items = items,
                    focused = focused,
                    night = night,
                    palette = palette,
                    paper = paper,
                    collapsed = false,
                    onToggleCollapsed = {},
                    onSelectCard = { sheetSelectedId = it },
                    showCollapseControl = false,
                    sessionLabelOverride = activeMatchedSession?.displayTitle ?: platformName(focused.card.platform)
                )
            }
        }
    }
}

@Composable
private fun PendingInteractionFocusCard(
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
    val draft = state.data.drafts[card.interactionId]?.takeIf { it.revision == card.revision }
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

    PendingCardSurface(spec = spec, emphasizedAccent = headerAccent) {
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
                text = "· $tag",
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

        if (collapsed) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = card.summary.ifBlank {
                    card.approval?.subject ?: card.question?.items?.firstOrNull()?.prompt ?: stringResource(R.string.chat_pending_tap_to_expand)
                },
                fontSize = 12.sp,
                color = spec.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onToggleCollapsed)
            )
            return@PendingCardSurface
        }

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
private fun PendingApprovalCardBody(
    state: PendingInteractionsState,
    controller: PendingInteractionsController,
    card: PendingInteraction,
    draft: PendingDraft?,
    status: PendingCardStatusModel,
    spec: PendingInteractionSurfaceSpec
) {
    val presentation = remember(card, draft) { buildPendingApprovalPresentation(card, draft) } ?: return
    var detailExpanded by remember(card.interactionId, card.revision) { mutableStateOf(false) }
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
                status.phase == PendingCardPhase.SUBMITTING -> stringResource(R.string.chat_pending_submitting_short)
                selectedLabel != null -> stringResource(R.string.chat_pending_selected_fmt, selectedLabel)
                else -> stringResource(R.string.chat_pending_select_action_first)
            },
            fontSize = 11.5.sp,
            color = spec.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        PendingPrimaryButton(
            spec = spec,
            label = stringResource(presentation.confirmButtonLabelRes),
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
                                    "add" -> if (spec.paper) JournalPaper.pine(spec.night) else DreamColors.Live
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
                                        line.startsWith("+") && !line.startsWith("+++") ->
                                            if (spec.paper) JournalPaper.pine(spec.night) else DreamColors.Live
                                        line.startsWith("-") && !line.startsWith("---") ->
                                            spec.danger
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

@Composable
private fun PendingQuestionGroupCardBody(
    state: PendingInteractionsState,
    controller: PendingInteractionsController,
    card: PendingInteraction,
    draft: PendingDraft?,
    status: PendingCardStatusModel,
    spec: PendingInteractionSurfaceSpec
) {
    val questions = card.question?.items.orEmpty()
    if (questions.isEmpty()) return
    var activeIdx by remember(card.interactionId, card.revision) { mutableIntStateOf(0) }
    val safeIdx = activeIdx.coerceIn(0, questions.lastIndex)
    val question = questions[safeIdx]
    val field = draft?.fields?.get(question.id) ?: PendingField()
    val textSpec = remember(question) { resolveQuestionTextInputSpec(question) }
    val groupSummary = remember(questions, draft, safeIdx) {
        buildPendingQuestionGroupSummary(questions, draft, safeIdx)
    }

    // Smooth zero-lag local text buffer synchronized with data-layer draft
    var localText by remember(card.interactionId, card.revision, question.id) { mutableStateOf(field.customText) }
    var lastDispatchedText by remember(card.interactionId, card.revision, question.id) { mutableStateOf(field.customText) }
    var inputFocused by remember(card.interactionId, card.revision, question.id) { mutableStateOf(false) }

    LaunchedEffect(field.customText) {
        if (field.customText != lastDispatchedText) {
            localText = field.customText
            lastDispatchedText = field.customText
        }
    }

    val bodyScroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 330.dp)
            .verticalScroll(bodyScroll),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Multi-question step selector (when > 1 question)
        if (questions.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                questions.forEachIndexed { idx, q ->
                    val qField = draft?.fields?.get(q.id)
                    val answered = qField != null && q.accepts(qField)
                    val isCurrent = idx == safeIdx
                    PendingChip(
                        spec = spec,
                        selected = isCurrent,
                        accentOverride = if (answered && !isCurrent) {
                            if (spec.paper) JournalPaper.pine(spec.night) else DreamColors.Live
                        } else spec.accent,
                        onClick = { activeIdx = idx },
                        horizontalPadding = 8.dp,
                        verticalPadding = 3.dp
                    ) {
                        Text(
                            text = "${idx + 1}/${questions.size}",
                            fontSize = 10.5.sp,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                            color = if (isCurrent) spec.accent else spec.inkSecondary
                        )
                        if (answered) {
                            PendingTinyCheckGlyph(
                                tint = if (spec.paper) JournalPaper.pine(spec.night) else DreamColors.Live,
                                modifier = Modifier.size(10.dp)
                            )
                        }
                    }
                }
            }
        }

        // Question header + prompt + mode / skip controls
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!question.header.isNullOrBlank()) {
                    Text(
                        text = question.header,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = spec.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                val modeBadge = when (question.mode) {
                    "multi" -> if (question.maxSelections != null) {
                        stringResource(R.string.chat_pending_q_mode_multi_max, question.maxSelections)
                    } else {
                        stringResource(R.string.chat_pending_q_mode_multi)
                    }
                    "text" -> stringResource(R.string.chat_pending_q_mode_text)
                    else -> stringResource(R.string.chat_pending_q_mode_single)
                }
                Text(
                    text = modeBadge,
                    fontSize = 10.5.sp,
                    color = spec.inkSecondary,
                    maxLines = 1
                )
                Spacer(Modifier.weight(1f))
                if (question.skippable) {
                    PendingChip(
                        spec = spec,
                        selected = field.skipped,
                        enabled = status.canEdit,
                        onClick = {
                            if (status.canEdit) {
                                val nextSkipped = !field.skipped
                                if (nextSkipped) {
                                    localText = ""
                                    lastDispatchedText = ""
                                }
                                controller.setSkipped(state.ref(card), question.id, nextSkipped)
                            }
                        },
                        horizontalPadding = 7.dp,
                        verticalPadding = 3.dp
                    ) {
                        Text(
                            text = stringResource(if (field.skipped) R.string.chat_qa_skipped_tag else R.string.chat_pending_skip_question),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (field.skipped) spec.accent else spec.inkSecondary
                        )
                    }
                }
            }
            Text(
                text = question.prompt,
                fontSize = 13.5.sp,
                lineHeight = 18.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = if (spec.usesSerifTitle) FontFamily.Serif else FontFamily.Default,
                color = spec.inkPrimary
            )
        }

        // Full-width horizontal option cards (Bars 1, 2, ...) + unified free-text opinion bar (Bar 3)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (status.canEdit && !field.skipped) 1f else 0.58f),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            if (question.mode != "text") {
                question.options.forEach { option ->
                    val isSelected = option.id in field.optionIds
                    PendingOptionRowSurface(
                        spec = spec,
                        selected = isSelected,
                        enabled = status.canEdit && !field.skipped,
                        onClick = {
                            if (!status.canEdit || field.skipped) return@PendingOptionRowSurface
                            val plan = computeOptionTogglePlan(question, field, option.id) ?: return@PendingOptionRowSurface
                            val ref = state.ref(card)
                            controller.setOptions(ref, question.id, plan.nextOptionIds)
                            if (plan.clearCustomText) {
                                localText = ""
                                lastDispatchedText = ""
                                controller.setCustomText(ref, question.id, "")
                            }
                        }
                    ) {
                        if (question.mode == "multi") {
                            PendingCheckBoxGlyph(
                                selected = isSelected,
                                tint = spec.accent,
                                mutedTint = spec.inkSecondary.copy(alpha = 0.52f),
                                modifier = Modifier.size(17.dp)
                            )
                        } else {
                            PendingRadioGlyph(
                                selected = isSelected,
                                tint = spec.accent,
                                mutedTint = spec.inkSecondary.copy(alpha = 0.52f),
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = option.label,
                                    fontSize = 13.sp,
                                    lineHeight = 17.5.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = spec.inkPrimary,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (option.recommended) {
                                    Text(
                                        text = stringResource(R.string.chat_pending_recommended),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = spec.accent
                                    )
                                }
                            }
                            if (!option.description.isNullOrBlank()) {
                                Text(
                                    text = option.description,
                                    fontSize = 11.5.sp,
                                    lineHeight = 15.5.sp,
                                    color = spec.inkSecondary
                                )
                            }
                        }
                    }
                }
            }

            // Independent full-width horizontal free-text opinion bar (visually unified with option bars)
            if (textSpec.visible) {
                PendingInputSurface(
                    spec = spec,
                    focused = inputFocused,
                    hasText = localText.isNotBlank()
                ) {
                    Box(modifier = Modifier.padding(top = 2.dp)) {
                        PendingOpinionQuillGlyph(
                            tint = if (inputFocused || localText.isNotBlank()) spec.accent else spec.inkSecondary.copy(alpha = 0.72f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BasicTextField(
                            value = localText,
                            onValueChange = { next ->
                                if (!status.canEdit || field.skipped) return@BasicTextField
                                val plan = computeCustomTextEditPlan(question, field, next)
                                localText = plan.nextText
                                lastDispatchedText = plan.nextText
                                val ref = state.ref(card)
                                controller.setCustomText(ref, question.id, plan.nextText)
                                if (plan.clearOptions) {
                                    controller.setOptions(ref, question.id, emptyList())
                                }
                            },
                            enabled = status.canEdit && !field.skipped,
                            textStyle = TextStyle(
                                color = spec.inkPrimary,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                fontWeight = FontWeight.Normal
                            ),
                            cursorBrush = SolidColor(spec.accent),
                            minLines = 1,
                            maxLines = 4,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { inputFocused = it.isFocused },
                            decorationBox = { innerTextField ->
                                Box(modifier = Modifier.fillMaxWidth()) {
                                    if (localText.isEmpty()) {
                                        val placeholderText = textSpec.placeholderRes?.let { stringResource(it) } ?: textSpec.placeholder
                                        Text(
                                            text = placeholderText,
                                            fontSize = 12.5.sp,
                                            lineHeight = 18.sp,
                                            color = spec.inkSecondary.copy(alpha = 0.75f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    innerTextField()
                                }
                            }
                        )
                        val helperText = textSpec.helperHintRes?.let { stringResource(it) } ?: textSpec.helperHint
                        if (!helperText.isNullOrBlank()) {
                            Text(
                                text = helperText,
                                fontSize = 10.5.sp,
                                color = spec.inkSecondary.copy(alpha = 0.85f)
                            )
                        }
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(9.dp))

    // Bottom confirm bar: left selection summary, right explicit submit button
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val localizedSummary = when {
            status.phase == PendingCardPhase.SUBMITTING -> stringResource(R.string.chat_pending_submitting_answer)
            groupSummary.activeQuestionSummaryRes != null -> {
                if (groupSummary.activeQuestionSummaryArgs.isEmpty()) {
                    stringResource(groupSummary.activeQuestionSummaryRes)
                } else {
                    stringResource(groupSummary.activeQuestionSummaryRes, *groupSummary.activeQuestionSummaryArgs.toTypedArray())
                }
            }
            else -> groupSummary.activeQuestionSummary
        }
        Text(
            text = localizedSummary,
            fontSize = 11.5.sp,
            color = spec.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (questions.size > 1 && safeIdx < questions.lastIndex && !status.canSubmit) {
            PendingChip(
                spec = spec,
                selected = false,
                onClick = { activeIdx = safeIdx + 1 },
                horizontalPadding = 10.dp,
                verticalPadding = 6.dp
            ) {
                Text(
                    text = stringResource(R.string.chat_pending_next_question),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = spec.accent,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        PendingPrimaryButton(
            spec = spec,
            label = stringResource(R.string.chat_pending_submit_answer),
            enabled = status.canSubmit,
            danger = false,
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
                        color = spec.primaryButtonContent
                    )
                }
            } else null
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

// ---------------------------------------------------------------------------
// Surface dispatch wrappers (strictly parameter-driven; zero LocalPaperJournal)
// ---------------------------------------------------------------------------

@Composable
private fun PendingCardSurface(
    spec: PendingInteractionSurfaceSpec,
    emphasizedAccent: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    if (spec.paper) {
        PaperPendingCardSurface(spec = spec, modifier = modifier, emphasizedAccent = emphasizedAccent, content = content)
    } else {
        GlassPendingCardSurface(spec = spec, modifier = modifier, emphasizedAccent = emphasizedAccent, content = content)
    }
}

@Composable
private fun PendingOptionRowSurface(
    spec: PendingInteractionSurfaceSpec,
    selected: Boolean,
    enabled: Boolean,
    accentOverride: Color? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    if (spec.paper) {
        PaperPendingOptionRowSurface(
            spec = spec,
            selected = selected,
            enabled = enabled,
            accentOverride = accentOverride,
            onClick = onClick,
            modifier = modifier,
            content = content
        )
    } else {
        GlassPendingOptionRowSurface(
            spec = spec,
            selected = selected,
            enabled = enabled,
            accentOverride = accentOverride,
            onClick = onClick,
            modifier = modifier,
            content = content
        )
    }
}

@Composable
private fun PendingInputSurface(
    spec: PendingInteractionSurfaceSpec,
    focused: Boolean,
    hasText: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    if (spec.paper) {
        PaperPendingInputSurface(spec = spec, focused = focused, hasText = hasText, modifier = modifier, content = content)
    } else {
        GlassPendingInputSurface(spec = spec, focused = focused, hasText = hasText, modifier = modifier, content = content)
    }
}

@Composable
private fun PendingDetailBox(
    spec: PendingInteractionSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    if (spec.paper) {
        PaperPendingDetailBox(spec = spec, modifier = modifier, content = content)
    } else {
        GlassPendingDetailBox(spec = spec, modifier = modifier, content = content)
    }
}

@Composable
private fun PendingPrimaryButton(
    spec: PendingInteractionSurfaceSpec,
    label: String,
    enabled: Boolean,
    danger: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null
) {
    if (spec.paper) {
        PaperPendingPrimaryButton(
            spec = spec,
            label = label,
            enabled = enabled,
            danger = danger,
            busy = busy,
            onClick = onClick,
            modifier = modifier,
            leading = leading
        )
    } else {
        GlassPendingPrimaryButton(
            spec = spec,
            label = label,
            enabled = enabled,
            danger = danger,
            busy = busy,
            onClick = onClick,
            modifier = modifier,
            leading = leading
        )
    }
}

@Composable
private fun PendingChip(
    spec: PendingInteractionSurfaceSpec,
    selected: Boolean = false,
    accentOverride: Color? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    horizontalPadding: Dp = 8.dp,
    verticalPadding: Dp = 4.dp,
    content: @Composable RowScope.() -> Unit
) {
    if (spec.paper) {
        PaperPendingChip(
            spec = spec,
            selected = selected,
            accentOverride = accentOverride,
            enabled = enabled,
            onClick = onClick,
            horizontalPadding = horizontalPadding,
            verticalPadding = verticalPadding,
            content = content
        )
    } else {
        GlassPendingChip(
            spec = spec,
            selected = selected,
            accentOverride = accentOverride,
            enabled = enabled,
            onClick = onClick,
            horizontalPadding = horizontalPadding,
            verticalPadding = verticalPadding,
            content = content
        )
    }
}

@Composable
private fun PendingHomeBannerSurface(
    spec: PendingInteractionSurfaceSpec,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    if (spec.paper) {
        PaperPendingHomeBannerSurface(spec = spec, onClick = onClick, modifier = modifier, content = content)
    } else {
        GlassPendingHomeBannerSurface(spec = spec, onClick = onClick, modifier = modifier, content = content)
    }
}

@Composable
private fun PendingModalSheet(
    paper: Boolean,
    night: Boolean,
    palette: String,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    if (paper) {
        PaperPendingModalSheet(night = night, palette = palette, onDismissRequest = onDismissRequest, content = content)
    } else {
        GlassPendingModalSheet(night = night, palette = palette, onDismissRequest = onDismissRequest, content = content)
    }
}

// ---------------------------------------------------------------------------
// Pure vector Canvas icons (strictly zero emoji, zero GlassProbe dependency)
// ---------------------------------------------------------------------------

@Composable
private fun PendingRadioGlyph(
    selected: Boolean,
    tint: Color,
    mutedTint: Color,
    modifier: Modifier = Modifier.size(17.dp)
) {
    Canvas(modifier) {
        val sw = 1.6.dp.toPx()
        val r = (size.minDimension - sw) * 0.5f
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        drawCircle(
            color = if (selected) tint else mutedTint,
            radius = r,
            center = center,
            style = Stroke(width = sw)
        )
        if (selected) {
            drawCircle(
                color = tint,
                radius = r * 0.52f,
                center = center
            )
        }
    }
}

@Composable
private fun PendingCheckBoxGlyph(
    selected: Boolean,
    tint: Color,
    mutedTint: Color,
    modifier: Modifier = Modifier.size(17.dp)
) {
    Canvas(modifier) {
        val sw = 1.55.dp.toPx()
        val inset = sw * 0.5f
        val cr = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        val boxSize = Size(size.width - sw, size.height - sw)
        if (selected) {
            drawRoundRect(color = tint, topLeft = Offset(inset, inset), size = boxSize, cornerRadius = cr)
            val tick = Path().apply {
                moveTo(size.width * 0.26f, size.height * 0.52f)
                lineTo(size.width * 0.44f, size.height * 0.70f)
                lineTo(size.width * 0.76f, size.height * 0.34f)
            }
            drawPath(
                path = tick,
                color = Color.White,
                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        } else {
            drawRoundRect(
                color = mutedTint,
                topLeft = Offset(inset, inset),
                size = boxSize,
                cornerRadius = cr,
                style = Stroke(width = sw)
            )
        }
    }
}

@Composable
private fun PendingTinyCheckGlyph(
    tint: Color,
    modifier: Modifier = Modifier.size(10.dp)
) {
    Canvas(modifier) {
        val tick = Path().apply {
            moveTo(size.width * 0.16f, size.height * 0.52f)
            lineTo(size.width * 0.42f, size.height * 0.78f)
            lineTo(size.width * 0.86f, size.height * 0.24f)
        }
        drawPath(
            path = tick,
            color = tint,
            style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
private fun PendingOpinionQuillGlyph(
    tint: Color,
    modifier: Modifier = Modifier.size(16.dp)
) {
    Canvas(modifier) {
        val sw = 1.4.dp.toPx()
        val w = size.width
        val h = size.height
        val nib = Path().apply {
            moveTo(w * 0.20f, h * 0.80f)
            lineTo(w * 0.26f, h * 0.58f)
            lineTo(w * 0.68f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.32f)
            lineTo(w * 0.42f, h * 0.74f)
            close()
        }
        drawPath(nib, tint, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(
            color = tint,
            start = Offset(w * 0.20f, h * 0.86f),
            end = Offset(w * 0.82f, h * 0.86f),
            strokeWidth = sw * 0.9f,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun PendingShieldGlyph(
    tint: Color,
    modifier: Modifier = Modifier.size(13.dp)
) {
    Canvas(modifier) {
        val sw = 1.35.dp.toPx()
        val w = size.width
        val h = size.height
        val shield = Path().apply {
            moveTo(w * 0.50f, h * 0.10f)
            lineTo(w * 0.86f, h * 0.24f)
            lineTo(w * 0.82f, h * 0.56f)
            quadraticTo(w * 0.72f, h * 0.80f, w * 0.50f, h * 0.92f)
            quadraticTo(w * 0.28f, h * 0.80f, w * 0.18f, h * 0.56f)
            lineTo(w * 0.14f, h * 0.24f)
            close()
        }
        drawPath(shield, tint, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun PendingLockGlyph(
    tint: Color,
    modifier: Modifier = Modifier.size(12.5.dp)
) {
    Canvas(modifier) {
        val sw = 1.3.dp.toPx()
        val w = size.width
        val h = size.height
        val shackle = Path().apply {
            moveTo(w * 0.32f, h * 0.46f)
            lineTo(w * 0.32f, h * 0.32f)
            quadraticTo(w * 0.32f, h * 0.14f, w * 0.50f, h * 0.14f)
            quadraticTo(w * 0.68f, h * 0.14f, w * 0.68f, h * 0.32f)
            lineTo(w * 0.68f, h * 0.46f)
        }
        drawPath(shackle, tint, style = Stroke(width = sw, cap = StrokeCap.Round))
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.20f, h * 0.46f),
            size = Size(w * 0.60f, h * 0.42f),
            cornerRadius = CornerRadius(2.2.dp.toPx(), 2.2.dp.toPx()),
            style = Stroke(width = sw)
        )
    }
}
