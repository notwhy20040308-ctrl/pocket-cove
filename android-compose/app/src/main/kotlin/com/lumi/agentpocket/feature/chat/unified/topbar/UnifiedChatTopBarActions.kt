package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal const val UNIFIED_TOP_BAR_MIN_HIT_DP = 44

@Composable
internal fun UnifiedTopBarTrailingActions(
    state: ChatProjection,
    session: SessionProjection,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
    showHeaderMenu: Boolean,
    showOutlineSheet: Boolean,
    subagents: SubagentCounts,
    secondarySessionRunning: Boolean,
    isLandscapePad: Boolean,
    padBridge: PadWorkbenchBridgeActions?,
    onReadingModeChange: (Boolean) -> Unit,
    onToggleLandscape: () -> Unit,
    onSessionMenu: (Boolean) -> Unit,
    onOpenAppUpdate: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenDocs: (() -> Unit)? = null,
    onFetchOutline: () -> Unit,
    onShowOutlineSheet: () -> Unit,
    onOpenRemoteModelControls: () -> Unit,
    onOpenCodexPermissions: (() -> Unit)?,
    onOpenAntigravityPermissions: (() -> Unit)?,
    onOpenXmlTagRules: () -> Unit,
    onOpenSubagentDashboard: () -> Unit,
    onToggleMapMode: () -> Unit,
    onToggleNight: () -> Unit,
    onCyclePalette: () -> Unit,
    onCycleStreamPace: () -> Unit,
    onSelectEdgeHandleSide: (Boolean) -> Unit,
    onRenameRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDeviceSend: (() -> Unit)? = null,
    onStop: () -> Unit,
) {
    val inkMain = tokens.colors.inkPrimary
    val pureReadingDesc = stringResource(R.string.chat_topbar_pure_reading)
    val mapOrientationDesc = stringResource(
        if (state.landscapeMap) R.string.chat_topbar_portrait_map else R.string.chat_topbar_landscape_map,
    )
    val moreDesc = stringResource(R.string.chat_topbar_more_actions)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SPACING_DP.dp),
    ) {
        if (!state.useMapMode) {
            UnifiedTopBarIconAction(
                desc = pureReadingDesc,
                tokens = tokens,
                provider = provider,
                onClick = { onReadingModeChange(true) },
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
                    drawLine(
                        color = inkMain,
                        start = Offset(size.width * .50f, size.height * .26f),
                        end = Offset(size.width * .50f, size.height * .80f),
                        strokeWidth = sw,
                        cap = StrokeCap.Round,
                    )
                }
            }
        } else {
            UnifiedTopBarIconAction(
                desc = mapOrientationDesc,
                tokens = tokens,
                provider = provider,
                onClick = onToggleLandscape,
            ) {
                Canvas(Modifier.size(14.5.dp)) {
                    val sw = 1.45.dp.toPx()
                    val r = 2.2.dp.toPx()
                    if (state.landscapeMap) {
                        drawRoundRect(
                            color = inkMain,
                            topLeft = Offset(size.width * 0.25f, size.height * 0.12f),
                            size = Size(size.width * 0.50f, size.height * 0.76f),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = sw),
                        )
                    } else {
                        drawRoundRect(
                            color = inkMain,
                            topLeft = Offset(size.width * 0.12f, size.height * 0.25f),
                            size = Size(size.width * 0.76f, size.height * 0.50f),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = sw),
                        )
                    }
                }
            }
        }

        Box {
            UnifiedTopBarIconAction(
                desc = moreDesc,
                tokens = tokens,
                provider = provider,
                onClick = { onSessionMenu(true) },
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
                val dotColor = if (tokens.capabilities.floatingChrome) tokens.colors.live else tokens.colors.sealAccent
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = (-1).dp, y = 1.dp)
                        .size(7.5.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                        .border(1.2.dp, tokens.colors.badgeBacking, CircleShape),
                )
            }
            if (!showOutlineSheet) {
                ChatOverflowMenu(
                    expanded = showHeaderMenu,
                    session = session,
                    turnActionRefresh = state.turnActionRefreshSignal(session),
                    appUpdate = state.appUpdate,
                    streamPacePreset = state.streamPacePreset,
                    edgeHandleLeft = state.edgeHandleLeft,
                    useMapMode = state.useMapMode,
                    subagents = subagents,
                    secondarySessionRunning = secondarySessionRunning,
                    night = tokens.night,
                    palette = tokens.palette,
                    onSessionMenu = onSessionMenu,
                    onOpenAppUpdate = onOpenAppUpdate,
                    onOpenSearch = onOpenSearch,
                    onOpenDocs = onOpenDocs,
                    onOpenOutline = {
                        onFetchOutline()
                        if (isLandscapePad) {
                            padBridge?.onOpenInspectorPopover?.invoke(PadInspectorTab.OUTLINE)
                        } else {
                            onShowOutlineSheet()
                        }
                    },
                    onOpenRemoteModelControls = onOpenRemoteModelControls,
                    onOpenCodexPermissions = onOpenCodexPermissions,
                    onOpenAntigravityPermissions = onOpenAntigravityPermissions,
                    onOpenXmlRules = onOpenXmlTagRules,
                    onOpenSubagents = onOpenSubagentDashboard,
                    onToggleMapMode = onToggleMapMode,
                    onToggleNight = onToggleNight,
                    onCyclePalette = onCyclePalette,
                    onCycleStreamPace = onCycleStreamPace,
                    onSelectEdgeHandleSide = onSelectEdgeHandleSide,
                    onRenameRequest = onRenameRequest,
                    onOpenSettings = onOpenSettings,
                    onOpenDeviceSend = onOpenDeviceSend,
                )
            }
        }
    }

    val stopAction = SessionCapabilities.resolveStopAction(session.capabilities, state.chatStatus)
    if (stopAction == SessionCapabilities.StopAction.EMERGENCY_STOP) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .heightIn(min = UNIFIED_TOP_BAR_MIN_HIT_DP.dp)
                .semantics { contentDescription = stopAction.contentDesc }
                .clickable(onClick = onStop),
        ) {
            Surface(
                color = tokens.colors.danger.copy(alpha = 0.92f),
                shape = tokens.shapes.badge,
            ) {
                Text(
                    text = stopAction.label,
                    fontSize = 11.sp,
                    fontFamily = tokens.typography.metaFont,
                    color = tokens.colors.onAccent,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
internal fun UnifiedTopBarIconAction(
    desc: String,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
    onClick: () -> Unit,
    icon: @Composable BoxScope.() -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .layout { measurable, _ ->
                val hitPx = UNIFIED_TOP_BAR_MIN_HIT_DP.dp.roundToPx()
                val slotPx = ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SIZE_DP.dp.roundToPx()
                val placeable = measurable.measure(Constraints.fixed(hitPx, hitPx))
                layout(slotPx, slotPx) {
                    placeable.place((slotPx - hitPx) / 2, (slotPx - hitPx) / 2)
                }
            }
            .semantics { contentDescription = desc }
            .clickable(onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SIZE_DP.dp)
                .clip(tokens.shapes.control)
                .let { mod -> with(provider) { mod.toolbarButtonSurface(tokens, active = false) } },
            content = icon,
        )
    }
}

@Composable
internal fun BoxScope.UnifiedPureReadingExitPill(
    visible: Boolean,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
    onExitPureReading: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.TopEnd)
            .statusBarsPadding()
            .padding(top = 6.dp, end = 10.dp),
    ) {
        val exitPureDesc = stringResource(R.string.chat_exit_pure_reading_desc)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .heightIn(min = UNIFIED_TOP_BAR_MIN_HIT_DP.dp)
                .semantics { contentDescription = exitPureDesc }
                .clickable(onClick = onExitPureReading),
        ) {
            Box(
                modifier = Modifier
                    .let { mod -> with(provider) { mod.floatingOverlaySurface(tokens, tokens.colors.accent) } }
                    .padding(horizontal = 11.dp, vertical = 6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(tokens.colors.accent),
                    )
                    Text(
                        text = stringResource(R.string.chat_exit_pure_reading),
                        fontSize = 11.5.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.inkPrimary.copy(alpha = 0.88f),
                    )
                }
            }
        }
    }
}
