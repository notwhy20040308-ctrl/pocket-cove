package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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

    LaunchedEffect(items, state.outcomes, state.data.operations) {
        val noticeRes = detectSettledPendingInteractionNoticeRes(previousFocused, items, state.outcomes, state.data.operations)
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
        var sheetCollapsed by remember(focused.card.interactionId) { mutableStateOf(false) }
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
                    collapsed = sheetCollapsed,
                    onToggleCollapsed = { sheetCollapsed = !sheetCollapsed },
                    onSelectCard = { sheetSelectedId = it },
                    showCollapseControl = focused.card.kind == "question",
                    sessionLabelOverride = activeMatchedSession?.displayTitle ?: platformName(focused.card.platform)
                )
            }
        }
    }
}
