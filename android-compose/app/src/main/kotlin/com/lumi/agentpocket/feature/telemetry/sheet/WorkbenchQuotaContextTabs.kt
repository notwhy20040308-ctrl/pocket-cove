package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal data class TelemetryTabItem(
    val index: Int,
    val label: String,
    val badge: String,
    val weight: Float
)

/**
 * Pure icon-only sheet header refresh button matching `[i]` and `[×]` dimensions identically.
 * Smooth spin animation runs ONLY while `refreshing == true` (zero idle frame loop).
 */
@Composable
internal fun AdaptiveSheetRefreshButton(
    refreshing: Boolean,
    theme: UiSkinTokens,
    onClick: () -> Unit
) {
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = theme
    val size = if (skinTokens.capabilities.floatingChrome) 32.dp else 30.dp
    val iconSize = if (skinTokens.capabilities.floatingChrome) 16.dp else 15.dp
    val shape = skinTokens.shapes.control
    val motion = rememberVisibleDecorativeMotion(active = refreshing)
    val rotation = rememberDecorativePhase(
        enabled = motion.enabled,
        durationMillis = 900,
        targetValue = 360f,
        repeatMode = RepeatMode.Restart,
        easing = LinearEasing,
    )
    val refreshDesc = stringResource(R.string.common_refresh)
    Box(
        contentAlignment = Alignment.Center,
        modifier = with(provider) {
            Modifier
                .size(size)
                .then(motion.modifier)
                .controlPillSurface(tokens = skinTokens, shape = shape, active = false, tint = skinTokens.colors.accent)
        }
            .semantics { contentDescription = refreshDesc }
            .clickable(enabled = !refreshing, role = Role.Button, onClick = onClick)
    ) {
        Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = null,
            tint = if (refreshing) theme.colors.accent else theme.colors.inkPrimary,
            modifier = Modifier
                .size(iconSize)
                .graphicsLayer { rotationZ = rotation?.value ?: 0f }
        )
    }
}

@Composable
internal fun rememberWorkbenchQuotaTabs(
    showBucketsTab: Boolean,
    telemetry: SessionTelemetryModels.SessionTelemetrySnapshot?,
    activeCtx: WorkbenchModels.SessionContextSnapshot?
): Pair<List<TelemetryTabItem>, List<TelemetrySegmentOption>> {
    val stepCountBadge = remember(
        telemetry?.rangeSummaries?.all?.callCount,
        telemetry?.stepsPage?.totalCount,
        activeCtx?.calls?.total
    ) {
        SessionTelemetryModels.formatTabCountBadge(
            telemetry?.rangeSummaries?.all?.callCount
                ?: telemetry?.stepsPage?.totalCount
                ?: activeCtx?.calls?.total
        )
    }
    val tabOverviewLabel = stringResource(R.string.chat_telemetry_tab_overview)
    val tabContextLabel = stringResource(R.string.chat_telemetry_tab_context)
    val tabCallsLabel = stringResource(R.string.chat_telemetry_tab_calls)
    val tabs = remember(showBucketsTab, stepCountBadge, tabOverviewLabel, tabContextLabel, tabCallsLabel) {
        buildList {
            add(TelemetryTabItem(index = 0, label = tabOverviewLabel, badge = "", weight = if (showBucketsTab) 0.85f else 1f))
            if (showBucketsTab) {
                add(TelemetryTabItem(index = 1, label = tabContextLabel, badge = "", weight = 0.95f))
            }
            add(
                TelemetryTabItem(
                    index = 2,
                    label = tabCallsLabel,
                    badge = stepCountBadge,
                    weight = if (showBucketsTab) 1.20f else 1f
                )
            )
        }
    }
    val segmentOptions = remember(tabs) {
        tabs.map { tab ->
            TelemetrySegmentOption(
                key = "tab_${tab.index}",
                label = tab.label,
                badge = tab.badge,
                weight = tab.weight
            )
        }
    }
    return tabs to segmentOptions
}

@Composable
internal fun WorkbenchQuotaContextBucketsPane(
    roundController: SessionRoundUsageQueries?,
    reading: RoundUsageReading?,
    telemetry: SessionTelemetryModels.SessionTelemetrySnapshot?,
    loading: Boolean,
    error: String?,
    night: Boolean,
    palette: String,
    theme: UiSkinTokens
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (roundController != null) {
            val window = stringResource(R.string.chat_round_window)
            val rounds = stringResource(R.string.chat_round_by_round)
            val views = remember(window, rounds) {
                listOf(TelemetrySegmentOption("window", window), TelemetrySegmentOption("rounds", rounds))
            }
            TelemetrySlidingSegmentedControl(
                options = views,
                selectedIndex = if (reading?.inRounds == true) 1 else 0,
                onSelect = { roundController.selectView(it == 1) },
                night = night,
                theme = theme
            )
        }
        if (reading?.inRounds == true && roundController != null) {
            key(reading.session) {
                SessionRoundUsageTab(
                    reading = reading,
                    controller = roundController,
                    theme = theme,
                    night = night,
                    palette = palette,
                    modifier = Modifier.weight(1f),
                    telemetry = telemetry
                )
            }
        } else {
            val bucketsScroll = rememberScrollState()
            val showBucketsRail by remember(bucketsScroll) {
                derivedStateOf { ScrollStateFastScrollMath.shouldShow(bucketsScroll.maxValue) }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(bucketsScroll)
                        .padding(end = if (showBucketsRail) 12.dp else 0.dp)
                ) {
                    ContextBucketsTabContent(
                        telemetry = telemetry,
                        loading = loading,
                        error = error,
                        night = night,
                        palette = palette
                    )
                }
                ScrollStateFastScroller(
                    scrollState = bucketsScroll,
                    description = stringResource(
                        R.string.common_fast_scroll_named,
                        stringResource(R.string.chat_round_window)
                    ),
                    paper = !theme.capabilities.floatingChrome,
                    night = night,
                    secondary = theme.colors.inkSecondary,
                    accent = theme.colors.accent,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Composable
internal fun WorkbenchQuotaOverviewContent(
    state: ChatProjection,
    sessionId: String,
    ctx: WorkbenchModels.SessionContextSnapshot?,
    telemetry: SessionTelemetryModels.SessionTelemetrySnapshot?,
    activeChanges: RunProgressModels.RunChanges?,
    night: Boolean,
    palette: String,
    theme: UiSkinTokens,
    onSelectFixtureScenario: (WorkbenchModels.FixtureScenario) -> Unit,
    onToast: (String) -> Unit,
    modelCardSlot: @Composable () -> Unit
) {
    val androidCtx = LocalContext.current
    val pillShape = theme.shapes.chip
    val onAccentInk = theme.colors.onAccent

    // Demo / Fixture Switcher (only shown in explicit dev fixture mode, hidden in A3 Offline Demo)
    if (state.demoTools && sessionId.startsWith("fixture:") && !WorkbenchFixtures.isOfflineDemoSessionId(sessionId)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            items(WorkbenchModels.FixtureScenario.entries) { sc ->
                val selected = state.fixtureScenario == sc
                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(if (selected) theme.colors.accent else theme.colors.cardBg)
                        .border(0.85.dp, if (selected) Color.Transparent else theme.colors.divider, pillShape)
                        .clickable { onSelectFixtureScenario(sc) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = sc.label,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) onAccentInk else theme.colors.inkPrimary
                    )
                }
            }
        }
    }

    // 1. Visual-First Context & 2x2 KPI Hero Card
    SessionTelemetryKpiCard(
        ctx = ctx,
        telemetry = telemetry,
        loading = state.sessionTelemetryLoading,
        night = night,
        palette = palette
    )

    // 1b. Collapsible Current-Turn Changes & Artifacts Capsule (shown only when non-empty)
    RunChangesCapsule(
        changes = activeChanges,
        night = night,
        palette = palette,
        defaultExpanded = false,
        onCopyPath = { label, text ->
            val cm = androidCtx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            onToast(androidCtx.getString(R.string.chat_telemetry_copied_label, label))
        }
    )

    // 2. Compact Model & Thinking Selector (rendered when session supports model settings)
    modelCardSlot()
}
