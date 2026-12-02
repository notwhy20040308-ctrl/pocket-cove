package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalSessionNavigationController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun JournalChatTopBar(
    session: SessionProjection,
    chatStatus: String,
    chatStatusExtra: String,
    hasLiveTools: Boolean,
    appUpdate: AppUpdater.AppUpdateUiState,
    streamPacePreset: StreamingRenderPacer.PacePreset,
    edgeHandleLeft: Boolean = false,
    subagents: SubagentCounts,
    night: Boolean,
    palette: String,
    showHeaderMenu: Boolean,
    edgeLevel: () -> Int,
    onHeightChange: (Int) -> Unit,
    onBack: () -> Unit,
    onToggleNight: () -> Unit,
    onEnterReadingMode: () -> Unit,
    onSessionMenu: (Boolean) -> Unit,
    onOpenAppUpdate: () -> Unit,
    onOpenSearch: () -> Unit = {},
    onOpenOutline: () -> Unit,
    onOpenSessionInfo: () -> Unit = {},
    onOpenAiStudio: () -> Unit,
    onOpenCodexPermissions: (() -> Unit)? = null,
    onOpenAntigravityPermissions: (() -> Unit)? = null,
    onOpenXmlRules: () -> Unit,
    onOpenSubagents: () -> Unit,
    onToggleMapMode: () -> Unit,
    onCyclePalette: () -> Unit,
    onCycleStreamPace: () -> Unit,
    onSelectEdgeHandleSide: (Boolean) -> Unit = {},
    onRenameRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    onStop: () -> Unit,
    telemetry: @Composable () -> Unit,
) {
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val seal = JournalPaper.margin(night)
    val displayStatus = SessionDisplayStatusResolver.resolve(
        status = chatStatus,
        activeSubagentCount = maxOf(subagents.active, session.activeSubagentCount),
        backgroundActive = session.backgroundActive
    )
    val pendingController = LocalPendingInteractionsController.current
    val pendingState = pendingController?.state?.collectAsState()?.value
    val hasPendingInteraction = remember(pendingState?.data?.cards, session.id) {
        pendingState?.items(session.id)?.isNotEmpty() == true
    }
    val presenceState = rememberAgentPresenceState(
        sessionId = session.id,
        displayStatus = displayStatus,
        hasPendingInteraction = hasPendingInteraction
    )
    val isWaiting = displayStatus.kind == SessionDisplayKind.WAITING || hasPendingInteraction
    val statusDot = when {
        isWaiting -> JournalPaper.warn(night)
        displayStatus.hasActiveIndicator -> JournalPaper.pine(night)
        else -> inkMuted
    }
    val badgeBacking = JournalPaper.page(night)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { onHeightChange(it.height) }
            .journalFolio(night, topBar = true, level = edgeLevel)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = ChatTopBarMetrics.PAPER_HORIZONTAL_PADDING_DP.dp,
                    end = ChatTopBarMetrics.PAPER_HORIZONTAL_PADDING_DP.dp,
                    top = 9.dp,
                    bottom = 8.dp
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ChatTopBarMetrics.TOP_BAR_MAIN_ROW_SPACING_DP.dp)
        ) {
            val backDesc = stringResource(R.string.common_back)
            val backToHomeDesc = stringResource(R.string.chat_menu_back_to_home)
            val sessionInfoDesc = stringResource(R.string.chat_session_info_open_desc)
            val pureReadingDesc = stringResource(R.string.chat_topbar_pure_reading)
            val moreDesc = stringResource(R.string.chat_topbar_more_actions)
            val sessionNav = LocalSessionNavigationController.current
            val haptics = LocalHapticFeedback.current
            val backClickModifier = if (sessionNav.backStackDepth > 0) {
                Modifier.combinedClickable(
                    onClick = onBack,
                    onLongClickLabel = backToHomeDesc,
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        sessionNav.onBackToHome()
                    }
                )
            } else {
                Modifier.clickable(onClick = onBack)
            }
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .layout { measurable, _ ->
                        val hitW = ChatTopBarMetrics.TOP_BAR_BACK_HIT_TARGET_WIDTH_DP.dp.roundToPx()
                        val hitH = ChatTopBarMetrics.TOP_BAR_BACK_HIT_TARGET_HEIGHT_DP.dp.roundToPx()
                        val slotW = ChatTopBarMetrics.TOP_BAR_BACK_VISUAL_WIDTH_DP.dp.roundToPx()
                        val slotH = 36.dp.roundToPx()
                        val placeable = measurable.measure(Constraints.fixed(hitW, hitH))
                        layout(slotW, slotH) {
                            placeable.place(0, (slotH - hitH) / 2)
                        }
                    }
                    .semantics { contentDescription = backDesc }
                    .then(backClickModifier)
                    .padding(start = 3.dp)
            ) {
                ChatTopBarBackChevronIcon(tint = ink, size = 16.dp)
            }

            // Platform icon with crisp bottom-right presence corner badge (eliminates dead idle subtitle line)
            val showPresenceRing = presenceState == AgentPresenceVisualState.RUNNING ||
                presenceState == AgentPresenceVisualState.WAITING
            Box(modifier = Modifier.padding(start = 2.dp).wrapContentSize()) {
                Box(
                    modifier = Modifier
                        .then(
                            if (showPresenceRing) {
                                Modifier.border(
                                    width = 1.1.dp,
                                    color = statusDot.copy(alpha = 0.65f),
                                    shape = RoundedCornerShape(7.dp)
                                )
                            } else {
                                Modifier
                            }
                        )
                        .padding(if (showPresenceRing) 1.dp else 0.dp)
                ) {
                    PocketRoleTile(roleKey = session.agent, size = ChatTopBarMetrics.PAPER_ROLE_TILE_SIZE_DP.dp, nightMode = night)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 3.dp, y = 3.dp)
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(badgeBacking)
                        .border(0.85.dp, badgeBacking, CircleShape)
                ) {
                    AgentPresenceIndicator(
                        state = presenceState,
                        night = night,
                        paper = true,
                        idleColor = statusDot
                    )
                }
            }

            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 36.dp)
                    .semantics { contentDescription = sessionInfoDesc }
                    .clickable { onOpenSessionInfo() }
                    .padding(horizontal = ChatTopBarMetrics.TOP_BAR_TITLE_HORIZONTAL_PADDING_DP.dp)
            ) {
                Text(
                    text = localizedChatTopBarTitle(session),
                    fontSize = 14.5.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                    maxLines = ChatTopBarMetrics.TOP_BAR_TITLE_MAX_LINES,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Minimal ink-line action icons (2-button cluster: Pure Reading + More; Day/Night moved into overflow menu)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SPACING_DP.dp)
            ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SIZE_DP.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .semantics { contentDescription = pureReadingDesc }
                    .clickable { onEnterReadingMode() }
            ) {
                Canvas(Modifier.size(15.dp)) {
                    val sw = 1.4.dp.toPx()
                    val leftPage = Path().apply {
                        moveTo(size.width * .50f, size.height * .26f)
                        quadraticTo(size.width * .32f, size.height * .16f, size.width * .12f, size.height * .24f)
                        lineTo(size.width * .12f, size.height * .78f)
                        quadraticTo(size.width * .32f, size.height * .70f, size.width * .50f, size.height * .80f)
                    }
                    val rightPage = Path().apply {
                        moveTo(size.width * .50f, size.height * .26f)
                        quadraticTo(size.width * .68f, size.height * .16f, size.width * .88f, size.height * .24f)
                        lineTo(size.width * .88f, size.height * .78f)
                        quadraticTo(size.width * .68f, size.height * .70f, size.width * .50f, size.height * .80f)
                    }
                    drawPath(leftPage, ink, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawPath(rightPage, ink, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawLine(ink, Offset(size.width * .50f, size.height * .26f), Offset(size.width * .50f, size.height * .80f), sw, cap = StrokeCap.Round)
                }
            }

            Box {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SIZE_DP.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .semantics { contentDescription = moreDesc }
                        .clickable { onSessionMenu(true) }
                ) {
                    Canvas(Modifier.size(15.dp)) {
                        val r = 1.5.dp.toPx()
                        val cy = size.height * 0.5f
                        drawCircle(ink, r, Offset(size.width * 0.20f, cy))
                        drawCircle(ink, r, Offset(size.width * 0.50f, cy))
                        drawCircle(ink, r, Offset(size.width * 0.80f, cy))
                    }
                }
                if (appUpdate.hasUnreadUpdate || appUpdate.downloading) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = (-1).dp, y = 1.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(seal)
                    )
                }
                val isSecondary = session.isSecondarySession()
                val secondarySessionRunning = isSecondary && isChatSessionRunning(
                    chatStatus = chatStatus,
                    sessionStatus = session.status
                )
                ChatOverflowMenu(
                    expanded = showHeaderMenu,
                    session = session,
                    appUpdate = appUpdate,
                    streamPacePreset = streamPacePreset,
                    edgeHandleLeft = edgeHandleLeft,
                    useMapMode = false,
                    subagents = subagents,
                    secondarySessionRunning = secondarySessionRunning,
                    night = night,
                    palette = palette,
                    onSessionMenu = onSessionMenu,
                    onOpenAppUpdate = onOpenAppUpdate,
                    onOpenSearch = onOpenSearch,
                    onOpenOutline = onOpenOutline,
                    onOpenAiStudio = onOpenAiStudio,
                    onOpenCodexPermissions = onOpenCodexPermissions,
                    onOpenAntigravityPermissions = onOpenAntigravityPermissions,
                    onOpenXmlRules = onOpenXmlRules,
                    onOpenSubagents = onOpenSubagents,
                    onToggleMapMode = onToggleMapMode,
                    onToggleNight = onToggleNight,
                    onCyclePalette = onCyclePalette,
                    onCycleStreamPace = onCycleStreamPace,
                    onSelectEdgeHandleSide = onSelectEdgeHandleSide,
                    onRenameRequest = onRenameRequest,
                    onOpenSettings = onOpenSettings
                )
            }
            }

            val stopAction = SessionCapabilities.resolveStopAction(session.capabilities, chatStatus)
            if (stopAction == SessionCapabilities.StopAction.EMERGENCY_STOP) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(seal)
                        .semantics { contentDescription = stopAction.contentDesc }
                        .clickable(onClick = onStop)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(stopAction.label, fontSize = 11.sp, color = JournalPaper.onSeal(night), fontWeight = FontWeight.Bold)
                }
            }
        }

        telemetry()
        JournalEditorialRule(night = night, modifier = Modifier.padding(horizontal = 14.dp))
    }
}
