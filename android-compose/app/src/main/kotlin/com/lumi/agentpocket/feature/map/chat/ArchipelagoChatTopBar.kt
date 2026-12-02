package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule

@Composable
internal fun BoxScope.ArchipelagoChatTopBar(
    state: ChatProjection,
    continuity: ChatContinuity,
    onBack: () -> Unit,
    onToggleNight: () -> Unit,
    onCyclePalette: () -> Unit,
    onCycleStreamPace: () -> Unit,
    onSelectEdgeHandleSide: (Boolean) -> Unit = {},
    onToggleMapMode: () -> Unit,
    onToggleLandscape: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAppUpdate: () -> Unit,
    onStop: () -> Unit,
    onSessionMenu: (Boolean) -> Unit,
    onFetchOutline: () -> Unit,
    onFetchModelSettings: () -> Unit,
    onFetchAiStudioConfig: () -> Unit,
    onRefreshStatus: () -> Unit,
    session: SessionProjection,
    paper: Boolean,
    surfaces: ChatSurfaces,
    pureReadingMode: Boolean,
    onReadingModeChange: (Boolean) -> Unit,
    onHeightChange: (Int) -> Unit,
    statusTopDp: Dp,
    hasModelSettings: Boolean,
    onOpenSessionInfo: () -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onOpenAiStudioControls: () -> Unit,
    onOpenCodexPermissions: (() -> Unit)? = null,
    onOpenAntigravityPermissions: (() -> Unit)? = null,
    onOpenXmlTagRules: () -> Unit,
    subagents: SubagentCounts,
    chromeTuck: ImmersiveChromeBarBinding? = null,
) {
    val night = state.nightMode
    val palette = state.themePalette
    val inkMain = DreamColors.inkPrimary(night, palette)
    val inkSub = if (paper) DreamColors.inkSecondary(night, palette) else DreamColors.chatSecondary(night, palette)
    val accent = DreamColors.themeAccent(palette, night)
    var showRenameDialog by continuity.showRenameDialog
    var showOutlineSheet by continuity.showOutlineSheet
    var showModelSettingsSheet by continuity.showModelSettingsSheet
    var showQuickModelSheet by continuity.showQuickModelSheet
    val showHeaderMenu by continuity.showHeaderMenu
    var showSubagentsSheet by continuity.showSubagentsSheet
    var showRunProgressSheet by continuity.showRunProgressSheet
    val isAiStudioSession = session.agent == "aistudio"
    val isSecondary = session.isSecondarySession()
    val secondarySessionRunning = isSecondary && isChatSessionRunning(
        chatStatus = state.chatStatus,
        sessionStatus = session.status,
        runProgress = state.runProgress
    )
    val openSubagentDashboard: () -> Unit = {
        when {
            subagents.total > 0 -> showSubagentsSheet = true
            state.runProgress != null || state.lastCompletedRunProgress != null ||
                state.liveTools.isNotEmpty() || state.planSteps.isNotEmpty() -> {
                showRunProgressSheet = true
            }
            else -> {
                onRefreshStatus()
                showModelSettingsSheet = true
            }
        }
    }

    // Paper Journal keeps its opaque warm stationery dissolve untouched;
    // Liquid Glass top scroll-edge feathering is rendered by ProgressiveScrollEdgeTop in ArchipelagoChatScreen.
    if (paper) {
        val scrimBg = MaterialTheme.colorScheme.background
        val topChromeTucked = chromeTuck?.side != null && chromeTuck.side != ChromeTuckSide.NONE
        val topScrimHeight by animateDpAsState(
            targetValue = statusTopDp + if (pureReadingMode || topChromeTucked) 18.dp else 46.dp,
            animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
            label = "archipelagoPaperTopScrimHeight",
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(topScrimHeight)
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to scrimBg.copy(alpha = if (night) 0.98f else 0.96f),
                            0.62f to scrimBg.copy(alpha = if (night) 0.80f else 0.78f),
                            1.0f to Color.Transparent
                        )
                    )
                )
        )
    }
    val reduceMotion = LocalReduceMotion.current
    // Symmetrical Top Liquid Glass Floating Island (mirrors bottom composer's 24dp squircle & compact horizontal margins)
    AnimatedVisibility(
        visible = !pureReadingMode,
        enter = if (reduceMotion) fadeIn(tween(80)) else fadeIn() + slideInVertically { -it / 2 },
        exit = if (reduceMotion) fadeOut(tween(80)) else fadeOut() + slideOutVertically { -it / 2 },
        modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
    ) {
        val islandContent: @Composable () -> Unit = {
        val displayStatus = SessionDisplayStatusResolver.resolve(
            status = state.chatStatus,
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
        val statusDotColor = SessionDisplayStatusResolver.accentColor(displayStatus, night, inkSub.copy(alpha = 0.50f))
        val badgeBackingColor = if (paper) {
            JournalPaper.page(night)
        } else {
            resolveChatFloatingIslandCore(night = night, palette = palette).copy(alpha = 0.96f)
        }
        val iconWellBg = if (paper) {
            JournalPaper.inset(night)
        } else {
            resolveGlassMaterialSpec(GlassMaterialTier.INLAY_CONTROL, night, palette).inlayFill
        }
        val islandDivider = if (night) Color.White.copy(alpha = 0.14f) else inkMain.copy(alpha = 0.10f)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { onHeightChange(it.height) }
                .then(if (paper) Modifier.background(JournalPaper.page(night)) else Modifier)
                .statusBarsPadding()
                .padding(
                    horizontal = if (paper) 0.dp else ChatTopBarMetrics.GLASS_ISLAND_HORIZONTAL_MARGIN_DP.dp,
                    vertical = if (paper) 0.dp else 6.dp
                )
                .then(surfaces.bar(night, accent, composer = false))
                .padding(
                    start = ChatTopBarMetrics.GLASS_INNER_HORIZONTAL_PADDING_DP.dp,
                    end = ChatTopBarMetrics.GLASS_INNER_HORIZONTAL_PADDING_DP.dp,
                    top = 8.dp,
                    bottom = 6.dp
                )
        ) {
            val backDesc = stringResource(R.string.common_back)
            val backToHomeDesc = stringResource(R.string.chat_menu_back_to_home)
            val sessionInfoDesc = stringResource(R.string.chat_session_info_open_desc)
            val pureReadingDesc = stringResource(R.string.chat_topbar_pure_reading)
            val mapOrientationDesc = stringResource(if (state.landscapeMap) R.string.chat_topbar_portrait_map else R.string.chat_topbar_landscape_map)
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
            // Row 1: Compact frameless Back chevron (44x42dp invisible hit target) + Avatar w/ corner presence badge + 2-line Title + 2-icon Right Cluster
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ChatTopBarMetrics.TOP_BAR_MAIN_ROW_SPACING_DP.dp)
            ) {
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
                    ChatTopBarBackChevronIcon(tint = inkMain, size = 16.dp)
                }

                // Platform icon with bottom-right live presence corner badge (eliminates dead idle subtitle row)
                val showPresenceRing = presenceState == AgentPresenceVisualState.RUNNING ||
                    presenceState == AgentPresenceVisualState.WAITING
                Box(modifier = Modifier.padding(start = 2.dp).wrapContentSize()) {
                    Box(
                        modifier = Modifier
                            .then(
                                if (showPresenceRing) {
                                    Modifier.border(
                                        width = 1.15.dp,
                                        color = statusDotColor.copy(alpha = if (isWaiting) 0.72f else 0.58f),
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .padding(if (showPresenceRing) 1.dp else 0.dp)
                    ) {
                        PocketRoleTile(
                            roleKey = session.agent,
                            size = ChatTopBarMetrics.GLASS_ROLE_TILE_SIZE_DP.dp,
                            nightMode = night
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = 3.dp, y = 3.dp)
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(badgeBackingColor)
                            .border(0.85.dp, badgeBackingColor, CircleShape)
                    ) {
                        AgentPresenceIndicator(
                            state = presenceState,
                            night = night,
                            paper = paper,
                            idleColor = statusDotColor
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
                        fontSize = 13.5.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = inkMain,
                        maxLines = ChatTopBarMetrics.TOP_BAR_TITLE_MAX_LINES,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SPACING_DP.dp)
                ) {
                // Pure Reading Mode / Map Orientation (pure vector icon button matching adjacent orbs)
                if (!state.useMapMode) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SIZE_DP.dp)
                            .clip(CircleShape)
                            .chatChromeInlay(paper, iconWellBg)
                            .semantics { contentDescription = pureReadingDesc }
                            .clickable { onReadingModeChange(true) }
                    ) {
                        Canvas(Modifier.size(14.5.dp)) {
                            val sw = 1.45.dp.toPx()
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
                            drawPath(leftPage, inkMain, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                            drawPath(rightPage, inkMain, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                            drawLine(inkMain, Offset(size.width * .50f, size.height * .26f), Offset(size.width * .50f, size.height * .80f), sw, cap = StrokeCap.Round)
                        }
                    }
                } else {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SIZE_DP.dp)
                            .clip(CircleShape)
                            .chatChromeInlay(paper, iconWellBg)
                            .semantics { contentDescription = mapOrientationDesc }
                            .clickable(onClick = onToggleLandscape)
                    ) {
                        Canvas(Modifier.size(14.5.dp)) {
                            val sw = 1.45.dp.toPx()
                            val r = 2.2.dp.toPx()
                            if (state.landscapeMap) {
                                // Show portrait phone frame when currently landscape
                                drawRoundRect(
                                    color = inkMain,
                                    topLeft = Offset(size.width * 0.25f, size.height * 0.12f),
                                    size = androidx.compose.ui.geometry.Size(size.width * 0.50f, size.height * 0.76f),
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r),
                                    style = Stroke(width = sw)
                                )
                            } else {
                                // Show landscape frame when currently portrait
                                drawRoundRect(
                                    color = inkMain,
                                    topLeft = Offset(size.width * 0.12f, size.height * 0.25f),
                                    size = androidx.compose.ui.geometry.Size(size.width * 0.76f, size.height * 0.50f),
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r),
                                    style = Stroke(width = sw)
                                )
                            }
                        }
                    }
                }

                // More Menu (with live update indicator dot)
                Box {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SIZE_DP.dp)
                            .clip(CircleShape)
                            .chatChromeInlay(paper, iconWellBg)
                            .semantics { contentDescription = moreDesc }
                            .clickable { onSessionMenu(true) }
                    ) {
                        Canvas(Modifier.size(14.5.dp)) {
                            val r = 1.55.dp.toPx()
                            val cy = size.height * 0.5f
                            drawCircle(inkMain, r, Offset(size.width * 0.20f, cy))
                            drawCircle(inkMain, r, Offset(size.width * 0.50f, cy))
                            drawCircle(inkMain, r, Offset(size.width * 0.80f, cy))
                        }
                    }
                    if (state.appUpdate.hasUnreadUpdate || state.appUpdate.downloading) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = (-1).dp, y = 1.dp)
                                .size(7.5.dp)
                                .clip(CircleShape)
                                .background(DreamColors.Live)
                                .border(1.2.dp, if (night) Color(0xFF0B0D14) else Color.White, CircleShape)
                        )
                    }
                    // Hand focus to the opening sheet immediately, including Back during its entrance.
                    if (!showOutlineSheet) ChatOverflowMenu(
                        expanded = showHeaderMenu,
                        session = session,
                        appUpdate = state.appUpdate,
                        streamPacePreset = state.streamPacePreset,
                        edgeHandleLeft = state.edgeHandleLeft,
                        useMapMode = state.useMapMode,
                        subagents = subagents,
                        secondarySessionRunning = secondarySessionRunning,
                        night = night,
                        palette = palette,
                        onSessionMenu = onSessionMenu,
                        onOpenAppUpdate = onOpenAppUpdate,
                        onOpenSearch = onOpenSearch,
                        onOpenOutline = {
                            onFetchOutline()
                            showOutlineSheet = true
                        },
                        onOpenAiStudio = {
                            onFetchAiStudioConfig()
                            onOpenAiStudioControls()
                        },
                        onOpenCodexPermissions = onOpenCodexPermissions,
                        onOpenAntigravityPermissions = onOpenAntigravityPermissions,
                        onOpenXmlRules = onOpenXmlTagRules,
                        onOpenSubagents = openSubagentDashboard,
                        onToggleMapMode = onToggleMapMode,
                        onToggleNight = onToggleNight,
                        onCyclePalette = onCyclePalette,
                        onCycleStreamPace = onCycleStreamPace,
                        onSelectEdgeHandleSide = onSelectEdgeHandleSide,
                        onRenameRequest = { showRenameDialog = true },
                        onOpenSettings = onOpenSettings
                    )
                }
                }

                val stopAction = SessionCapabilities.resolveStopAction(session.capabilities, state.chatStatus)
                if (stopAction == SessionCapabilities.StopAction.EMERGENCY_STOP) {
                    Surface(
                        color = DreamColors.Danger.copy(alpha = 0.92f),
                        shape = ContinuousCapsule,
                        modifier = Modifier
                            .semantics { contentDescription = stopAction.contentDesc }
                            .clickable(onClick = onStop)
                    ) {
                        Text(stopAction.label, fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                }
            }

            // Crisp hairline separator + lightweight frameless model/permission/subagent/context strip
            HorizontalDivider(
                thickness = 0.6.dp,
                color = islandDivider,
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 5.dp)
            )
            // Header Row 2: Model + Thinking Pill (left), Pure-Icon Permission Shield, Subagent Inspector, Context Ring (right)
            // Every embedded control in Row 2 shares the exact 28.dp optical instrument height.
            val openPermissions: (() -> Unit)? = when (resolveComposerPermissionPlatform(session.agent, session.id)) {
                ComposerPermissionPlatform.CODEX -> onOpenCodexPermissions
                ComposerPermissionPlatform.ANTIGRAVITY -> onOpenAntigravityPermissions
                null -> null
            }
            ChatTopSummaryStrip(
                state = state,
                hasModelSettings = hasModelSettings,
                night = night,
                palette = palette,
                subagents = subagents,
                pillHeight = ChatTopBarMetrics.secondRowPillHeight,
                onOpenSubagents = openSubagentDashboard,
                onOpenModelPanel = {
                    if (isAiStudioSession) {
                        onFetchAiStudioConfig()
                        onOpenAiStudioControls()
                    } else if (hasModelSettings || state.modelSettings != null) {
                        if (state.modelSettings == null) onFetchModelSettings()
                        showQuickModelSheet = true
                    } else {
                        onRefreshStatus()
                        showModelSettingsSheet = true
                    }
                },
                onOpenContextPanel = {
                    if (hasModelSettings && state.modelSettings == null) onFetchModelSettings()
                    onRefreshStatus()
                    showModelSettingsSheet = true
                },
                onOpenPermissions = openPermissions,
                onOpenGoalStatus = {
                    continuity.showGoalInspectorSheet.value = true
                    continuity.goalCardExpandNonce.intValue += 1
                }
            )
        }
        }
        if (chromeTuck != null) {
            ImmersiveTuckableChromeBar(binding = chromeTuck, content = islandContent)
        } else {
            islandContent()
        }
    }

    // Minimal translucent exit pill while in Pure Reading Mode
    AnimatedVisibility(
        visible = pureReadingMode,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.TopEnd)
            .statusBarsPadding()
            .padding(top = 6.dp, end = 10.dp)
    ) {
        val exitPureDesc = stringResource(R.string.chat_exit_pure_reading_desc)
        val exitPillMod = if (paper) {
            Modifier
                .semantics { contentDescription = exitPureDesc }
                .journalCard(night = night, cornerRadius = 6.dp, note = true)
                .clickable { onReadingModeChange(false) }
                .padding(horizontal = 11.dp, vertical = 6.dp)
        } else {
            Modifier
                .semantics { contentDescription = exitPureDesc }
                .liquidGlassTier(
                    tier = GlassMaterialTier.FLOATING_GEM,
                    shape = ContinuousCapsule,
                    night = night,
                    palette = palette,
                    tint = accent,
                    elevation = 4.dp
                )
                .clickable { onReadingModeChange(false) }
                .padding(horizontal = 11.dp, vertical = 6.dp)
        }
        Box(modifier = exitPillMod) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
                Text(
                    text = stringResource(R.string.chat_exit_pure_reading),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkMain.copy(alpha = 0.88f)
                )
            }
        }
    }
}

@Composable
internal fun HeaderPill(label: String, desc: String = label, nightMode: Boolean = false, onClick: () -> Unit) {
    if (TRACE_GLASS) GlassProbe.hit("HeaderPill")
    val bg = if (nightMode) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.045f)
    Box(
        modifier = Modifier
            .semantics { contentDescription = desc }
            .height(30.dp)
            .clip(ContinuousCapsule)
            .glassInlay(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = DreamColors.inkPrimary(nightMode))
    }
}

@Composable
internal fun ChatHeaderIconButton(
    desc: String,
    night: Boolean,
    active: Boolean = false,
    accent: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit
) {
    val inlayBg = when {
        active -> accent.copy(alpha = if (night) 0.24f else 0.14f)
        night -> Color.White.copy(alpha = 0.08f)
        else -> Color(0xFF0F172A).copy(alpha = 0.055f)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(31.dp)
            .clip(CircleShape)
            .glassInlay(inlayBg)
            .semantics { contentDescription = desc }
            .clickable(onClick = onClick),
        content = content
    )
}
