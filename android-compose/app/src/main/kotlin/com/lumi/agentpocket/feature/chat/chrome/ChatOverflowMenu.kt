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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.lumi.agentpocket.core.theme.LocalAppLanguageContext
import com.lumi.agentpocket.core.theme.LocalSessionNavigationController
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.registry.UiPaletteOption
import androidx.compose.ui.platform.LocalConfiguration
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import kotlinx.coroutines.delay

/**
 * Phone chat top & bottom chrome density controls provided from [UnifiedChatTopBar] to
 * [ChatOverflowMenu] so the overflow menu offers non-swipe 3-tier selectors, shared per-session
 * vs. global sync scope toggle, and a one-tap global override without adding any main chrome buttons.
 */
@Stable
internal data class ChatTopBarDensityControl(
    val scope: ChatChromeDensityScope = ChatChromeDensityScope.PER_SESSION,
    val tier: ChatTopBarDensityTier,
    val bottomTier: RunProgressDensityTier = RunProgressDensityTier.DEFAULT,
    val onSelect: (ChatTopBarDensityTier) -> Unit,
    val onSelectBottom: (RunProgressDensityTier) -> Unit = {},
    val onSelectScope: (ChatChromeDensityScope) -> Unit = {},
    val onApplyGlobalOverride: () -> Unit = {},
)

internal val LocalChatTopBarDensityControl = compositionLocalOf<ChatTopBarDensityControl?> { null }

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
    onOpenDocs: (() -> Unit)? = null,
    onOpenOutline: () -> Unit,
    onOpenRemoteModelControls: () -> Unit,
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
    onOpenDeviceSend: (() -> Unit)? = null,
    topBarDensityTier: ChatTopBarDensityTier? = null,
    onSelectTopBarDensityTier: ((ChatTopBarDensityTier) -> Unit)? = null,
) {
    val tokens = rememberUiSkinTokens(night, palette)
    val skinTokens = tokens
    val densityControl = LocalChatTopBarDensityControl.current
    val effectiveTopBarDensityTier = topBarDensityTier ?: densityControl?.tier
    val effectiveOnSelectTopBarDensityTier = onSelectTopBarDensityTier ?: densityControl?.onSelect
    val sessionNav = LocalSessionNavigationController.current
    val fullscreenMode = LocalFullscreenModeController.current
    val forceReconnect = LocalForceReconnect.current
    val reconnecting = LocalReconnectInProgress.current
    val isSecondary = session.isSecondarySession()
    val hasUpdate = appUpdate.hasUnreadUpdate || appUpdate.downloading
    val updateTint = skinTokens.colors.sealAccent
    val updateDotColor = if (skinTokens.capabilities.floatingChrome) skinTokens.colors.live else skinTokens.colors.sealAccent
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
        paper = !skinTokens.capabilities.floatingChrome,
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
            val activeSkinProvider = LocalUiSurfaceProvider.current
            val glassLiveRev = LocalGlassLiveRevision.current
            val skinMeta = remember(activeSkinProvider.skinId, glassLiveRev) {
                UiSkinRegistry.resolve(activeSkinProvider.skinId)?.meta
            }
            val paletteOptions = skinMeta?.palettesFor(night).orEmpty()
            val configuration = LocalAppLanguageContext.current?.resources?.configuration ?: LocalConfiguration.current
            val paletteName = skinMeta?.palette(activePalette, night)?.labelFor(configuration.locales[0].language) ?: activePalette
            val paletteLabel = stringResource(
                if (skinTokens.capabilities.showEditorialDoubleRules) R.string.chat_paper_menu_cycle_ink else R.string.chat_menu_palette_row,
                paletteName
            )
            OverflowPaletteLiveRow(
                label = paletteLabel,
                activePalette = activePalette,
                paletteOptions = paletteOptions,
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
                            tint = if (fullscreenMode.enabled) tokens.colors.accent else tint,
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

            if (effectiveTopBarDensityTier != null && effectiveOnSelectTopBarDensityTier != null) {
                OverflowChromeDensityPanel(
                    scope = densityControl?.scope ?: ChatChromeDensityScope.PER_SESSION,
                    selectedTopTier = effectiveTopBarDensityTier,
                    selectedBottomTier = densityControl?.bottomTier ?: RunProgressDensityTier.DEFAULT,
                    tokens = tokens,
                    onSelectTop = effectiveOnSelectTopBarDensityTier,
                    onSelectBottom = densityControl?.onSelectBottom,
                    onSelectScope = densityControl?.onSelectScope,
                    onApplyGlobalOverride = densityControl?.onApplyGlobalOverride,
                )
            }
        }

        AdaptiveDropdownMenuDivider()

        // Zone 3: Slim Contextual Tools List
        val topologyActions = LocalPadTopologyActions.current
        if (topologyActions != null) {
            AdaptiveDropdownMenuItem(
                label = stringResource(R.string.topology_title),
                tint = tokens.colors.accent,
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
                tint = tokens.colors.accent,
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
                tint = tokens.colors.accent,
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

        if (onOpenDocs != null) {
            AdaptiveDropdownMenuItem(
                label = stringResource(R.string.chat_menu_session_docs),
                leadingIcon = { EdgeDocsPageIcon(tint = it, sizeDp = 16.dp) },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.OPEN_SESSION_DOCS,
                        onSessionMenu = onSessionMenu,
                        perform = onOpenDocs
                    )
                }
            )
        }

        val hostIndex = LocalHostHubController.current.index
        if (onOpenDeviceSend != null &&
            hostIndex.hosts.size > 1 &&
            LocalPadWorkbenchBridge.current?.paneSlot != PadPaneSlot.SECONDARY
        ) {
            AdaptiveDropdownMenuItem(
                label = stringResource(R.string.device_send_title),
                leadingIcon = { Icon(Icons.Rounded.Share, null, Modifier.size(16.dp), tint = it) },
                onClick = {
                    onSessionMenu(false)
                    onOpenDeviceSend()
                }
            )
        }

        if (session.chatPlatform.opensRemoteModelControls) {
            val remoteControlsLabelRes = PocketExtensionRegistry
                .resolveChatPlatform(session.agent, session.id)
                ?.remoteModelControlsLabelRes
                ?.takeIf { it != 0 }
                ?: R.string.chat_menu_remote_model_controls
            AdaptiveDropdownMenuItem(
                label = stringResource(remoteControlsLabelRes),
                tint = tokens.colors.accent,
                emphasized = true,
                leadingIcon = { AdaptiveMenuIcons.Sliders(it) },
                onClick = {
                    ChatTopBarMenuPolicy.dispatchMenuAction(
                        action = ChatTopBarMenuAction.REMOTE_MODEL_CONTROLS,
                        onSessionMenu = onSessionMenu,
                        perform = onOpenRemoteModelControls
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
    tokens: UiSkinTokens,
    night: Boolean,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit,
) {
    val isFloating = tokens.capabilities.floatingChrome
    val shape: Shape = RoundedCornerShape(if (isFloating) 12.dp else 6.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val idleBg = if (emphasized) {
        tokens.colors.accent.copy(
            alpha = when {
                !isFloating && night -> 0.16f
                !isFloating -> 0.09f
                night -> 0.18f
                else -> 0.10f
            }
        )
    } else {
        tokens.colors.insetBg
    }
    val pressedBg = tokens.colors.accent.copy(alpha = if (night) 0.26f else 0.16f)
    val bg by animateColorAsState(
        targetValue = if (pressed) pressedBg else idleBg,
        animationSpec = tween(durationMillis = if (pressed) 55 else 140),
        label = "overflowQuickTileBg"
    )
    val borderColor = if (emphasized) {
        tokens.colors.accent.copy(alpha = if (night) 0.34f else 0.24f)
    } else {
        tokens.colors.divider.copy(alpha = if (isFloating) 0.55f else 0.85f)
    }
    val contentTint = if (emphasized) tokens.colors.accent else tokens.colors.inkPrimary
    val iconTint = if (emphasized) tokens.colors.accent else tokens.colors.inkSecondary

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
            fontFamily = if (emphasized) tokens.typography.titleFont else tokens.typography.bodyFont,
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
    paletteOptions: List<UiPaletteOption>,
    tokens: UiSkinTokens,
    night: Boolean,
    onClick: () -> Unit,
) {
    val isFloating = tokens.capabilities.floatingChrome
    val shape: Shape = RoundedCornerShape(if (isFloating) 11.dp else 6.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = if (pressed) tokens.colors.accent.copy(alpha = if (night) 0.22f else 0.13f) else tokens.colors.insetBg,
        animationSpec = tween(durationMillis = if (pressed) 55 else 140),
        label = "overflowPaletteRowBg"
    )
    val borderColor = tokens.colors.divider.copy(alpha = if (isFloating) 0.55f else 0.85f)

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
        AdaptiveMenuIcons.Palette(tint = tokens.colors.inkSecondary, size = 14.5.dp)
        Text(
            text = label,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Medium,
            color = tokens.colors.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            for (option in paletteOptions) {
                val isSelected = option.id == activePalette
                val swatchColor = option.swatchColor
                Box(
                    modifier = Modifier
                        .size(13.dp)
                        .clip(CircleShape)
                        .then(
                            if (isSelected) {
                                Modifier.border(1.35.dp, tokens.colors.accent, CircleShape)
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
    tokens: UiSkinTokens,
    night: Boolean,
    modifier: Modifier = Modifier,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit,
) {
    val isFloating = tokens.capabilities.floatingChrome
    val shape: Shape = tokens.shapes.chip
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = if (pressed) tokens.colors.accent.copy(alpha = if (night) 0.22f else 0.13f) else tokens.colors.insetBg,
        animationSpec = tween(durationMillis = if (pressed) 55 else 140),
        label = "overflowLivePillBg"
    )
    val borderColor = tokens.colors.divider.copy(alpha = if (isFloating) 0.55f else 0.85f)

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
        icon(tokens.colors.inkSecondary)
        Text(
            text = label,
            fontSize = 11.5.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Medium,
            color = tokens.colors.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun OverflowChromeDensityPanel(
    scope: ChatChromeDensityScope,
    selectedTopTier: ChatTopBarDensityTier,
    selectedBottomTier: RunProgressDensityTier,
    tokens: UiSkinTokens,
    onSelectTop: (ChatTopBarDensityTier) -> Unit,
    onSelectBottom: ((RunProgressDensityTier) -> Unit)?,
    onSelectScope: ((ChatChromeDensityScope) -> Unit)?,
    onApplyGlobalOverride: (() -> Unit)?,
) {
    val panelTitle = stringResource(R.string.chat_chrome_density_title)
    val trackShape = tokens.shapes.chip
    var appliedNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(appliedNonce) {
        if (appliedNonce > 0) {
            delay(1800L)
            appliedNonce = 0
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = panelTitle,
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Medium,
                color = tokens.colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 3.dp),
            )
            if (onSelectScope != null) {
                Row(
                    modifier = Modifier
                        .clip(trackShape)
                        .background(tokens.colors.insetBg)
                        .border(0.7.dp, tokens.colors.divider.copy(alpha = 0.72f), trackShape)
                        .padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (option in ChatChromeDensityScope.entries) {
                        val active = option == scope
                        val optionLabel = stringResource(
                            when (option) {
                                ChatChromeDensityScope.PER_SESSION -> R.string.chat_chrome_density_scope_session
                                ChatChromeDensityScope.GLOBAL_SYNC -> R.string.chat_chrome_density_scope_global
                            },
                        )
                        val chipBg by animateColorAsState(
                            targetValue = if (active) {
                                tokens.colors.softTint(tokens.colors.accent, strong = true)
                            } else {
                                Color.Transparent
                            },
                            animationSpec = tween(durationMillis = 120),
                            label = "overflowDensityScopeBg",
                        )
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 22.dp)
                                .clip(trackShape)
                                .background(chipBg)
                                .clickable { onSelectScope(option) }
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = optionLabel,
                                fontSize = 10.sp,
                                lineHeight = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) tokens.colors.accent else tokens.colors.inkSecondary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }

        OverflowDensityTierSegmentRow(
            rowLabel = stringResource(R.string.chat_chrome_density_row_top),
            tokens = tokens,
            entries = ChatTopBarDensityTier.entries,
            selected = selectedTopTier,
            labelFor = { tier ->
                stringResource(
                    when (tier) {
                        ChatTopBarDensityTier.MINIMAL_NUMERIC -> R.string.chat_chrome_density_top_l1_short
                        ChatTopBarDensityTier.COMPACT_SINGLE -> R.string.chat_chrome_density_top_l2_short
                        ChatTopBarDensityTier.FULL_EXPANDED -> R.string.chat_chrome_density_top_l3_short
                    },
                )
            },
            onSelect = onSelectTop,
        )

        if (onSelectBottom != null) {
            OverflowDensityTierSegmentRow(
                rowLabel = stringResource(R.string.chat_chrome_density_row_bottom),
                tokens = tokens,
                entries = RunProgressDensityTier.entries,
                selected = selectedBottomTier,
                labelFor = { tier ->
                    stringResource(
                        when (tier) {
                            RunProgressDensityTier.MICRO_PILL -> R.string.chat_chrome_density_bottom_l1_short
                            RunProgressDensityTier.SUMMARY_BAR -> R.string.chat_chrome_density_bottom_l2_short
                            RunProgressDensityTier.INLINE_EXPANDED -> R.string.chat_chrome_density_bottom_l3_short
                        },
                    )
                },
                onSelect = onSelectBottom,
            )
        }

        if (scope == ChatChromeDensityScope.PER_SESSION && onApplyGlobalOverride != null) {
            val applied = appliedNonce > 0
            val applyBg by animateColorAsState(
                targetValue = if (applied) {
                    tokens.colors.softTint(tokens.colors.connectedAccent, strong = true)
                } else {
                    tokens.colors.softTint(tokens.colors.accent, strong = false)
                },
                animationSpec = tween(durationMillis = 140),
                label = "overflowApplyGlobalOverrideBg",
            )
            val applyInk = if (applied) tokens.colors.connectedAccent else tokens.colors.accent
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 26.dp)
                    .clip(trackShape)
                    .background(applyBg)
                    .border(0.7.dp, applyInk.copy(alpha = 0.28f), trackShape)
                    .clickable {
                        onApplyGlobalOverride()
                        appliedNonce += 1
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = if (applied) {
                        "✓ ${stringResource(R.string.chat_chrome_density_apply_all_toast)}"
                    } else {
                        stringResource(R.string.chat_chrome_density_apply_all)
                    },
                    fontSize = 10.5.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = applyInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun <T> OverflowDensityTierSegmentRow(
    rowLabel: String,
    tokens: UiSkinTokens,
    entries: List<T>,
    selected: T,
    labelFor: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    val trackShape = tokens.shapes.chip
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = rowLabel,
            fontSize = 10.5.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.Medium,
            color = tokens.colors.inkSecondary,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .width(28.dp)
                .padding(start = 2.dp),
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(trackShape)
                .background(tokens.colors.insetBg)
                .border(0.7.dp, tokens.colors.divider.copy(alpha = 0.72f), trackShape)
                .semantics { contentDescription = rowLabel }
                .padding(2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (tier in entries) {
                val isSelected = tier == selected
                val segBg by animateColorAsState(
                    targetValue = if (isSelected) {
                        tokens.colors.softTint(tokens.colors.accent, strong = true)
                    } else {
                        Color.Transparent
                    },
                    animationSpec = tween(durationMillis = 120),
                    label = "overflowDensitySegmentBg",
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 26.dp)
                        .clip(trackShape)
                        .background(segBg)
                        .then(
                            if (isSelected) {
                                Modifier.border(
                                    width = 0.8.dp,
                                    color = tokens.colors.accent.copy(alpha = 0.45f),
                                    shape = trackShape,
                                )
                            } else {
                                Modifier
                            },
                        )
                        .clickable { onSelect(tier) }
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = labelFor(tier),
                        fontSize = 10.5.sp,
                        lineHeight = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) tokens.colors.accent else tokens.colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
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
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val mutedInk = remember(skinTokens, surfaceProvider, night) {
        if (!skinTokens.capabilities.floatingChrome && skinTokens.night == night) {
            skinTokens.colors.inkSecondary
        } else if (!surfaceProvider.supportsLiveBackdrop) {
            surfaceProvider.resolveTokens(night = night, palette = skinTokens.palette).colors.inkSecondary
        } else {
            BuiltInSkinsBootstrap.resolveTokens(
                skinId = "paper_journal",
                night = night,
                palette = skinTokens.palette,
            ).colors.inkSecondary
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
