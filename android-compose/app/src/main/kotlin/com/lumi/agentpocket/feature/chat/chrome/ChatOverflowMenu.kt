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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController
import com.lumi.agentpocket.core.theme.LocalSessionNavigationController
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry

private val OVERFLOW_PALETTE_KEYS = listOf("mint", "sky", "cream")

private fun overflowPaletteLabelRes(
    floatingChrome: Boolean,
    palette: String,
    nightMode: Boolean,
): Int = when {
    !nightMode -> when (palette) {
        "sky" -> R.string.settings_palette_sky
        "cream" -> R.string.settings_palette_cream
        SNOWGLOBE_PALETTE_ID -> R.string.settings_palette_snowglobe
        else -> R.string.settings_palette_mint
    }
    !floatingChrome -> when (palette) {
        "sky" -> R.string.settings_palette_paper_night_sky
        "cream" -> R.string.settings_palette_paper_night_cream
        else -> R.string.settings_palette_paper_night_mint
    }
    else -> when (palette) {
        "sky" -> R.string.settings_palette_glass_night_sky
        "cream" -> R.string.settings_palette_glass_night_cream
        SNOWGLOBE_PALETTE_ID -> R.string.settings_palette_glass_night_snowglobe
        else -> R.string.settings_palette_glass_night_mint
    }
}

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
    turnActionRefresh: TurnActionRefreshSignal,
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
    val skinTokens = tokens.skinTokens
    val sessionNav = LocalSessionNavigationController.current
    val fullscreenMode = LocalFullscreenModeController.current
    val forceReconnect = LocalForceReconnect.current
    val reconnecting = LocalReconnectInProgress.current
    val isSecondary = session.isSecondarySession()
    val hasUpdate = appUpdate.hasUnreadUpdate || appUpdate.downloading
    val updateTint = skinTokens.sealAccent
    val updateDotColor = if (skinTokens.floatingChrome) skinTokens.live else skinTokens.sealAccent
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
        paper = !skinTokens.floatingChrome,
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
                emphasized = false,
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
            // Row A: Palette live cycle with 3 tactile swatch dots (synced with active Day/Night mode)
            val activeSkinProvider = LocalPocketSurfaceProvider.current
            val glassLiveRev = LocalGlassLiveRevision.current
            val skinPaletteOptions = remember(activeSkinProvider.skinId, night, glassLiveRev) {
                UiSkinRegistry.resolve(activeSkinProvider.skinId)?.meta?.palettesFor(night).orEmpty()
            }
            val paletteKeys = remember(skinPaletteOptions) {
                skinPaletteOptions.map { it.id }.ifEmpty { OVERFLOW_PALETTE_KEYS }
            }
            val builtInPaletteIds = remember { setOf("mint", "sky", "cream", SNOWGLOBE_PALETTE_ID) }
            val paletteName = skinPaletteOptions.firstOrNull { it.id == activePalette }
                ?.label
                ?.takeIf { it.isNotBlank() && activePalette !in builtInPaletteIds }
                ?: stringResource(
                    overflowPaletteLabelRes(
                        floatingChrome = skinTokens.floatingChrome,
                        palette = activePalette,
                        nightMode = night,
                    )
                )
            val paletteLabel = stringResource(
                if (skinTokens.showEditorialDoubleRules) R.string.chat_paper_menu_cycle_ink else R.string.chat_menu_palette_row,
                paletteName
            )
            OverflowPaletteLiveRow(
                label = paletteLabel,
                activePalette = activePalette,
                paletteKeys = paletteKeys,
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

            // Row C: Compact 2-pill view toggles (Map/Chat View + Status Bar Fullscreen)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OverflowLivePill(
                    label = stringResource(if (useMapMode) R.string.chat_menu_pill_chat_view else R.string.chat_menu_pill_map_view),
                    tokens = tokens,
                    night = night,
                    modifier = Modifier.weight(1f),
                    icon = { tint ->
                        if (useMapMode) AdaptiveMenuIcons.ChatView(tint, size = 14.dp)
                        else AdaptiveMenuIcons.MapView(tint, size = 14.dp)
                    },
                    onClick = {
                        ChatTopBarMenuPolicy.dispatchMenuAction(
                            action = ChatTopBarMenuAction.TOGGLE_MAP_MODE,
                            onSessionMenu = onSessionMenu,
                            perform = onToggleMapMode
                        )
                    }
                )
                OverflowLivePill(
                    label = stringResource(
                        if (fullscreenMode.enabled) R.string.chat_menu_pill_show_status_bar
                        else R.string.chat_menu_pill_hide_status_bar
                    ),
                    tokens = tokens,
                    night = night,
                    modifier = Modifier.weight(1f),
                    icon = { tint ->
                        OverflowFullscreenIcon(
                            tint = if (fullscreenMode.enabled) tokens.accent else tint,
                            fullscreenActive = fullscreenMode.enabled,
                            size = 14.dp
                        )
                    },
                    onClick = {
                        onSessionMenu(false)
                        fullscreenMode.onToggle(!fullscreenMode.enabled)
                    }
                )
            }
        }

        AdaptiveDropdownMenuDivider()

        // Zone 3: Slim Contextual Tools List
        val topologyActions = LocalPadTopologyActions.current
        if (topologyActions != null) {
            AdaptiveDropdownMenuItem(
                label = stringResource(R.string.topology_title),
                tint = tokens.accent,
                emphasized = true,
                leadingIcon = { PadTopologyGraphGlyph(tint = it, size = 16.5.dp) },
                onClick = {
                    onSessionMenu(false)
                    topologyActions.openTopology(session.id.ifBlank { null })
                }
            )
        }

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

        if (forceReconnect != null) {
            AdaptiveDropdownMenuItem(
                label = stringResource(
                    if (reconnecting) R.string.conn_reconnect_in_progress
                    else R.string.chat_menu_reconnect_refresh
                ),
                tint = tokens.accent,
                emphasized = true,
                enabled = !reconnecting,
                leadingIcon = { OverflowReconnectIcon(tint = it, size = 15.dp) },
                onClick = {
                    onSessionMenu(false)
                    forceReconnect.invoke()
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

        if (session.chatPlatform.opensRemoteModelControls) {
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
    val isFloating = tokens.skinTokens.floatingChrome
    val shape: Shape = RoundedCornerShape(if (isFloating) 12.dp else 6.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val idleBg = if (emphasized) {
        tokens.accent.copy(
            alpha = when {
                !isFloating && night -> 0.16f
                !isFloating -> 0.09f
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
        tokens.edge.copy(alpha = if (isFloating) 0.55f else 0.85f)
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
            fontFamily = if (emphasized) tokens.titleFont else tokens.bodyFont,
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
    paletteKeys: List<String>,
    tokens: AdaptiveSheetTokens,
    night: Boolean,
    onClick: () -> Unit,
) {
    val provider = LocalPocketSurfaceProvider.current
    val isFloating = tokens.skinTokens.floatingChrome
    val shape: Shape = RoundedCornerShape(if (isFloating) 11.dp else 6.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = if (pressed) tokens.accent.copy(alpha = if (night) 0.22f else 0.13f) else tokens.insetBg,
        animationSpec = tween(durationMillis = if (pressed) 55 else 140),
        label = "overflowPaletteRowBg"
    )
    val borderColor = tokens.edge.copy(alpha = if (isFloating) 0.55f else 0.85f)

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
            for (key in paletteKeys) {
                val isSelected = key == activePalette
                val swatchColor = remember(provider, key, night) {
                    provider.resolveTokens(
                        night = night,
                        palette = key,
                    ).accent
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
    val isFloating = tokens.skinTokens.floatingChrome
    val shape: Shape = tokens.chipShape
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = if (pressed) tokens.accent.copy(alpha = if (night) 0.22f else 0.13f) else tokens.insetBg,
        animationSpec = tween(durationMillis = if (pressed) 55 else 140),
        label = "overflowLivePillBg"
    )
    val borderColor = tokens.edge.copy(alpha = if (isFloating) 0.55f else 0.85f)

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
private fun OverflowReconnectIcon(tint: Color, size: Dp = 15.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.45.dp.toPx()
        val stroke = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val pad = w * 0.17f
        val arcSize = Size(w - pad * 2f, h - pad * 2f)
        val topLeft = Offset(pad, pad)
        val cx = w * 0.5f
        val cy = h * 0.5f
        val r = arcSize.width * 0.5f
        val arrowLen = w * 0.16f

        drawArc(
            color = tint,
            startAngle = -150f,
            sweepAngle = 130f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        val tip1X = cx + r * 0.94f
        val tip1Y = cy - r * 0.34f
        val head1 = Path().apply {
            moveTo(tip1X - 0.88f * arrowLen, tip1Y - 0.47f * arrowLen)
            lineTo(tip1X, tip1Y)
            lineTo(tip1X + 0.38f * arrowLen, tip1Y - 0.93f * arrowLen)
        }
        drawPath(head1, tint, style = stroke)

        drawArc(
            color = tint,
            startAngle = 30f,
            sweepAngle = 130f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        val tip2X = cx - r * 0.94f
        val tip2Y = cy + r * 0.34f
        val head2 = Path().apply {
            moveTo(tip2X + 0.88f * arrowLen, tip2Y + 0.47f * arrowLen)
            lineTo(tip2X, tip2Y)
            lineTo(tip2X - 0.38f * arrowLen, tip2Y + 0.93f * arrowLen)
        }
        drawPath(head2, tint, style = stroke)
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

@Composable
internal fun JournalSubagentRatio(
    counts: SubagentCounts,
    night: Boolean,
    ink: Color,
    modifier: Modifier = Modifier,
    inMenu: Boolean = false,
    hierarchy: SubagentIconHierarchy = SubagentIconHierarchy.PRIMARY,
    secondarySessionRunning: Boolean = false,
) {
    val base = SubagentRatioDisplay.resolveTextSpec(
        counts = counts,
        night = night,
        paper = true,
        ink = ink,
        inMenu = inMenu,
        hierarchy = hierarchy,
        secondarySessionRunning = secondarySessionRunning,
    )
    val active = base.tone == SubagentRatioTone.ACTIVE
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val mutedInk = remember(skinTokens, surfaceProvider, night) {
        if (!skinTokens.floatingChrome && skinTokens.night == night) {
            skinTokens.inkSecondary
        } else if (!surfaceProvider.supportsLiveBackdrop) {
            surfaceProvider.resolveTokens(night = night, palette = skinTokens.palette).inkSecondary
        } else {
            PocketSkinRegistry.resolveTokens(
                skinId = "paper_journal",
                night = night,
                palette = skinTokens.palette,
            ).inkSecondary
        }
    }
    val status = if (active) ink.copy(alpha = 1f) else mutedInk
    val spec = base.copy(
        prefixColor = ink,
        activeColor = status,
        activeSuffixColor = status,
        totalColor = if (active) ink.copy(alpha = 0.50f) else status,
    )
    if (inMenu) {
        val menuTitle = SubagentRatioDisplay.resolveMenuTitle(spec)
        val statusLabel = SubagentRatioDisplay.buildMenuStatusLabel(spec)
        Column(
            modifier = modifier.semantics { contentDescription = spec.contentDescription },
            verticalArrangement = Arrangement.spacedBy(1.5.dp),
        ) {
            Text(
                text = menuTitle,
                color = spec.prefixColor,
                fontSize = SubagentRatioDisplay.MENU_TITLE_FONT_SIZE_SP.sp,
                lineHeight = SubagentRatioDisplay.MENU_TITLE_LINE_HEIGHT_SP.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (statusLabel.isNotEmpty()) {
                Text(
                    text = statusLabel,
                    color = ink,
                    style = androidx.compose.material3.LocalTextStyle.current.copy(
                        lineHeight = SubagentRatioDisplay.MENU_STATUS_LINE_HEIGHT_SP.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 2,
                    softWrap = true,
                )
            }
        }
        return
    }
    Row(
        modifier.semantics { contentDescription = spec.contentDescription },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (active) 3.5.dp else 3.dp),
    ) {
        if (base.showPulseDot && base.dotCoreDp > 0f) {
            Box(Modifier.size(base.dotCoreDp.dp).background(status, androidx.compose.foundation.shape.CircleShape))
        }
        if (base.showIcon) {
            SubagentClusterIcon(
                tint = status,
                active = base.iconActive,
                hierarchy = hierarchy,
                night = night,
                paper = true,
                modifier = Modifier.size(width = base.iconWidthDp.dp, height = base.iconHeightDp.dp),
            )
        }
        val label = SubagentRatioDisplay.buildLabel(spec)
        if (label.isNotEmpty()) {
            Text(
                text = label,
                color = ink,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
