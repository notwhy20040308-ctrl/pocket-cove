package com.lumi.agentpocket

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController
import com.lumi.agentpocket.core.theme.LocalSessionNavigationController

private val OVERFLOW_PALETTE_KEYS = listOf("mint", "sky", "cream")

/**
 * Shared dual-skin 3-zone chat overflow popover (ISS-245) used by both Liquid Glass
 * ([ArchipelagoChatTopBar]) and Paper Journal ([JournalChatTopBar]).
 *
 * Layout cuts vertical height by ~45% versus the legacy 12-row vertical stack:
 * - Zone 1: Compact 3-tile quick action row (Outline, Rename, Settings)
 * - Zone 2: Keep-open live controls block (Palette row with 3 swatch dots + 2-pill Handle/Pace strip)
 * - Zone 3: Slim contextual tools list (Update, Back to Home, AI Studio, Subagents, XML Rules, Map/Chat View)
 */
@Composable
internal fun ChatOverflowMenu(
    expanded: Boolean,
    session: SessionProjection,
    appUpdate: AppUpdater.AppUpdateUiState,
    streamPacePreset: StreamingRenderPacer.PacePreset,
    edgeHandleLeft: Boolean,
    useMapMode: Boolean,
    subagents: SubagentCounts,
    secondarySessionRunning: Boolean,
    night: Boolean,
    palette: String,
    onSessionMenu: (Boolean) -> Unit,
    onOpenAppUpdate: () -> Unit,
    onOpenSearch: () -> Unit = {},
    onOpenOutline: () -> Unit,
    onOpenAiStudio: () -> Unit,
    onOpenCodexPermissions: (() -> Unit)? = null,
    onOpenAntigravityPermissions: (() -> Unit)? = null,
    onOpenXmlRules: () -> Unit,
    onOpenSubagents: () -> Unit,
    onToggleMapMode: () -> Unit,
    onToggleNight: () -> Unit = {},
    onCyclePalette: () -> Unit,
    onCycleStreamPace: () -> Unit,
    onSelectEdgeHandleSide: (Boolean) -> Unit,
    onRenameRequest: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val sessionNav = LocalSessionNavigationController.current
    val fullscreenMode = LocalFullscreenModeController.current
    val isAiStudioSession = session.agent == "aistudio"
    val isSecondary = session.isSecondarySession()
    val hasUpdate = appUpdate.hasUnreadUpdate || appUpdate.downloading
    val updateTint = if (tokens.paper) JournalPaper.margin(night) else tokens.accent
    val updateDotColor = if (tokens.paper) JournalPaper.margin(night) else DreamColors.Live
    val activePalette = when (palette) {
        "sky" -> "sky"
        "cream" -> "cream"
        else -> "mint"
    }

    AdaptiveDropdownMenu(
        expanded = expanded,
        onDismissRequest = { onSessionMenu(false) },
        night = night,
        palette = palette,
        paper = tokens.paper,
        minWidth = ChatTopBarMenuPolicy.OVERFLOW_MENU_MIN_WIDTH_DP.dp,
        maxWidth = ChatTopBarMenuPolicy.OVERFLOW_MENU_MAX_WIDTH_DP.dp
    ) {
        // Zone 1: Top 4-Tile Quick Action Row (Outline / Day-Night / Rename / Settings)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            OverflowQuickTile(
                label = stringResource(R.string.chat_menu_quick_outline),
                tokens = tokens,
                night = night,
                modifier = Modifier.weight(1f),
                icon = { tint -> AdaptiveMenuIcons.Outline(tint, size = 16.dp) },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.OUTLINE,
                        onSessionMenu = onSessionMenu,
                        perform = onOpenOutline
                    )
                }
            )
            OverflowQuickTile(
                label = stringResource(if (night) R.string.chat_menu_quick_light else R.string.chat_menu_quick_dark),
                tokens = tokens,
                night = night,
                modifier = Modifier.weight(1f),
                icon = { tint -> DayNightLineIcon(nightMode = night, tint = tint, size = 15.5.dp) },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.TOGGLE_NIGHT,
                        onSessionMenu = onSessionMenu,
                        perform = onToggleNight
                    )
                }
            )
            OverflowQuickTile(
                label = stringResource(R.string.chat_menu_quick_rename),
                tokens = tokens,
                night = night,
                modifier = Modifier.weight(1f),
                icon = { tint -> AdaptiveMenuIcons.Rename(tint, size = 16.dp) },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.RENAME_SESSION,
                        onSessionMenu = onSessionMenu,
                        perform = onRenameRequest
                    )
                }
            )
            OverflowQuickTile(
                label = stringResource(R.string.chat_menu_quick_settings),
                tokens = tokens,
                night = night,
                emphasized = true,
                modifier = Modifier.weight(1f),
                icon = { tint -> AdaptiveMenuIcons.Settings(tint, size = 16.dp) },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.OPEN_SETTINGS,
                        onSessionMenu = onSessionMenu,
                        perform = onOpenSettings
                    )
                }
            )
        }

        AdaptiveDropdownMenuDivider()

        // Zone 2: Compact Live Controls Block (Keep-Open Live Preview)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Row A: Palette live cycle with 3 tactile swatch dots
            val paletteName = stringResource(ChatTopBarMenuPolicy.paletteNameRes(activePalette))
            val paletteLabel = stringResource(
                if (tokens.paper) R.string.chat_paper_menu_cycle_ink else R.string.chat_menu_palette_row,
                paletteName
            )
            OverflowPaletteLiveRow(
                label = paletteLabel,
                activePalette = activePalette,
                tokens = tokens,
                night = night,
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.CYCLE_PALETTE,
                        onSessionMenu = onSessionMenu,
                        perform = onCyclePalette
                    )
                }
            )

            // Row B: Side-by-side 2-pill strip (Edge Handle Side + Stream Pace)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OverflowLivePill(
                    label = stringResource(ChatTopBarMenuPolicy.compactEdgeHandleSideLabelRes(edgeHandleLeft)),
                    tokens = tokens,
                    night = night,
                    modifier = Modifier.weight(1f),
                    icon = { tint ->
                        AdaptiveMenuIcons.EdgeHandleSide(
                            tint = tint,
                            leftSide = edgeHandleLeft,
                            size = 14.dp
                        )
                    },
                    onClick = {
                        ChatTopBarMenuPolicy.dispatchMenuAction(
                            action = ChatTopBarMenuAction.TOGGLE_EDGE_HANDLE_SIDE,
                            onSessionMenu = onSessionMenu
                        ) {
                            onSelectEdgeHandleSide(!edgeHandleLeft)
                        }
                    }
                )
                OverflowLivePill(
                    label = stringResource(ChatTopBarMenuPolicy.streamPaceLabelRes(streamPacePreset)),
                    tokens = tokens,
                    night = night,
                    modifier = Modifier.weight(1f),
                    icon = { tint ->
                        AdaptiveMenuIcons.StreamPace(
                            tint = tint,
                            size = 14.dp
                        )
                    },
                    onClick = {
                        ChatTopBarMenuPolicy.dispatchMenuAction(
                            action = ChatTopBarMenuAction.CYCLE_STREAM_PACE,
                            onSessionMenu = onSessionMenu,
                            perform = onCycleStreamPace
                        )
                    }
                )
            }
        }

        AdaptiveDropdownMenuDivider()

        // Zone 3: Slim Contextual Tools List
        if (hasUpdate) {
            AdaptiveDropdownMenuItem(
                label = stringResource(
                    if (appUpdate.downloading) R.string.chat_menu_downloading_update
                    else R.string.chat_menu_upgrade_version
                ),
                tint = updateTint,
                emphasized = true,
                leadingIcon = { AdaptiveMenuIcons.Update(it) },
                trailing = {
                    Box(
                        Modifier
                            .size(6.5.dp)
                            .clip(CircleShape)
                            .background(updateDotColor)
                    )
                },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.APP_UPDATE,
                        onSessionMenu = onSessionMenu,
                        perform = onOpenAppUpdate
                    )
                }
            )
        }

        if (sessionNav.backStackDepth > 0) {
            AdaptiveDropdownMenuItem(
                label = stringResource(R.string.chat_menu_back_to_home),
                tint = tokens.accent,
                emphasized = true,
                leadingIcon = { OverflowHomeIcon(it) },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.BACK_TO_HOME,
                        onSessionMenu = onSessionMenu,
                        perform = sessionNav.onBackToHome
                    )
                }
            )
        }

        if (!useMapMode) {
            AdaptiveDropdownMenuItem(
                label = stringResource(R.string.chat_menu_search_messages),
                leadingIcon = { OverflowSearchIcon(it) },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.SEARCH_CHAT,
                        onSessionMenu = onSessionMenu,
                        perform = onOpenSearch
                    )
                }
            )
        }

        if (isAiStudioSession) {
            AdaptiveDropdownMenuItem(
                label = stringResource(R.string.chat_menu_ai_studio_controls),
                tint = tokens.accent,
                emphasized = true,
                leadingIcon = { AdaptiveMenuIcons.Sliders(it) },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.AI_STUDIO_CONTROLS,
                        onSessionMenu = onSessionMenu,
                        perform = onOpenAiStudio
                    )
                }
            )
        }

        if (isCodexSession(session.agent, session.id) && onOpenCodexPermissions != null) {
            AdaptiveDropdownMenuItem(
                label = stringResource(R.string.chat_menu_codex_permissions),
                tint = tokens.accent,
                emphasized = true,
                leadingIcon = { OverflowShieldIcon(it) },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.CODEX_PERMISSIONS,
                        onSessionMenu = onSessionMenu,
                        perform = onOpenCodexPermissions
                    )
                }
            )
        }

        if (isAntigravitySession(session.agent, session.id) && onOpenAntigravityPermissions != null) {
            AdaptiveDropdownMenuItem(
                label = stringResource(R.string.chat_menu_antigravity_permissions),
                tint = tokens.accent,
                emphasized = true,
                leadingIcon = { OverflowShieldIcon(it) },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.ANTIGRAVITY_PERMISSIONS,
                        onSessionMenu = onSessionMenu,
                        perform = onOpenAntigravityPermissions
                    )
                }
            )
        }

        if (shouldShowSubagentTopBadge(subagents, isSecondary)) {
            val subagentHierarchy = resolveSubagentIconHierarchy(session)
            val subagentIconActive = subagents.active > 0 || (subagents.total == 0 && secondarySessionRunning)
            val subagentIconTint = if (subagentIconActive) {
                when {
                    tokens.paper && night -> SubagentRatioDisplay.PAPER_ACTIVE_NIGHT_INK
                    tokens.paper -> SubagentRatioDisplay.PAPER_ACTIVE_DAY_INK
                    night -> SubagentRatioDisplay.GLASS_ACTIVE_NIGHT_INK
                    else -> SubagentRatioDisplay.GLASS_ACTIVE_DAY_INK
                }
            } else null
            AdaptiveDropdownMenuItem(
                iconTint = subagentIconTint,
                leadingIcon = {
                    AdaptiveMenuIcons.Subagents(
                        tint = it,
                        hierarchy = subagentHierarchy,
                        active = subagentIconActive,
                        night = night,
                        paper = tokens.paper
                    )
                },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.SUBAGENTS,
                        onSessionMenu = onSessionMenu,
                        perform = onOpenSubagents
                    )
                }
            ) {
                if (tokens.paper) {
                    JournalSubagentRatio(
                        counts = subagents,
                        night = night,
                        ink = tokens.inkMain,
                        inMenu = true,
                        hierarchy = subagentHierarchy,
                        secondarySessionRunning = secondarySessionRunning
                    )
                } else {
                    SubagentRatioText(
                        counts = subagents,
                        night = night,
                        ink = tokens.inkMain,
                        inMenu = true,
                        paper = false,
                        hierarchy = subagentHierarchy,
                        secondarySessionRunning = secondarySessionRunning
                    )
                }
            }
        }

        AdaptiveDropdownMenuItem(
            label = stringResource(R.string.chat_menu_xml_tag_rules),
            leadingIcon = { AdaptiveMenuIcons.XmlTags(it) },
            onClick = {
                ChatTopBarMenuPolicy.dispatchMenuAction(
                    action = ChatTopBarMenuAction.XML_TAG_RULES,
                    onSessionMenu = onSessionMenu,
                    perform = onOpenXmlRules
                )
            }
        )

        AdaptiveDropdownMenuItem(
            label = stringResource(if (useMapMode) R.string.chat_menu_chat_view else R.string.chat_menu_map_view),
            leadingIcon = {
                if (useMapMode) AdaptiveMenuIcons.ChatView(it) else AdaptiveMenuIcons.MapView(it)
            },
            onClick = {
                ChatTopBarMenuPolicy.dispatchMenuAction(
                    action = ChatTopBarMenuAction.TOGGLE_MAP_MODE,
                    onSessionMenu = onSessionMenu,
                    perform = onToggleMapMode
                )
            }
        )

        AdaptiveDropdownMenuItem(
            label = stringResource(
                if (fullscreenMode.enabled) R.string.chat_menu_show_status_bar
                else R.string.chat_menu_hide_status_bar
            ),
            tint = if (fullscreenMode.enabled) tokens.accent else null,
            emphasized = fullscreenMode.enabled,
            leadingIcon = {
                OverflowFullscreenIcon(
                    tint = it,
                    fullscreenActive = fullscreenMode.enabled
                )
            },
            onClick = {
                onSessionMenu(false)
                fullscreenMode.onToggle(!fullscreenMode.enabled)
            }
        )

        ProjectIdeaChatMenu(session) { onSessionMenu(false) }
        SessionPinMenuItem(session) { onSessionMenu(false) }
    }
}

@Composable
private fun OverflowQuickTile(
    label: String,
    tokens: AdaptiveSheetTokens,
    night: Boolean,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit,
) {
    val shape: Shape = if (tokens.paper) {
        RoundedCornerShape(6.dp)
    } else {
        ContinuousRoundedRectangle(12.dp)
    }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val idleBg = if (emphasized) {
        tokens.accent.copy(
            alpha = when {
                tokens.paper && night -> 0.16f
                tokens.paper -> 0.09f
                night -> 0.18f
                else -> 0.10f
            }
        )
    } else {
        tokens.insetBg
    }
    val pressedBg = tokens.accent.copy(alpha = if (night) 0.26f else 0.16f)
    val bg by animateColorAsState(
        targetValue = if (pressed) pressedBg else idleBg,
        animationSpec = tween(durationMillis = if (pressed) 55 else 140),
        label = "overflowQuickTileBg"
    )
    val borderColor = if (emphasized) {
        tokens.accent.copy(alpha = if (night) 0.34f else 0.24f)
    } else {
        tokens.edge.copy(alpha = if (tokens.paper) 0.85f else 0.55f)
    }
    val contentTint = if (emphasized) tokens.accent else tokens.inkMain
    val iconTint = if (emphasized) tokens.accent else tokens.inkSub

    Column(
        modifier = modifier
            .heightIn(min = ChatTopBarMenuPolicy.QUICK_TILE_MIN_HEIGHT_DP.dp)
            .clip(shape)
            .background(bg)
            .border(0.75.dp, borderColor, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 4.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        Box(
            modifier = Modifier.size(18.dp),
            contentAlignment = Alignment.Center
        ) {
            icon(iconTint)
        }
        Text(
            text = label,
            fontSize = 10.5.sp,
            lineHeight = 13.sp,
            fontFamily = if (tokens.paper && emphasized) FontFamily.Serif else FontFamily.Default,
            fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium,
            color = contentTint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun OverflowPaletteLiveRow(
    label: String,
    activePalette: String,
    tokens: AdaptiveSheetTokens,
    night: Boolean,
    onClick: () -> Unit,
) {
    val shape: Shape = if (tokens.paper) {
        RoundedCornerShape(6.dp)
    } else {
        ContinuousRoundedRectangle(11.dp)
    }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = if (pressed) tokens.accent.copy(alpha = if (night) 0.22f else 0.13f) else tokens.insetBg,
        animationSpec = tween(durationMillis = if (pressed) 55 else 140),
        label = "overflowPaletteRowBg"
    )
    val borderColor = tokens.edge.copy(alpha = if (tokens.paper) 0.85f else 0.55f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ChatTopBarMenuPolicy.LIVE_CONTROL_ROW_MIN_HEIGHT_DP.dp)
            .clip(shape)
            .background(bg)
            .border(0.7.dp, borderColor, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        AdaptiveMenuIcons.Palette(tint = tokens.inkSub, size = 14.5.dp)
        Text(
            text = label,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Medium,
            color = tokens.inkMain,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            for (key in OVERFLOW_PALETTE_KEYS) {
                val isSelected = key == activePalette
                val swatchColor = if (tokens.paper) {
                    JournalPaper.stamp(key, night)
                } else {
                    DreamColors.themeAccent(key, nightMode = false)
                }
                Box(
                    modifier = Modifier
                        .size(13.dp)
                        .clip(CircleShape)
                        .then(
                            if (isSelected) {
                                Modifier.border(1.35.dp, tokens.accent, CircleShape)
                            } else {
                                Modifier
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(if (isSelected) 7.5.dp else 6.5.dp)
                            .clip(CircleShape)
                            .background(swatchColor.copy(alpha = if (isSelected) 1f else 0.72f))
                    )
                }
            }
        }
    }
}

@Composable
private fun OverflowLivePill(
    label: String,
    tokens: AdaptiveSheetTokens,
    night: Boolean,
    modifier: Modifier = Modifier,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit,
) {
    val shape: Shape = if (tokens.paper) {
        RoundedCornerShape(6.dp)
    } else {
        ContinuousRoundedRectangle(11.dp)
    }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = if (pressed) tokens.accent.copy(alpha = if (night) 0.22f else 0.13f) else tokens.insetBg,
        animationSpec = tween(durationMillis = if (pressed) 55 else 140),
        label = "overflowLivePillBg"
    )
    val borderColor = tokens.edge.copy(alpha = if (tokens.paper) 0.85f else 0.55f)

    Row(
        modifier = modifier
            .heightIn(min = ChatTopBarMenuPolicy.LIVE_CONTROL_ROW_MIN_HEIGHT_DP.dp)
            .clip(shape)
            .background(bg)
            .border(0.7.dp, borderColor, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)
    ) {
        icon(tokens.inkSub)
        Text(
            text = label,
            fontSize = 11.5.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Medium,
            color = tokens.inkMain,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun OverflowSearchIcon(tint: Color, size: Dp = 16.5.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.45.dp.toPx()
        drawCircle(
            color = tint,
            radius = w * 0.27f,
            center = androidx.compose.ui.geometry.Offset(w * 0.44f, h * 0.44f),
            style = Stroke(sw)
        )
        drawLine(
            color = tint,
            start = androidx.compose.ui.geometry.Offset(w * 0.64f, h * 0.64f),
            end = androidx.compose.ui.geometry.Offset(w * 0.85f, h * 0.85f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun OverflowHomeIcon(tint: Color, size: Dp = 16.5.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.45.dp.toPx()
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val roof = Path().apply {
            moveTo(w * 0.14f, h * 0.48f)
            lineTo(w * 0.50f, h * 0.18f)
            lineTo(w * 0.86f, h * 0.48f)
        }
        val house = Path().apply {
            moveTo(w * 0.24f, h * 0.44f)
            lineTo(w * 0.24f, h * 0.82f)
            lineTo(w * 0.76f, h * 0.82f)
            lineTo(w * 0.76f, h * 0.44f)
        }
        drawPath(roof, tint, style = st)
        drawPath(house, tint, style = st)
    }
}

@Composable
private fun OverflowShieldIcon(tint: Color, size: Dp = 16.5.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.45.dp.toPx()
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val shield = Path().apply {
            moveTo(w * 0.50f, h * 0.14f)
            lineTo(w * 0.82f, h * 0.27f)
            lineTo(w * 0.82f, h * 0.52f)
            quadraticTo(w * 0.82f, h * 0.74f, w * 0.50f, h * 0.87f)
            quadraticTo(w * 0.18f, h * 0.74f, w * 0.18f, h * 0.52f)
            lineTo(w * 0.18f, h * 0.27f)
            close()
        }
        val check = Path().apply {
            moveTo(w * 0.37f, h * 0.51f)
            lineTo(w * 0.47f, h * 0.61f)
            lineTo(w * 0.64f, h * 0.41f)
        }
        drawPath(shield, tint, style = st)
        drawPath(check, tint, style = st)
    }
}

@Composable
private fun OverflowFullscreenIcon(
    tint: Color,
    fullscreenActive: Boolean,
    size: Dp = 16.5.dp
) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.45.dp.toPx()
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val corners = Path().apply {
            if (!fullscreenActive) {
                moveTo(w * 0.16f, h * 0.36f); lineTo(w * 0.16f, h * 0.16f); lineTo(w * 0.36f, h * 0.16f)
                moveTo(w * 0.64f, h * 0.16f); lineTo(w * 0.84f, h * 0.16f); lineTo(w * 0.84f, h * 0.36f)
                moveTo(w * 0.16f, h * 0.64f); lineTo(w * 0.16f, h * 0.84f); lineTo(w * 0.36f, h * 0.84f)
                moveTo(w * 0.64f, h * 0.84f); lineTo(w * 0.84f, h * 0.84f); lineTo(w * 0.84f, h * 0.64f)
            } else {
                moveTo(w * 0.36f, h * 0.16f); lineTo(w * 0.36f, h * 0.36f); lineTo(w * 0.16f, h * 0.36f)
                moveTo(w * 0.64f, h * 0.16f); lineTo(w * 0.64f, h * 0.36f); lineTo(w * 0.84f, h * 0.36f)
                moveTo(w * 0.16f, h * 0.64f); lineTo(w * 0.36f, h * 0.64f); lineTo(w * 0.36f, h * 0.84f)
                moveTo(w * 0.84f, h * 0.64f); lineTo(w * 0.64f, h * 0.64f); lineTo(w * 0.64f, h * 0.84f)
            }
        }
        drawPath(corners, tint, style = st)
    }
}
