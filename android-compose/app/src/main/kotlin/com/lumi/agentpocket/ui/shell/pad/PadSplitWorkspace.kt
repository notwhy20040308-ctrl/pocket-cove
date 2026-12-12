package com.lumi.agentpocket

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import java.util.Locale
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Dual-pane split workspace container.
 * Slot 0 stays permanently mounted at the same call site so toggling split never resets primary chat scroll/draft.
 */
@Composable
internal fun PadSplitWorkspace(
    activeSession: SessionProjection?,
    activeSessionId: String?,
    secondarySession: SessionProjection?,
    directorySessions: List<SessionProjection>,
    isSplitActive: Boolean,
    focusedPane: PadPaneSlot,
    paneCovered: Boolean,
    primaryBackdropDemand: MutableState<Boolean>,
    primaryBridge: PadWorkbenchBridgeActions,
    secondaryCommands: SecondaryPaneCommands,
    secondaryChatProbe: PerformanceScreenProbe,
    renderPolicy: PocketRenderPolicy,
    quietPolicy: PocketRenderPolicy,
    onFocusPane: (PadPaneSlot) -> Unit,
    onSwitchSession: (PadPaneSlot) -> Unit,
    onOpenPrimaryInspector: () -> Unit,
    onOpenSecondaryInspector: () -> Unit,
    onSelectSecondarySession: (String) -> Unit,
    onSwapSecondaryToPrimary: () -> Unit,
    onCloseSplitPane: (PadPaneSlot) -> Unit,
    primaryContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    splitRatio: Float = PAD_SPLIT_RATIO_DEFAULT,
    onSplitRatioChange: (Float) -> Unit = {},
    onSplitRatioReset: () -> Unit = {},
    onSplitRatioCommit: () -> Unit = {},
    secondaryPaneMode: PadSecondaryPaneMode = PadSecondaryPaneMode.CHAT,
    splitCodeRequest: ReaderSheetRequest? = null,
    onSecondaryPaneModeChange: (PadSecondaryPaneMode) -> Unit = {},
    onClearSplitCodeRequest: () -> Unit = {},
    onOpenArchitectureDocs: (() -> Unit)? = null,
    onToast: ((String) -> Unit)? = null,
    onSubmitReviewFeedback: ((String) -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val context = LocalContext.current
    val showToast: (String) -> Unit = remember(onToast, context) {
        onToast ?: { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
    }
    var containerWidthPx by remember { mutableFloatStateOf(0f) }
    val clampedRatio = clampPadSplitRatio(splitRatio)

    Row(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerWidthPx = it.width.toFloat() },
    ) {
        val primaryFocused = !isSplitActive || focusedPane == PadPaneSlot.PRIMARY
        val focusPrimary = remember(onFocusPane) { { onFocusPane(PadPaneSlot.PRIMARY) } }
        val focusSecondary = remember(onFocusPane) { { onFocusPane(PadPaneSlot.SECONDARY) } }
        Column(
            modifier = Modifier
                .weight(if (isSplitActive) clampedRatio else 1f)
                .fillMaxHeight()
                .trackPaneFocus(isSplitActive, focusPrimary)
                .then(
                    if (isSplitActive && primaryFocused) {
                        Modifier.border(
                            width = 1.dp,
                            color = tokens.colors.accent.copy(alpha = if (tokens.night) 0.45f else 0.36f),
                        )
                    } else {
                        Modifier
                    }
                ),
        ) {
            if (isSplitActive) {
                PadSplitPaneHeader(
                    slot = PadPaneSlot.PRIMARY,
                    session = activeSession,
                    focused = primaryFocused,
                    onFocusPane = focusPrimary,
                    onSwitchSession = { onSwitchSession(PadPaneSlot.PRIMARY) },
                    onOpenInspector = onOpenPrimaryInspector,
                    onSwapToPrimary = null,
                    onClosePane = { onCloseSplitPane(PadPaneSlot.PRIMARY) },
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = padShellDividerColor(tokens),
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                CompositionLocalProvider(
                    LocalChatPaneFocused provides (primaryFocused && !paneCovered),
                    LocalRenderPolicy provides if (primaryFocused && !paneCovered) renderPolicy else quietPolicy,
                    content = primaryContent,
                )
            }
        }

        if (isSplitActive) {
            PadSplitDragHandle(
                ratio = clampedRatio,
                containerWidthPx = { containerWidthPx },
                onRatioChange = onSplitRatioChange,
                onResetRatio = onSplitRatioReset,
                onDragFinished = onSplitRatioCommit,
            )
            val hosts = LocalHostHubController.current.index
            val row = LocalSecondaryDeskRow.current
            val host = row?.let { hosts.resolveDeskHost(it.target) }?.takeIf { it.hostId != hosts.active }
            val remote = row.takeIf { host != null }
            val secondaryFocused = focusedPane == PadPaneSlot.SECONDARY
            val splitCodeTitle = remember(splitCodeRequest) {
                splitCodeRequest?.fileName?.let { raw ->
                    extractFileBasename(raw).ifBlank { raw }
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f - clampedRatio)
                    .fillMaxHeight()
                    .trackPaneFocus(isSplitActive, focusSecondary)
                    .then(
                        if (secondaryFocused) {
                            Modifier.border(
                                width = 1.dp,
                                color = tokens.colors.accent.copy(alpha = if (tokens.night) 0.45f else 0.36f),
                            )
                        } else {
                            Modifier
                        }
                    ),
            ) {
                PadSplitPaneHeader(
                    slot = PadPaneSlot.SECONDARY,
                    session = (secondaryCommands.displayed ?: secondarySession)?.let {
                        if (host == null) it else it.copy(displayTitle = host.displayShortBadge() + "  " + it.displayTitle)
                    },
                    focused = secondaryFocused,
                    onFocusPane = focusSecondary,
                    onSwitchSession = { onSwitchSession(PadPaneSlot.SECONDARY) },
                    onOpenInspector = onOpenSecondaryInspector,
                    onSwapToPrimary = if (secondaryPaneMode == PadSecondaryPaneMode.CHAT && secondarySession != null && remote == null) {
                        onSwapSecondaryToPrimary
                    } else {
                        null
                    },
                    onClosePane = { onCloseSplitPane(PadPaneSlot.SECONDARY) },
                    secondaryPaneMode = secondaryPaneMode,
                    splitCodeTitle = splitCodeTitle,
                    onSecondaryPaneModeChange = onSecondaryPaneModeChange,
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = padShellDividerColor(tokens),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    if (secondaryPaneMode == PadSecondaryPaneMode.CODE_READER) {
                        if (splitCodeRequest != null) {
                            CompositionLocalProvider(
                                LocalPadSplitCodeHost provides null,
                                LocalRenderPolicy provides if (secondaryFocused && !paneCovered) renderPolicy else quietPolicy,
                            ) {
                                FileAndDiffReaderContent(
                                    request = splitCodeRequest,
                                    paper = !tokens.capabilities.floatingChrome,
                                    night = tokens.night,
                                    palette = tokens.palette,
                                    onToast = showToast,
                                    onDismiss = onClearSplitCodeRequest,
                                    embeddedInDock = true,
                                    modifier = Modifier.fillMaxSize(),
                                    onSubmitReviewFeedback = if (
                                        onSubmitReviewFeedback != null &&
                                        splitCodeRequest is ReaderSheetRequest.MessageMarkdownDoc &&
                                        splitCodeRequest.sessionId == activeSessionId
                                    ) {
                                        onSubmitReviewFeedback
                                    } else {
                                        null
                                    },
                                )
                            }
                        } else {
                            PadSecondaryCodeEmptyPane(
                                onSwitchToChat = { onSecondaryPaneModeChange(PadSecondaryPaneMode.CHAT) },
                                onOpenArchitectureDocs = onOpenArchitectureDocs,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    } else if (secondarySession == null) {
                        DeviceDeskPicker(onChoose = LocalDeskPicker.current) {
                            PadInlineSplitSessionPicker(
                                sessions = directorySessions,
                                excludeSessionId = activeSessionId,
                                onSelectSession = onSelectSecondarySession,
                            )
                        }
                    } else {
                        CompositionLocalProvider(
                            LocalPadWorkbenchBridge provides primaryBridge.copy(paneSlot = PadPaneSlot.SECONDARY),
                            LocalChatPaneFocused provides (secondaryFocused && !paneCovered),
                            LocalRenderPolicy provides if (secondaryFocused && !paneCovered) renderPolicy else quietPolicy,
                            LocalSecondaryPaneCommands provides secondaryCommands,
                            LocalSecondaryChatRouteProbe provides secondaryChatProbe,
                            LocalShellAuxiliaryDock provides null,
                        ) {
                            if (remote != null || secondarySession.id != activeSessionId) {
                                LocalSecondaryChatContent.current?.invoke(secondarySession)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PadSplitPaneHeader(
    slot: PadPaneSlot,
    session: SessionProjection?,
    focused: Boolean,
    onFocusPane: () -> Unit,
    onSwitchSession: () -> Unit,
    onOpenInspector: () -> Unit,
    onSwapToPrimary: (() -> Unit)?,
    onClosePane: () -> Unit,
    secondaryPaneMode: PadSecondaryPaneMode = PadSecondaryPaneMode.CHAT,
    splitCodeTitle: String? = null,
    onSecondaryPaneModeChange: ((PadSecondaryPaneMode) -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val closeDesc = stringResource(R.string.pad_split_close_pane_desc)
    val swapDesc = stringResource(R.string.pad_split_swap_to_primary_desc)
    val switcherDesc = stringResource(R.string.pad_cmd_switch_session_desc)
    val isCodeMode = slot == PadPaneSlot.SECONDARY && secondaryPaneMode == PadSecondaryPaneMode.CODE_READER
    val statusLower = session?.status?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val isRunning = statusLower in activeStates
    val isWaiting = statusLower == "waiting"
    val statusColor = when {
        isWaiting -> tokens.colors.warn
        isRunning -> tokens.colors.runningAccent
        else -> tokens.colors.inkSecondary
    }
    val statusLabel = when {
        isWaiting -> stringResource(R.string.pad_split_status_waiting)
        isRunning -> stringResource(R.string.pad_split_status_running)
        else -> stringResource(R.string.pad_split_status_idle)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (focused) {
                    tokens.colors.accent.copy(alpha = if (tokens.night) 0.08f else 0.05f)
                } else {
                    padShellPaneBackground(tokens = tokens, elevated = false)
                }
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onFocusPane,
            ),
    ) {
        // Crisp T3-Code top focus rim
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(if (focused) tokens.colors.accent else Color.Transparent),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (isCodeMode) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(30.dp)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(tokens.colors.insetBg)
                            .border(0.75.dp, tokens.colors.divider, RoundedCornerShape(6.dp))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "</>",
                            color = tokens.colors.accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = splitCodeTitle ?: "代码与 Diff 视图",
                        color = tokens.colors.inkPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = tokens.typography.titleFont,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            } else {
                // Pane title switcher [PlatformIcon + Title ▾]
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(30.dp)
                        .clip(tokens.shapes.chip)
                        .semantics { contentDescription = switcherDesc }
                        .clickable(role = Role.Button) {
                            onFocusPane()
                            onSwitchSession()
                        }
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (session != null) {
                        PocketRoleTile(roleKey = session.agent, size = 18.dp, nightMode = tokens.night)
                    }
                    Text(
                        text = session?.displayTitle ?: stringResource(R.string.pad_split_picker_title),
                        color = tokens.colors.inkPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = tokens.typography.titleFont,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = "\u25BE",
                        color = tokens.colors.inkSecondary,
                        fontSize = 11.5.sp,
                    )
                }
            }

            if (slot == PadPaneSlot.SECONDARY && onSecondaryPaneModeChange != null) {
                PadSecondaryModeSwitcher(
                    selectedMode = secondaryPaneMode,
                    onSelectMode = { mode ->
                        onFocusPane()
                        onSecondaryPaneModeChange(mode)
                    },
                )
            }

            if (!isCodeMode && session != null) {
                val pillMod = with(surfaceProvider) {
                    Modifier.chipSurface(tokens = tokens, tint = statusColor, selected = false)
                }
                Row(
                    modifier = Modifier
                        .height(24.dp)
                        .clip(tokens.shapes.chip)
                        .then(pillMod)
                        .clickable(role = Role.Button) {
                            onFocusPane()
                            onOpenInspector()
                        }
                        .padding(horizontal = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.5.dp)
                            .clip(CircleShape)
                            .background(statusColor),
                    )
                    Text(
                        text = statusLabel,
                        color = if (isRunning || isWaiting) statusColor else tokens.colors.inkSecondary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = tokens.typography.metaFont,
                        maxLines = 1,
                    )
                }
            }

            if (!isCodeMode && onSwapToPrimary != null) {
                val swapMod = with(surfaceProvider) {
                    Modifier.chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = false)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(26.dp)
                        .clip(tokens.shapes.chip)
                        .then(swapMod)
                        .semantics { contentDescription = swapDesc }
                        .clickable(role = Role.Button, onClick = onSwapToPrimary)
                        .padding(horizontal = 7.dp),
                ) {
                    Text(
                        text = "\u21C4",
                        color = tokens.colors.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }

            val closeMod = with(surfaceProvider) {
                Modifier.toolbarButtonSurface(tokens = tokens, active = false)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(28.dp)
                    .clip(tokens.shapes.control)
                    .then(closeMod)
                    .semantics { contentDescription = closeDesc }
                    .clickable(role = Role.Button, onClick = onClosePane),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = tokens.colors.inkSecondary,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun PadSecondaryModeSwitcher(
    selectedMode: PadSecondaryPaneMode,
    onSelectMode: (PadSecondaryPaneMode) -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val trackShape = RoundedCornerShape(999.dp)
    val pillShape = RoundedCornerShape(999.dp)
    val options = listOf(
        PadSecondaryPaneMode.CHAT to "对话",
        PadSecondaryPaneMode.CODE_READER to "代码",
    )
    Row(
        modifier = Modifier
            .height(26.dp)
            .clip(trackShape)
            .background(tokens.colors.insetBg)
            .border(0.75.dp, tokens.colors.divider, trackShape)
            .padding(2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { (mode, label) ->
            val isSelected = selectedMode == mode
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxHeight()
                    .clip(pillShape)
                    .then(
                        if (isSelected) {
                            Modifier
                                .background(tokens.colors.cardBg, pillShape)
                                .border(0.75.dp, tokens.colors.accent.copy(alpha = 0.55f), pillShape)
                        } else {
                            Modifier
                        }
                    )
                    .semantics { selected = isSelected }
                    .clickable(role = Role.Tab) { onSelectMode(mode) }
                    .padding(horizontal = 8.dp),
            ) {
                Text(
                    text = label,
                    color = if (isSelected) tokens.colors.accent else tokens.colors.inkSecondary,
                    fontSize = 11.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    fontFamily = tokens.typography.metaFont,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun PadSecondaryCodeEmptyPane(
    onSwitchToChat: () -> Unit,
    onOpenArchitectureDocs: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val cardMod = with(surfaceProvider) {
        Modifier.surfaceRole(
            role = UiSurfaceRole.CARD,
            tokens = tokens,
            shape = null,
            tint = Color.Unspecified,
            active = false,
        )
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.padding(24.dp),
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 380.dp)
                .then(cardMod)
                .padding(horizontal = 22.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(tokens.colors.insetBg)
                    .border(0.75.dp, tokens.colors.divider, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "</> DIFF & CODE",
                    color = tokens.colors.accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                )
            }
            Text(
                text = "右侧代码与 Diff 阅读区",
                color = tokens.colors.inkPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = tokens.typography.titleFont,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "点击左侧对话中的任意代码变更、Diff 或 Markdown 文档卡片，点顶部「右侧分屏」即可固定到此侧对照阅读。",
                color = tokens.colors.inkSecondary,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val chatBtnMod = with(surfaceProvider) {
                    Modifier.chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = true)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(tokens.shapes.chip)
                        .then(chatBtnMod)
                        .clickable(role = Role.Button, onClick = onSwitchToChat)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "切回「对话」",
                        color = tokens.colors.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = tokens.typography.metaFont,
                        maxLines = 1,
                    )
                }
                if (onOpenArchitectureDocs != null) {
                    val archBtnMod = with(surfaceProvider) {
                        Modifier.chipSurface(tokens = tokens, tint = tokens.colors.inkSecondary, selected = false)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(tokens.shapes.chip)
                            .then(archBtnMod)
                            .clickable(role = Role.Button, onClick = onOpenArchitectureDocs)
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = "架构文档",
                            color = tokens.colors.inkPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = tokens.typography.metaFont,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
