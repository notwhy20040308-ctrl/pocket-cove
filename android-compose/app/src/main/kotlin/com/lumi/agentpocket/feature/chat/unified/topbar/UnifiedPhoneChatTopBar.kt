package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.theme.LocalSessionNavigationController
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Phone & Portrait Pad two-row chat header:
 * Row 1 hosts back navigation, role tile, session title, and trailing actions;
 * Row 2 mounts the unified telemetry strip.
 */
@Composable
internal fun UnifiedPhoneChatTopBarContent(
    state: ChatProjection,
    session: SessionProjection,
    continuity: ChatContinuity,
    tokens: UiSkinTokens,
    hasModelSettings: Boolean,
    subagents: SubagentCounts,
    openPermissions: (() -> Unit)?,
    onBack: () -> Unit,
    onOpenSessionInfo: () -> Unit,
    onOpenSubagentDashboard: () -> Unit,
    onOpenModelPanel: () -> Unit,
    onOpenContextPanel: () -> Unit,
    trailingActions: @Composable () -> Unit,
) {
    val backDesc = stringResource(R.string.common_back)
    val backToHomeDesc = stringResource(R.string.chat_menu_back_to_home)
    val sessionInfoDesc = stringResource(R.string.chat_session_info_open_desc)
    val sessionNav = LocalSessionNavigationController.current
    val haptics = LocalHapticFeedback.current
    val backClickModifier = if (sessionNav.backStackDepth > 0) {
        Modifier.combinedClickable(
            onClick = onBack,
            onLongClickLabel = backToHomeDesc,
            onLongClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                sessionNav.onBackToHome()
            },
        )
    } else {
        Modifier.clickable(onClick = onBack)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ChatTopBarMetrics.TOP_BAR_MAIN_ROW_SPACING_DP.dp),
    ) {
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .layout { measurable, _ ->
                    val hitW = maxOf(ChatTopBarMetrics.TOP_BAR_BACK_HIT_TARGET_WIDTH_DP, UNIFIED_TOP_BAR_MIN_HIT_DP).dp.roundToPx()
                    val hitH = maxOf(ChatTopBarMetrics.TOP_BAR_BACK_HIT_TARGET_HEIGHT_DP, UNIFIED_TOP_BAR_MIN_HIT_DP).dp.roundToPx()
                    val slotW = ChatTopBarMetrics.TOP_BAR_BACK_VISUAL_WIDTH_DP.dp.roundToPx()
                    val slotH = 36.dp.roundToPx()
                    val placeable = measurable.measure(Constraints.fixed(hitW, hitH))
                    layout(slotW, slotH) {
                        placeable.place(0, (slotH - hitH) / 2)
                    }
                }
                .semantics { contentDescription = backDesc }
                .then(backClickModifier)
                .padding(start = 3.dp),
        ) {
            ChatTopBarBackChevronIcon(tint = tokens.colors.inkPrimary, size = 16.dp)
        }

        val roleTileSize = if (tokens.capabilities.floatingChrome) {
            ChatTopBarMetrics.GLASS_ROLE_TILE_SIZE_DP.dp
        } else {
            ChatTopBarMetrics.PAPER_ROLE_TILE_SIZE_DP.dp
        }
        Box(modifier = Modifier.padding(start = 2.dp).wrapContentSize()) {
            PocketRoleTile(
                roleKey = session.streamSource.ifBlank { session.agent },
                size = roleTileSize,
                nightMode = tokens.night,
            )
        }

        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 36.dp)
                .semantics { contentDescription = sessionInfoDesc }
                .clickable(onClick = onOpenSessionInfo)
                .padding(horizontal = ChatTopBarMetrics.TOP_BAR_TITLE_HORIZONTAL_PADDING_DP.dp, vertical = 2.dp),
        ) {
            Text(
                text = localizedChatTopBarTitle(session),
                fontFamily = tokens.typography.titleFont,
                fontSize = tokens.typography.topBarTitleSp.sp,
                lineHeight = (tokens.typography.topBarTitleSp + 4.5f).sp,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.inkPrimary,
                maxLines = ChatTopBarMetrics.TOP_BAR_TITLE_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
            )
        }

        trailingActions()
    }

    UnifiedTelemetryStrip(
        state = state,
        session = session,
        hasModelSettings = hasModelSettings,
        subagents = subagents,
        pillHeight = ChatTopBarMetrics.secondRowPillHeight,
        isLandscapePad = false,
        onOpenSubagents = onOpenSubagentDashboard,
        onOpenModelPanel = onOpenModelPanel,
        onOpenContextPanel = onOpenContextPanel,
        onOpenPermissions = openPermissions,
        onOpenGoalStatus = {
            continuity.showGoalInspectorSheet.value = true
            continuity.goalCardExpandNonce.intValue += 1
        },
        onOpenScheduledTasks = {
            continuity.showScheduledTasksSheet.value = true
        },
    )
}
