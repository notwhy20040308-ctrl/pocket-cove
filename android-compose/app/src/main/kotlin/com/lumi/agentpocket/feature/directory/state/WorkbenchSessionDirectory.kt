package com.lumi.agentpocket

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.extension.ExtensionHomeEntry
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal fun partitionPlatformTimeBuckets(
    sessions: List<SessionProjection>,
    nowMs: Long = System.currentTimeMillis(),
    activeLabel: String = "Active",
    todayLabel: String = "Today",
    yesterdayLabel: String = "Yesterday",
    earlierLabel: String = "Earlier"
): Map<String, List<SessionProjection>> {
    val active = mutableListOf<SessionProjection>()
    val today = mutableListOf<SessionProjection>()
    val yesterday = mutableListOf<SessionProjection>()
    val earlier = mutableListOf<SessionProjection>()

    val calNow = Calendar.getInstance().apply { timeInMillis = nowMs }
    val calThen = Calendar.getInstance()
    val nowYear = calNow.get(Calendar.YEAR)
    val nowDay = calNow.get(Calendar.DAY_OF_YEAR)

    sessions.forEach { s ->
        if (s.status in activeStates) {
            active.add(s)
        } else if (s.timestampMs <= 0L) {
            earlier.add(s)
        } else {
            calThen.timeInMillis = s.timestampMs
            val sameYear = calThen.get(Calendar.YEAR) == nowYear
            val diff = nowDay - calThen.get(Calendar.DAY_OF_YEAR)
            when {
                sameYear && diff == 0 -> today.add(s)
                sameYear && diff == 1 -> yesterday.add(s)
                else -> earlier.add(s)
            }
        }
    }

    val out = linkedMapOf<String, List<SessionProjection>>()
    if (active.isNotEmpty()) out[activeLabel] = active.sortedWith(homeRunningOrder)
    if (today.isNotEmpty()) out[todayLabel] = today
    if (yesterday.isNotEmpty()) out[yesterdayLabel] = yesterday
    if (earlier.isNotEmpty()) out[earlierLabel] = earlier
    return out
}

@Composable
internal fun SessionDirectory(
    listState: LazyListState,
    groups: Map<String, List<SessionProjection>>,
    night: Boolean,
    palette: String,
    onOpenSession: (SessionProjection) -> Unit,
    showPlatform: Boolean = true,
    emptyLabel: String = stringResource(R.string.home_empty_sessions_short),
    header: (@Composable () -> Unit)? = null,
    topPadding: Dp = 8.dp,
    autoGroupAndFoldSubagents: Boolean = false,
    archivingIds: Set<String> = emptySet(),
    onArchiveSession: ((SessionProjection) -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    fastScrollerSide: FastScrollerSide = LocalFastScrollerSide.current,
) {
    val tokens = rememberUiSkinTokens(night, palette)
    val skinTokens = tokens
    val floatingChrome = skinTokens.capabilities.floatingChrome
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val rowDividerColor = tokens.colors.divider.copy(alpha = if (!floatingChrome) 0.72f else if (night) 0.14f else 0.55f)
    val activeBucketLabel = stringResource(R.string.home_bucket_active)
    val pinnedBucketLabel = stringResource(R.string.home_group_pinned)
    val todayBucketLabel = stringResource(R.string.home_group_today)
    val yesterdayBucketLabel = stringResource(R.string.home_group_yesterday)
    val earlierBucketLabel = stringResource(R.string.home_group_earlier)

    val (displayGroups, foldedSubagents) = remember(
        groups, autoGroupAndFoldSubagents,
        activeBucketLabel, pinnedBucketLabel, todayBucketLabel, yesterdayBucketLabel, earlierBucketLabel
    ) {
        if (autoGroupAndFoldSubagents && groups.size == 1 && groups.containsKey("")) {
            val (pinned, all) = groups[""].orEmpty().partition { it.pinned }
            val (sub, primary) = all.partition { SessionDisplayFormatters.isSubagentOrAutoSession(it.displayTitle, it.preview, it.status) }
            val effectivePrimary = if (primary.isEmpty()) all else primary
            val effectiveSub = if (primary.isEmpty()) emptyList() else sub
            val pinnedGroup = if (pinned.isEmpty()) emptyMap() else mapOf(pinnedBucketLabel to pinned.sortedWith(sessionDirectoryOrder))
            (pinnedGroup + partitionPlatformTimeBuckets(
                sessions = effectivePrimary,
                activeLabel = activeBucketLabel,
                todayLabel = todayBucketLabel,
                yesterdayLabel = yesterdayBucketLabel,
                earlierLabel = earlierBucketLabel
            )) to effectiveSub
        } else {
            groups to emptyList()
        }
    }

    var subagentsExpanded by rememberSaveable { mutableStateOf(false) }
    var subagentsVisibleLimit by rememberSaveable { mutableIntStateOf(8) }
    val subChevronRot by animateFloatAsState(
        targetValue = if (subagentsExpanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 420f),
        label = "subagentChevronRot"
    )
    val hasArchiveable = remember(displayGroups, foldedSubagents, onArchiveSession) {
        onArchiveSession != null && (displayGroups.values.flatten() + foldedSubagents)
            .any { it.canArchive }
    }

    val nonEmptyGroups = remember(displayGroups) {
        displayGroups.entries.filter { it.value.isNotEmpty() }
    }
    val hasRunningRows = remember(nonEmptyGroups) {
        nonEmptyGroups.any { (_, list) -> list.any { it.status.trim().lowercase(Locale.ROOT) in activeStates } }
    }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(hasRunningRows) {
        if (hasRunningRows) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1_000L)
            }
        }
    }

    val subagentsHdrLabel = stringResource(R.string.home_subagents_header)
    val fastScrollPreviews = remember(
        header != null, nonEmptyGroups, foldedSubagents, subagentsExpanded, subagentsVisibleLimit,
        hasArchiveable, emptyLabel, subagentsHdrLabel
    ) {
        buildList<FastScrollPreview> {
            if (header != null) {
                add(FastScrollPreview("•", activeBucketLabel))
            }
            if (nonEmptyGroups.isEmpty() && foldedSubagents.isEmpty()) {
                add(FastScrollPreview("0", emptyLabel))
            }
            nonEmptyGroups.forEach { (label, sessions) ->
                if (label.isNotBlank()) {
                    add(FastScrollPreview("${sessions.size}", label))
                }
                sessions.forEachIndexed { idx, session ->
                    add(
                        FastScrollPreview(
                            position = if (label.isNotBlank()) label else "${idx + 1}",
                            title = session.displayTitle,
                            detail = "${idx + 1} / ${sessions.size}"
                        )
                    )
                }
            }
            if (foldedSubagents.isNotEmpty()) {
                add(FastScrollPreview("${foldedSubagents.size}", subagentsHdrLabel))
                if (subagentsExpanded) {
                    val visibleSubs = foldedSubagents.take(subagentsVisibleLimit)
                    visibleSubs.forEachIndexed { idx, session ->
                        add(FastScrollPreview("${idx + 1}", session.displayTitle, subagentsHdrLabel))
                    }
                    if (foldedSubagents.size > 8) {
                        add(FastScrollPreview("•", subagentsHdrLabel))
                    }
                }
            }
            if (footer != null) {
                add(FastScrollPreview("•", subagentsHdrLabel))
            }
            if (hasArchiveable) {
                add(FastScrollPreview("•", subagentsHdrLabel))
            }
        }
    }
    val showRail by remember(listState, fastScrollPreviews.size) {
        derivedStateOf { listState.showOverflowFastScroller(fastScrollPreviews.size, minItems = 3) }
    }
    val placement = resolveFastScrollerPlacement(fastScrollerSide)
    val railExtra = if (showRail) 10.dp else 0.dp

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Top,
        contentPadding = PaddingValues(
            start = 12.dp + placement.startEdgePadding(railExtra),
            end = 12.dp + placement.endEdgePadding(railExtra),
            top = topPadding,
            bottom = 100.dp,
        )
    ) {
        header?.let {
            item(key = "account", contentType = "account_header") {
                Box(modifier = Modifier.padding(bottom = 10.dp)) { it() }
            }
        }
        if (nonEmptyGroups.isEmpty() && foldedSubagents.isEmpty()) {
            item(key = "empty", contentType = "empty_hint") {
                Text(emptyLabel, color = inkSub, fontSize = 13.sp, modifier = Modifier.padding(vertical = 16.dp, horizontal = 4.dp))
            }
        }
        nonEmptyGroups.forEachIndexed { groupIdx, (label, sessions) ->
            val isActiveGroup = label == activeBucketLabel
            val liveAccent = tokens.colors.live
            val groupTint = if (isActiveGroup) liveAccent else Color.Unspecified
            val topGap = if (groupIdx > 0) 9.dp else 0.dp
            if (label.isNotBlank()) {
                item(key = "group_hdr:$label", contentType = "group_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 5.dp, end = 5.dp, top = topGap + 1.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (isActiveGroup) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(liveAccent))
                        }
                        Text(
                            text = label,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isActiveGroup) liveAccent else inkSub
                        )
                        Text(
                            text = "${sessions.size}",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = inkSub.copy(alpha = 0.72f)
                        )
                    }
                }
            }
            val lastIdx = sessions.lastIndex
            itemsIndexed(
                items = sessions,
                key = { _, session -> "group_row:$label:${session.id}" },
                contentType = { _, _ -> "session_row" }
            ) { idx, session ->
                val shape = groupedRowShape(idx = idx, lastIdx = lastIdx, radius = if (floatingChrome) 18.dp else 8.dp)
                val rowTopPad = if (label.isBlank() && idx == 0) topGap else 0.dp
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = rowTopPad)
                        .directoryGroupSurface(
                            shape = shape,
                            tokens = tokens,
                            night = night,
                            nightCardAlpha = 0.46f,
                            tint = groupTint
                        )
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (idx > 0) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = rowDividerColor,
                                modifier = Modifier.padding(horizontal = 11.dp)
                            )
                        }
                        DirectorySessionRow(
                            session = session,
                            night = night,
                            palette = palette,
                            showPlatform = showPlatform,
                            grouped = true,
                            nowMs = nowMs,
                            archiving = session.id in archivingIds,
                            onArchive = if (onArchiveSession != null && session.canArchive) {
                                { onArchiveSession(session) }
                            } else null,
                            tokens = tokens,
                            onOpen = { onOpenSession(session) }
                        )
                    }
                }
            }
        }
        if (foldedSubagents.isNotEmpty()) {
            val foldTopPad = if (nonEmptyGroups.isNotEmpty()) 12.dp else 0.dp
            val foldRadius = if (floatingChrome) 20.dp else 8.dp
            val foldHeaderShape = if (subagentsExpanded) {
                RoundedCornerShape(topStart = foldRadius, topEnd = foldRadius)
            } else {
                RoundedCornerShape(foldRadius)
            }
            item(key = "folded_subagents_hdr", contentType = "folded_header") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = foldTopPad)
                        .directoryGroupSurface(
                            shape = foldHeaderShape,
                            tokens = tokens,
                            night = night,
                            nightCardAlpha = 0.46f
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { subagentsExpanded = !subagentsExpanded }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.home_subagents_header),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = inkMain,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            shape = skinTokens.shapes.badge,
                            color = accent.copy(alpha = if (night) 0.18f else 0.11f)
                        ) {
                            Text(
                                text = "${foldedSubagents.size}",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = stringResource(
                                if (subagentsExpanded) R.string.home_cd_collapse_subagents else R.string.home_cd_expand_subagents
                            ),
                            tint = inkSub,
                            modifier = Modifier
                                .size(18.dp)
                                .graphicsLayer { rotationZ = subChevronRot }
                        )
                    }
                }
            }
            if (subagentsExpanded) {
                val visibleSubs = foldedSubagents.take(subagentsVisibleLimit)
                val remainingSubs = (foldedSubagents.size - visibleSubs.size).coerceAtLeast(0)
                val showSubFooter = foldedSubagents.size > 8
                val subLast = visibleSubs.lastIndex
                itemsIndexed(
                    items = visibleSubs,
                    key = { _, session -> "folded_sub:${session.id}" },
                    contentType = { _, _ -> "session_row" }
                ) { idx, session ->
                    val shape = if (idx == subLast && !showSubFooter) {
                        RoundedCornerShape(bottomStart = foldRadius, bottomEnd = foldRadius)
                    } else {
                        RoundedCornerShape(0.dp)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .directoryGroupSurface(
                                shape = shape,
                                tokens = tokens,
                                night = night,
                                nightCardAlpha = 0.46f
                            )
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            HorizontalDivider(
                                thickness = 0.6.dp,
                                color = rowDividerColor,
                                modifier = Modifier.padding(horizontal = 14.dp)
                            )
                            DirectorySessionRow(
                                session = session,
                                night = night,
                                palette = palette,
                                showPlatform = showPlatform,
                                grouped = true,
                                archiving = session.id in archivingIds,
                                onArchive = if (onArchiveSession != null && session.canArchive) {
                                    { onArchiveSession(session) }
                                } else null,
                                tokens = tokens,
                                onOpen = { onOpenSession(session) }
                            )
                        }
                    }
                }
                if (showSubFooter) {
                    item(key = "folded_sub_footer", contentType = "folded_footer") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .directoryGroupSurface(
                                    shape = RoundedCornerShape(bottomStart = foldRadius, bottomEnd = foldRadius),
                                    tokens = tokens,
                                    night = night,
                                    nightCardAlpha = 0.46f
                                )
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                HorizontalDivider(
                                    thickness = 0.6.dp,
                                    color = rowDividerColor,
                                    modifier = Modifier.padding(horizontal = 14.dp)
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(R.string.home_subagents_shown, visibleSubs.size, foldedSubagents.size),
                                        fontSize = 11.5.sp,
                                        color = inkSub
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        val subActionShape = skinTokens.shapes.chip
                                        if (remainingSubs > 0) {
                                            Text(
                                                text = stringResource(R.string.home_subagents_show_more, minOf(15, remainingSubs)),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = accent,
                                                modifier = Modifier
                                                    .clip(subActionShape)
                                                    .clickable { subagentsVisibleLimit += 15 }
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                        if (subagentsVisibleLimit > 8) {
                                            Text(
                                                text = stringResource(R.string.common_collapse),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = inkSub,
                                                modifier = Modifier
                                                    .clip(subActionShape)
                                                    .clickable { subagentsVisibleLimit = 8 }
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (footer != null) {
            item(key = "directory_footer", contentType = "directory_footer") {
                Box(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    footer()
                }
            }
        }
        if (hasArchiveable) {
            item(key = "archive_hint", contentType = "archive_hint") {
                Box(modifier = Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.home_archive_long_press_hint),
                        fontSize = 11.sp,
                        color = inkSub.copy(alpha = 0.62f)
                    )
                }
            }
        }
    }
    if (showRail && fastScrollPreviews.isNotEmpty()) {
        ListFastScroller(
            rowCount = fastScrollPreviews.size,
            description = stringResource(R.string.common_fast_scroll),
            previewAt = { idx -> fastScrollPreviews.getOrNull(idx) },
            listState = listState,
            hasHeaderRow = false,
            paper = !floatingChrome,
            night = night,
            palette = palette,
            ink = inkMain,
            secondary = inkSub,
            accent = accent,
            side = fastScrollerSide,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topPadding, bottom = 96.dp)
        )
    }
    }
}

@Composable
private fun Modifier.directoryGroupSurface(
    shape: androidx.compose.ui.graphics.Shape,
    tokens: UiSkinTokens,
    night: Boolean,
    nightCardAlpha: Float,
    tint: Color = Color.Unspecified
): Modifier {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    return with(surfaceProvider) {
        this@directoryGroupSurface
            .controlPillSurface(
                tokens = skinTokens,
                shape = shape,
                active = false,
                tint = if (tint != Color.Unspecified) tint else skinTokens.colors.accent,
            )
            .let { mod ->
                if (skinTokens.capabilities.floatingChrome) {
                    mod.glassTouchLumen(
                        shape = shape,
                        night = night,
                        accent = if (tint != Color.Unspecified) tint else tokens.colors.accent,
                    )
                } else mod
            }
    }
}

private fun groupedRowShape(idx: Int, lastIdx: Int, radius: Dp): androidx.compose.ui.graphics.Shape = when {
    lastIdx <= 0 -> RoundedCornerShape(radius)
    idx == 0 -> RoundedCornerShape(topStart = radius, topEnd = radius)
    idx == lastIdx -> RoundedCornerShape(bottomStart = radius, bottomEnd = radius)
    else -> RoundedCornerShape(0.dp)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DirectorySessionRow(
    session: SessionProjection,
    night: Boolean,
    palette: String,
    showPlatform: Boolean,
    modifier: Modifier = Modifier,
    grouped: Boolean = false,
    selected: Boolean = false,
    archiving: Boolean = false,
    nowMs: Long = System.currentTimeMillis(),
    onArchive: (() -> Unit)? = null,
    tokens: UiSkinTokens = rememberUiSkinTokens(night, palette),
    onOpen: () -> Unit
) {
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val skinTokens = tokens
    val surfaceProvider = LocalUiSurfaceProvider.current
    val floatingChrome = skinTokens.capabilities.floatingChrome
    val haptics = LocalHapticFeedback.current
    val displayStatus = SessionDisplayStatusResolver.resolve(
        status = session.status,
        activeSubagentCount = session.activeSubagentCount,
        backgroundActive = session.backgroundActive
    )
    val displayStatusLabel = displayStatus.localizedDirectoryLabel()
    val isRunning = displayStatus.kind == SessionDisplayKind.RUNNING
    val statusAccent = SessionDisplayStatusResolver.accentColor(displayStatus, night, inkSub)
    val elapsed = remember(session.turnStartedAt, nowMs, isRunning) {
        if (isRunning) RunProgressModels.formatElapsedCompact(session.turnStartedAt, nowMs) else ""
    }
    val move = LocalGroupMove.current
    val canPin = LocalSessionPin.current != null && ("pin" in session.capabilities || session.pinPending)
    val projectMenu = LocalProjectActions.current?.available == true
    var menuExpanded by remember(session.id) { mutableStateOf(false) }

    val subtitleRaw = HomeSessionSearchEngine.resolveRowPreview(
        session = session,
        isRunning = isRunning,
        runningFallback = displayStatusLabel,
        defaultFallback = ""
    )
    val preview = session.searchExcerpt?.highlighted(inkMain)
        ?: rememberPreviewMarkdown(subtitleRaw, night, if (isRunning) statusAccent else inkMain)
    val yesterdayLabel = stringResource(R.string.home_card_yesterday)
    val compactTime = remember(session.timestampMs, session.updatedAt, isRunning, elapsed, displayStatusLabel, yesterdayLabel) {
        when {
            isRunning && elapsed.isNotEmpty() -> elapsed
            isRunning -> displayStatusLabel
            else -> SessionDisplayFormatters.compactRelativeTime(
                isoOrMs = session.timestampMs,
                yesterdayLabel = yesterdayLabel
            ).ifEmpty { PocketModels.shortTime(session.updatedAt) }
        }
    }

    val containerModifier = if (!floatingChrome) {
        modifier.fillMaxWidth().background(skinTokens.colors.canvasBg)
    } else if (grouped) {
        modifier.fillMaxWidth()
    } else {
        with(surfaceProvider) {
            modifier
                .fillMaxWidth()
                .surfaceRole(
                    role = UiSurfaceRole.CARD,
                    tokens = skinTokens,
                    shape = RoundedCornerShape(18.dp),
                    tint = if (selected) accent else if (displayStatus.hasActiveIndicator) statusAccent else Color.Unspecified,
                    active = selected || displayStatus.hasActiveIndicator,
                )
        }
    }

    Box(modifier = containerModifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    enabled = !archiving,
                    onClick = onOpen,
                    onLongClick = if (onArchive != null || projectMenu || canPin || move != null) {
                        {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            menuExpanded = true
                        }
                    } else null
                )
                .padding(horizontal = 11.dp, vertical = if (grouped) 8.5.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showPlatform) {
                Box {
                    PocketRoleTile(session.agent, if (floatingChrome) 28.dp else 24.dp, night)
                    if (displayStatus.hasActiveIndicator) {
                        Box(
                            Modifier
                                .align(Alignment.BottomEnd)
                                .size(if (floatingChrome) 7.5.dp else 6.5.dp)
                                .clip(CircleShape)
                                .background(statusAccent)
                                .border(1.2.dp, if (!floatingChrome) skinTokens.colors.canvasBg else if (night) Color(0xFF141822) else Color.White, CircleShape)
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (!showPlatform && displayStatus.hasActiveIndicator) {
                        Box(Modifier.size(6.5.dp).clip(CircleShape).background(statusAccent))
                    }
                    Text(
                        session.displayTitle,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (archiving) inkSub else inkMain,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (archiving) {
                        Text(
                            stringResource(R.string.home_session_archiving),
                            fontSize = 10.5.sp,
                            color = inkSub,
                            maxLines = 1,
                            softWrap = false
                        )
                    } else if (displayStatus.isBackgroundDerived || displayStatus.kind == SessionDisplayKind.WAITING) {
                        Box(
                            modifier = Modifier
                                .clip(if (floatingChrome) skinTokens.shapes.badge else RoundedCornerShape(3.dp))
                                .background(statusAccent.copy(alpha = if (night) 0.22f else 0.12f))
                                .padding(horizontal = 5.5.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = displayStatusLabel,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = statusAccent,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (session.pinned) {
                        SessionPinIcon(inkSub.copy(alpha = 0.80f), size = 11.dp)
                    }
                }
                val hasDistinctPreview = preview.isNotBlank() && preview.text != session.displayTitle
                val showTrailingTime = !archiving && compactTime.isNotEmpty()
                if (hasDistinctPreview || showTrailingTime) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (hasDistinctPreview) {
                            Text(
                                text = preview,
                                color = if (isRunning) statusAccent else inkSub.copy(alpha = 0.88f),
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        } else if (showPlatform) {
                            Text(
                                text = localizedPlatformName(session.agent),
                                color = inkSub.copy(alpha = 0.78f),
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        if (showTrailingTime) {
                            if (isRunning) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.5.dp)
                                ) {
                                    Box(Modifier.size(4.5.dp).clip(CircleShape).background(statusAccent))
                                    Text(
                                        text = compactTime,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = statusAccent,
                                        style = TabularNumStyle,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            } else {
                                Text(
                                    text = compactTime,
                                    fontSize = 10.sp,
                                    color = if (!floatingChrome) skinTokens.colors.sealAccent.copy(alpha = 0.86f) else inkSub.copy(alpha = 0.80f),
                                    style = TabularNumStyle,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
            if ((projectMenu || onArchive != null || canPin || move != null) && !archiving) {
                AdaptiveDropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    night = night,
                    palette = palette,
                    paper = !floatingChrome,
                    minWidth = 152.dp,
                    maxWidth = 200.dp
                ) {
                    if (move != null) AdaptiveDropdownMenuItem(label = stringResource(R.string.groups_move), onClick = { menuExpanded = false; move(session.id) })
                    SessionPinMenuItem(session) { menuExpanded = false }
                    ProjectMenuItems(session, night, palette, tokens = tokens) { menuExpanded = false }
                    if (onArchive != null) SessionArchiveMenuItem {
                        menuExpanded = false
                        onArchive()
                    }
                }
            }
        }
    }
}

@Composable
internal fun Chevron(color: Color) {
    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp), tint = color)
}

@Composable
internal fun WorkbenchBottomNav(
    perspective: String,
    night: Boolean,
    palette: String = "mint",
    onPerspectiveChange: (String) -> Unit,
    extensionEntries: List<ExtensionHomeEntry> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val tokens = rememberUiSkinTokens(night, palette)
    val skinTokens = tokens
    val surfaceProvider = LocalUiSurfaceProvider.current
    val accent = tokens.colors.accent
    val inkSub = tokens.colors.inkSecondary
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val platformTabLabel = stringResource(R.string.home_tab_platform)
    val projectTabLabel = stringResource(R.string.home_tab_project)

    val extensionStates = extensionEntries.map { entry ->
        val isOpen by entry.isOpen.collectAsStateWithLifecycle()
        val badgeCount by entry.badgeCount.collectAsStateWithLifecycle()
        val label = stringResource(entry.compactLabelRes)
        Triple(entry, isOpen to badgeCount, label)
    }
    val openExtensionId = extensionStates.firstOrNull { it.second.first }?.first?.id
    val activeTabId = openExtensionId ?: perspective
    val extensionKeySignature = remember(extensionEntries) { extensionEntries.joinToString(",") { it.id } }

    if (!skinTokens.capabilities.floatingChrome) {
        val tabBgIdle = skinTokens.colors.insetBg

        // Docked Folder-Edge Index Tabs (completely distinct from Liquid Glass floating capsule dock)
        Column(
            modifier = modifier
                .fillMaxWidth()
                .background(tokens.colors.insetBg)
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        drawLine(
                            color = tokens.colors.divider,
                            start = Offset(0f, 0f),
                            end = Offset(size.width, 0f),
                            strokeWidth = 1.dp.toPx()
                        )
                    }
                    .padding(horizontal = 12.dp)
                    .padding(top = 4.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                val builtInTabs = listOf(
                    "platform" to platformTabLabel,
                    "project" to projectTabLabel,
                )
                builtInTabs.forEach { (tab, label) ->
                    val selected = activeTabId == tab
                    val tint = if (selected) tokens.colors.accent else tokens.colors.inkSecondary
                    val tabShape = RoundedCornerShape(topStart = 7.dp, topEnd = 7.dp, bottomStart = 3.dp, bottomEnd = 3.dp)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .padding(top = if (selected) 0.dp else 4.dp)
                            .clip(tabShape)
                            .background(if (selected) tokens.colors.cardBg else tabBgIdle)
                            .border(if (selected) 1.1.dp else 0.8.dp, if (selected) tokens.colors.accent.copy(alpha = 0.72f) else tokens.colors.divider, tabShape)
                            .semantics { contentDescription = "tab_$tab"; this.selected = selected }
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onPerspectiveChange(tab)
                            }
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (selected) 2.8.dp else 0.dp)
                                .background(tokens.colors.accent)
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = if (selected) 8.dp else 6.5.dp)
                        ) {
                            val grouping = if (tab == "platform") RecentGrouping.PLATFORM else RecentGrouping.PROJECT
                            WorkbenchViewIcon(grouping, tint, 15.dp)
                            Text(
                                text = label,
                                color = if (selected) tokens.colors.inkPrimary else tokens.colors.inkSecondary,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                extensionStates.forEach { (entry, statePair, label) ->
                    val badgeCount = statePair.second
                    val selected = activeTabId == entry.id
                    val tint = if (selected) tokens.colors.accent else tokens.colors.inkSecondary
                    val tabShape = RoundedCornerShape(topStart = 7.dp, topEnd = 7.dp, bottomStart = 3.dp, bottomEnd = 3.dp)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .padding(top = if (selected) 0.dp else 4.dp)
                            .clip(tabShape)
                            .background(if (selected) tokens.colors.cardBg else tabBgIdle)
                            .border(if (selected) 1.1.dp else 0.8.dp, if (selected) tokens.colors.accent.copy(alpha = 0.72f) else tokens.colors.divider, tabShape)
                            .semantics { contentDescription = "tab_${entry.id}"; this.selected = selected }
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                entry.open()
                            }
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (selected) 2.8.dp else 0.dp)
                                .background(tokens.colors.accent)
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = if (selected) 8.dp else 6.5.dp)
                        ) {
                            BadgedBox(badge = { if (badgeCount > 0) Badge { Text(badgeCount.toString()) } }) {
                                entry.Icon(tint, 16.dp)
                            }
                            Text(
                                text = label,
                                color = if (selected) tokens.colors.inkPrimary else tokens.colors.inkSecondary,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
        return
    }
    val tabBounds = remember(extensionKeySignature) { mutableStateMapOf<String, Pair<Float, Float>>() }
    var rowHeightPx by remember { mutableIntStateOf(0) }

    val activeBounds = tabBounds[activeTabId]
    val targetX = activeBounds?.first ?: 0f
    val targetW = activeBounds?.second ?: 0f
    val hasMeasured = activeBounds != null && targetW > 1f

    val animatedX by animateFloatAsState(
        targetValue = targetX,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 380f),
        label = "dockLensX"
    )
    val animatedW by animateFloatAsState(
        targetValue = targetW,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 380f),
        label = "dockLensW"
    )
    // Subtle iOS 26 liquid droplet stretch while the focus lens glides across tabs
    val travelProgress = if (hasMeasured && targetW > 1f) {
        (kotlin.math.abs(animatedX - targetX) / targetW).coerceIn(0f, 1f)
    } else 0f

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        val dockCapsuleShape = skinTokens.shapes.chip
        Box(
            modifier = with(surfaceProvider) {
                Modifier.surfaceRole(
                    role = UiSurfaceRole.CHROME,
                    tokens = skinTokens,
                    shape = dockCapsuleShape,
                    tint = accent,
                    active = false,
                )
            }
        ) {
            Box(modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp)) {
                // Sliding Inlay Active Pill (soft liquid crystal wash + feathered skylight rim; zero sharp double white outline)
                if (hasMeasured && rowHeightPx > 0) {
                    val lensW = with(density) { animatedW.toDp() }
                    val lensH = with(density) { rowHeightPx.toDp() }
                    val activePillFill = remember(night) {
                        Brush.verticalGradient(
                            0.00f to Color.White.copy(alpha = if (night) 0.14f else 0.24f),
                            1.00f to Color.White.copy(alpha = if (night) 0.09f else 0.15f),
                        )
                    }
                    val specularRim = remember(night, accent) {
                        Brush.verticalGradient(
                            0.00f to Color.White.copy(alpha = if (night) 0.30f else 0.48f),
                            0.48f to accent.copy(alpha = if (night) 0.18f else 0.12f),
                            1.00f to Color.White.copy(alpha = if (night) 0.08f else 0.16f),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(animatedX.roundToInt(), 0) }
                            .size(width = lensW, height = lensH)
                            .graphicsLayer {
                                scaleX = 1f + travelProgress * 0.10f
                                scaleY = 1f + travelProgress * 0.05f
                            }
                            .background(
                                brush = activePillFill,
                                shape = dockCapsuleShape,
                            )
                            .border(
                                width = 0.65.dp,
                                brush = specularRim,
                                shape = dockCapsuleShape,
                            )
                    )
                }

                Row(
                    modifier = Modifier.onSizeChanged { rowHeightPx = it.height },
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val builtInTabs = listOf(
                        "platform" to platformTabLabel,
                        "project" to projectTabLabel,
                    )
                    builtInTabs.forEach { (tab, label) ->
                        val selected = activeTabId == tab
                        val tint by animateColorAsState(
                            targetValue = when {
                                !selected -> inkSub
                                night -> accent
                                else -> tokens.colors.inkPrimary
                            },
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "dockTabTint_$tab"
                        )
                        val iconScale by animateFloatAsState(
                            targetValue = if (selected) 1.06f else 1.0f,
                            animationSpec = spring(dampingRatio = 0.65f, stiffness = 420f),
                            label = "dockTabScale_$tab"
                        )
                        Row(
                            modifier = Modifier
                                .onGloballyPositioned { coords ->
                                    tabBounds[tab] = coords.positionInParent().x to coords.size.width.toFloat()
                                }
                                .clip(dockCapsuleShape)
                                .semantics { contentDescription = "tab_$tab"; this.selected = selected }
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onPerspectiveChange(tab)
                                }
                                .padding(horizontal = 11.dp, vertical = 9.dp)
                                .graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                },
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val grouping = if (tab == "platform") RecentGrouping.PLATFORM else RecentGrouping.PROJECT
                            WorkbenchViewIcon(grouping, tint, 17.dp)
                            Text(
                                text = label,
                                color = tint,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    extensionStates.forEach { (entry, statePair, label) ->
                        val badgeCount = statePair.second
                        val selected = activeTabId == entry.id
                        val tint by animateColorAsState(
                            targetValue = when {
                                !selected -> inkSub
                                night -> accent
                                else -> tokens.colors.inkPrimary
                            },
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "dockTabTint_${entry.id}"
                        )
                        val iconScale by animateFloatAsState(
                            targetValue = if (selected) 1.06f else 1.0f,
                            animationSpec = spring(dampingRatio = 0.65f, stiffness = 420f),
                            label = "dockTabScale_${entry.id}"
                        )
                        Row(
                            modifier = Modifier
                                .onGloballyPositioned { coords ->
                                    tabBounds[entry.id] = coords.positionInParent().x to coords.size.width.toFloat()
                                }
                                .clip(dockCapsuleShape)
                                .semantics { contentDescription = "tab_${entry.id}"; this.selected = selected }
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    entry.open()
                                }
                                .padding(horizontal = 11.dp, vertical = 9.dp)
                                .graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                },
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            BadgedBox(badge = { if (badgeCount > 0) Badge { Text(badgeCount.toString()) } }) {
                                entry.Icon(tint, 18.dp)
                            }
                            Text(
                                text = label,
                                color = tint,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
