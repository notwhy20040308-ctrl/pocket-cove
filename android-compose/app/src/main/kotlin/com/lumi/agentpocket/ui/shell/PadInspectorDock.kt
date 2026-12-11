package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal const val PAD_INSPECTOR_COLLAPSED_WIDTH_DP: Int = 0
private val PAD_INSPECTOR_ACTIVE_STATES = setOf("running", "streaming", "in_progress")
private val PAD_INSPECTOR_SUBAGENT_ACTIVE_STATES = setOf("running", "streaming", "waiting")

@Immutable
internal data class PadInspectorBadges(
    val hasActiveGoal: Boolean = false,
    val goalIsRunning: Boolean = false,
    val runningToolCount: Int = 0,
    val activeSubagentCount: Int = 0,
) {
    val totalActiveCount: Int
        get() = runningToolCount + activeSubagentCount + if (goalIsRunning) 1 else 0
}

internal fun derivePadInspectorBadges(slice: RunProgressSlice): PadInspectorBadges {
    val activeGoal = slice.sessionGoal ?: slice.runProgress?.goal
    val goalStatus = activeGoal?.status?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val hasGoal = activeGoal != null && goalStatus !in setOf("completed", "done", "canceled", "cancelled")
    val goalRunning = hasGoal && goalStatus in setOf("active", "running", "in_progress")

    val liveToolsRunning = slice.liveTools.count {
        it.state.trim().lowercase(Locale.ROOT) in PAD_INSPECTOR_ACTIVE_STATES
    }
    val snapshotToolsRunning = slice.runProgress?.activities.orEmpty().count {
        it.state.trim().lowercase(Locale.ROOT) in PAD_INSPECTOR_ACTIVE_STATES
    }
    val runningSteps = slice.runProgress?.steps.orEmpty().count { it.isInProgress } +
        slice.planSteps.count { it.state.trim().lowercase(Locale.ROOT) in PAD_INSPECTOR_ACTIVE_STATES }
    val runningCount = maxOf(liveToolsRunning, snapshotToolsRunning, if (runningSteps > 0) runningSteps else 0)

    val subagentsActive = slice.runProgress?.subagents.orEmpty().count {
        it.status.trim().lowercase(Locale.ROOT) in PAD_INSPECTOR_SUBAGENT_ACTIVE_STATES
    }

    return PadInspectorBadges(
        hasActiveGoal = hasGoal,
        goalIsRunning = goalRunning,
        runningToolCount = runningCount,
        activeSubagentCount = subagentsActive,
    )
}

@StringRes
internal fun PadInspectorTab.labelRes(): Int = when (this) {
    PadInspectorTab.GOAL -> R.string.pad_shell_dock_tab_goal
    PadInspectorTab.PROGRESS -> R.string.pad_shell_dock_tab_progress
    PadInspectorTab.SUBAGENTS -> R.string.pad_shell_dock_tab_subagents
    PadInspectorTab.READER -> R.string.pad_shell_dock_tab_reader
    PadInspectorTab.TELEMETRY -> R.string.pad_shell_dock_tab_telemetry
    PadInspectorTab.OUTLINE -> R.string.pad_shell_dock_tab_outline
}

/**
 * On-demand floating right-side Inspector / Diff Drawer (T3-Code inspired).
 * Renders NOTHING when closed so zero permanent side rail occupies the canvas.
 */
@Composable
internal fun PadInspectorDock(
    runProgressSlice: StateFlow<RunProgressSlice>,
    expanded: Boolean,
    widthDp: Int,
    selectedTab: PadInspectorTab,
    selectedCustomTabId: String? = null,
    isOverlay: Boolean = true,
    auxiliaryDock: WorkbenchAuxiliaryDock? = null,
    fullExpanded: Boolean = false,
    onFullExpandedChange: ((Boolean) -> Unit)? = null,
    onExpandedChange: (Boolean) -> Unit,
    onSelectTab: (PadInspectorTab) -> Unit,
    onSelectCustomTab: (String) -> Unit = {},
    tabContent: @Composable (PadInspectorTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!expanded) return

    val tokens = LocalUiSkinTokens.current
    val builtinIds = remember { PadInspectorTab.entries.map { it.id }.toSet() }
    val customTabs = PadInspectorRegistry.registeredTabs().filter { it.id !in builtinIds }
    val stateHolder = rememberSaveableStateHolder()
    val dividerColor = padShellDividerColor(tokens = tokens)
    val effectiveWidth = widthDp.coerceAtLeast(360).dp
    val islandShape = if (tokens.capabilities.floatingChrome) tokens.shapes.island else tokens.shapes.card

    Box(
        modifier = modifier
            .width(effectiveWidth)
            .fillMaxHeight()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(top = 8.dp, bottom = 10.dp, end = if (isOverlay) 12.dp else 8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padFloatingGlassIsland(tokens = tokens, shape = islandShape),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
            ) {
                PadInspectorTabHeaderStrip(
                    runProgressSlice = runProgressSlice,
                    selectedTab = selectedTab,
                    selectedCustomTabId = selectedCustomTabId,
                    customTabs = customTabs,
                    isOverlay = isOverlay,
                    fullExpanded = fullExpanded,
                    onFullExpandedChange = onFullExpandedChange,
                    onSelectTab = onSelectTab,
                    onSelectCustomTab = onSelectCustomTab,
                    onCollapse = { onExpandedChange(false) },
                )
                HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    val activeCustom = selectedCustomTabId?.let { id ->
                        customTabs.firstOrNull { it.id == id }
                    }
                    val holderKey = activeCustom?.let { "custom:${it.id}" } ?: "builtin:${selectedTab.id}"
                    stateHolder.SaveableStateProvider(key = holderKey) {
                        if (activeCustom != null) {
                            activeCustom.content()
                        } else {
                            val overrideDescriptor = PadInspectorRegistry.resolve(selectedTab.id)
                            if (overrideDescriptor != null) {
                                overrideDescriptor.content()
                            } else {
                                tabContent(selectedTab)
                            }
                        }
                    }
                }
            }

            if (auxiliaryDock != null && auxiliaryDock.hasPanel) {
                val surfaceProvider = LocalUiSurfaceProvider.current
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .let { mod ->
                            with(surfaceProvider) {
                                mod.sheetBackdropSurface(
                                    tokens = tokens,
                                    shape = islandShape,
                                    hasWindowBlur = false,
                                )
                            }
                        },
                ) {
                    auxiliaryDock.Body(
                        tokens = tokens,
                        night = tokens.night,
                    )
                }
            }
        }
    }
}

@Composable
private fun PadInspectorTabHeaderStrip(
    runProgressSlice: StateFlow<RunProgressSlice>,
    selectedTab: PadInspectorTab,
    selectedCustomTabId: String?,
    customTabs: List<PadInspectorTabDescriptor>,
    isOverlay: Boolean,
    fullExpanded: Boolean,
    onFullExpandedChange: ((Boolean) -> Unit)?,
    onSelectTab: (PadInspectorTab) -> Unit,
    onSelectCustomTab: (String) -> Unit,
    onCollapse: () -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val badgesFlow = remember(runProgressSlice) {
        runProgressSlice.map { derivePadInspectorBadges(it) }.distinctUntilChanged()
    }
    val badges by badgesFlow.collectAsStateWithLifecycle(
        initialValue = derivePadInspectorBadges(runProgressSlice.value)
    )
    val collapseDesc = stringResource(
        if (isOverlay) R.string.pad_shell_dock_close_overlay else R.string.pad_shell_dock_collapse
    )
    val expandWidthDesc = stringResource(
        if (fullExpanded) R.string.pad_inspector_restore_width else R.string.pad_inspector_expand_full
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            PadInspectorTab.entries.forEach { tab ->
                val isSelected = selectedCustomTabId == null && selectedTab == tab
                val label = stringResource(tab.labelRes())
                val dotColor = tabBadgeDotColor(tab, badges, tokens)
                val badgeCount = tabBadgeCount(tab, badges)
                val tabModifier = with(surfaceProvider) {
                    Modifier.chipSurface(
                        tokens = tokens,
                        tint = tokens.colors.accent,
                        selected = isSelected,
                    )
                }
                ComposerMicroTooltipAnchor(
                    tooltipText = label,
                    paper = !tokens.capabilities.floatingChrome,
                    night = tokens.night,
                    palette = tokens.palette,
                    clickEnabled = true,
                    onClick = { onSelectTab(tab) },
                    modifier = Modifier
                        .height(34.dp)
                        .then(if (isSelected) tabModifier else Modifier)
                        .semantics {
                            contentDescription = label
                            selected = isSelected
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = if (badgeCount > 0) 9.dp else 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(contentAlignment = Alignment.TopEnd) {
                            PadInspectorTabGlyph(
                                tab = tab,
                                tint = if (isSelected) tokens.colors.accent else tokens.colors.inkSecondary,
                                size = 16.dp,
                                active = tab == PadInspectorTab.SUBAGENTS && badges.activeSubagentCount > 0,
                            )
                            if (dotColor != null && badgeCount <= 0) {
                                Box(
                                    modifier = Modifier
                                        .size(5.5.dp)
                                        .clip(CircleShape)
                                        .background(dotColor),
                                )
                            }
                        }
                        if (badgeCount > 0) {
                            val badgeTone = dotColor ?: tokens.colors.accent
                            val badgeModifier = with(surfaceProvider) {
                                Modifier.tintedBadgeSurface(
                                    tokens = tokens,
                                    tone = badgeTone,
                                    selected = isSelected,
                                    shape = tokens.shapes.badge,
                                )
                            }
                            Box(
                                modifier = badgeModifier.padding(horizontal = 4.5.dp, vertical = 1.dp),
                            ) {
                                Text(
                                    text = badgeCount.coerceAtMost(99).toString(),
                                    color = badgeTone,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    style = TabularNumStyle,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
            customTabs.forEach { descriptor ->
                val isSelected = selectedCustomTabId == descriptor.id
                val tabModifier = with(surfaceProvider) {
                    Modifier.chipSurface(
                        tokens = tokens,
                        tint = tokens.colors.accent,
                        selected = isSelected,
                    )
                }
                Row(
                    modifier = Modifier
                        .height(36.dp)
                        .then(if (isSelected) tabModifier else Modifier)
                        .semantics {
                            contentDescription = descriptor.id
                            selected = isSelected
                        }
                        .clickable(role = Role.Tab) { onSelectCustomTab(descriptor.id) }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Build,
                        contentDescription = null,
                        tint = if (isSelected) tokens.colors.accent else tokens.colors.inkSecondary,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = descriptor.id,
                        color = if (isSelected) tokens.colors.inkPrimary else tokens.colors.inkSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (onFullExpandedChange != null) {
            PadInspectorRailButton(
                tokens = tokens,
                active = fullExpanded,
                contentDesc = expandWidthDesc,
                buttonSize = 36.dp,
                onClick = { onFullExpandedChange(!fullExpanded) },
            ) { tint ->
                PadInspectorWidthToggleGlyph(
                    expanded = fullExpanded,
                    tint = tint,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        PadInspectorRailButton(
            tokens = tokens,
            active = false,
            contentDesc = collapseDesc,
            buttonSize = 36.dp,
            onClick = onCollapse,
        ) { tint ->
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

@Composable
private fun PadInspectorWidthToggleGlyph(
    expanded: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = (w * 0.11f).coerceAtLeast(1.4f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint.copy(alpha = 0.72f),
            topLeft = Offset(w * 0.12f, h * 0.18f),
            size = Size(w * 0.76f, h * 0.64f),
            cornerRadius = CornerRadius(w * 0.12f, h * 0.12f),
            style = stroke,
        )
        if (expanded) {
            // Inward chevron pointing right (restore narrower drawer)
            drawLine(tint, Offset(w * 0.34f, h * 0.38f), Offset(w * 0.48f, h * 0.50f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.48f, h * 0.50f), Offset(w * 0.34f, h * 0.62f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.62f, h * 0.24f), Offset(w * 0.62f, h * 0.76f), sw, StrokeCap.Round)
        } else {
            // Outward chevron pointing left (expand drawer for reading long diffs)
            drawLine(tint, Offset(w * 0.48f, h * 0.38f), Offset(w * 0.34f, h * 0.50f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.34f, h * 0.50f), Offset(w * 0.48f, h * 0.62f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.64f, h * 0.24f), Offset(w * 0.64f, h * 0.76f), sw, StrokeCap.Round)
        }
    }
}

@Composable
private fun PadInspectorRailButton(
    tokens: UiSkinTokens,
    active: Boolean,
    contentDesc: String,
    badgeDotColor: Color? = null,
    badgeCount: Int = 0,
    buttonSize: Dp = 36.dp,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val surfaceMod = with(surfaceProvider) {
        Modifier.toolbarButtonSurface(tokens = tokens, active = active)
    }
    val tint = if (active) tokens.colors.onAccent else tokens.colors.inkPrimary

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(buttonSize)
            .clip(tokens.shapes.control)
            .then(surfaceMod)
            .semantics {
                contentDescription = contentDesc
                selected = active
            }
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        icon(tint)
        if (badgeCount > 0) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 1.dp, end = 1.dp)
                    .clip(CircleShape)
                    .background(badgeDotColor ?: tokens.colors.accent)
                    .padding(horizontal = 3.dp),
            ) {
                Text(
                    text = badgeCount.coerceAtMost(9).toString(),
                    color = tokens.colors.onAccent,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    style = TabularNumStyle,
                    maxLines = 1,
                )
            }
        } else if (badgeDotColor != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 3.dp, end = 3.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(badgeDotColor)
                    .border(1.dp, tokens.colors.cardBg, CircleShape),
            )
        }
    }
}

private fun tabBadgeDotColor(
    tab: PadInspectorTab,
    badges: PadInspectorBadges,
    tokens: UiSkinTokens,
): Color? = when (tab) {
    PadInspectorTab.GOAL -> if (badges.hasActiveGoal) {
        if (badges.goalIsRunning) tokens.colors.runningAccent else tokens.colors.accent
    } else null
    PadInspectorTab.PROGRESS -> if (badges.runningToolCount > 0) tokens.colors.runningAccent else null
    PadInspectorTab.SUBAGENTS -> if (badges.activeSubagentCount > 0) tokens.colors.accent else null
    PadInspectorTab.READER,
    PadInspectorTab.TELEMETRY,
    PadInspectorTab.OUTLINE -> null
}

private fun tabBadgeCount(
    tab: PadInspectorTab,
    badges: PadInspectorBadges,
): Int = when (tab) {
    PadInspectorTab.PROGRESS -> badges.runningToolCount
    PadInspectorTab.SUBAGENTS -> badges.activeSubagentCount
    else -> 0
}

@Composable
internal fun PadInspectorTabGlyph(
    tab: PadInspectorTab,
    tint: Color,
    size: Dp = 16.dp,
    active: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (tab == PadInspectorTab.SUBAGENTS) {
        val tokens = LocalUiSkinTokens.current
        val aspect = SubagentRatioDisplay.CLUSTER_VIEWBOX_HEIGHT / SubagentRatioDisplay.CLUSTER_VIEWBOX_WIDTH
        SubagentClusterIcon(
            tint = tint,
            active = active,
            hierarchy = SubagentIconHierarchy.PRIMARY,
            night = tokens.night,
            paper = !tokens.capabilities.floatingChrome,
            modifier = modifier.size(width = size * 1.15f, height = size * 1.15f * aspect),
        )
        return
    }
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.105f).coerceAtLeast(1.3f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (tab) {
            PadInspectorTab.GOAL -> {
                val c = Offset(w * 0.5f, h * 0.5f)
                drawCircle(color = tint, radius = w * 0.38f, center = c, style = stroke)
                drawCircle(color = tint, radius = w * 0.21f, center = c, style = stroke)
                drawCircle(color = tint, radius = w * 0.08f, center = c)
            }
            PadInspectorTab.PROGRESS -> {
                drawLine(tint, Offset(w * 0.14f, h * 0.52f), Offset(w * 0.34f, h * 0.52f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, h * 0.52f), Offset(w * 0.46f, h * 0.24f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.46f, h * 0.24f), Offset(w * 0.60f, h * 0.76f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.60f, h * 0.76f), Offset(w * 0.70f, h * 0.52f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.70f, h * 0.52f), Offset(w * 0.86f, h * 0.52f), sw, StrokeCap.Round)
            }
            PadInspectorTab.SUBAGENTS -> Unit
            PadInspectorTab.READER -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.18f, h * 0.14f),
                    size = Size(w * 0.64f, h * 0.72f),
                    cornerRadius = CornerRadius(w * 0.12f, h * 0.12f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.32f, h * 0.36f), Offset(w * 0.68f, h * 0.36f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.32f, h * 0.52f), Offset(w * 0.68f, h * 0.52f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.32f, h * 0.68f), Offset(w * 0.54f, h * 0.68f), sw, StrokeCap.Round)
            }
            PadInspectorTab.TELEMETRY -> {
                drawLine(tint, Offset(w * 0.22f, h * 0.78f), Offset(w * 0.22f, h * 0.52f), sw * 1.2f, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.41f, h * 0.78f), Offset(w * 0.41f, h * 0.30f), sw * 1.2f, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.60f, h * 0.78f), Offset(w * 0.60f, h * 0.44f), sw * 1.2f, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.79f, h * 0.78f), Offset(w * 0.79f, h * 0.22f), sw * 1.2f, StrokeCap.Round)
            }
            PadInspectorTab.OUTLINE -> {
                drawLine(tint, Offset(w * 0.18f, h * 0.26f), Offset(w * 0.82f, h * 0.26f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.30f, h * 0.50f), Offset(w * 0.82f, h * 0.50f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.30f, h * 0.74f), Offset(w * 0.68f, h * 0.74f), sw, StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun Modifier.padFloatingGlassIsland(
    tokens: UiSkinTokens,
    shape: androidx.compose.ui.graphics.Shape = if (tokens.capabilities.floatingChrome) tokens.shapes.island else tokens.shapes.card,
): Modifier {
    val provider = LocalUiSurfaceProvider.current
    return with(provider) {
        this@padFloatingGlassIsland.sheetBackdropSurface(
            tokens = tokens,
            shape = shape,
            hasWindowBlur = false,
        )
    }
}

internal fun padShellPaneBackground(
    tokens: UiSkinTokens,
    elevated: Boolean = false,
): Color = if (elevated) tokens.colors.cardBg else tokens.colors.insetBg

internal fun padShellDividerColor(tokens: UiSkinTokens): Color = tokens.colors.divider

@Composable
internal fun PadInspectorEmptyPlaceholder(modifier: Modifier = Modifier) {
    val tokens = LocalUiSkinTokens.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.pad_shell_dock_empty_tab),
            color = tokens.colors.inkSecondary,
            fontSize = 13.sp,
            fontFamily = tokens.typography.bodyFont,
        )
    }
}
