@file:JvmName("WorkbenchRunProgressKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * State 3: Full-Screen Untruncated Run Progress Bottom Sheet (v1.1).
 * Uses a single LazyColumn so expanded tool activity groups compose lazily,
 * with strict Paper Journal vs Liquid Glass material separation and zero emoji.
 */
@Composable
internal fun RunProgressDetailSheet(
    platform: String,
    chatStatus: String,
    snapshot: RunProgressModels.RunProgressSnapshot?,
    liveTools: List<LiveToolActivity>,
    planSteps: List<WorkbenchModels.PlanStepItem>,
    night: Boolean,
    palette: String,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
    coveredByDockedReader: Boolean = false,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)? = null,
    turnAnchorMessageId: String? = null
) {
    val sessionId = snapshot?.sessionId?.takeIf(String::isNotBlank)
        ?: LocalToolChatResources.current?.parentSessionId.orEmpty()
    val turnKey = "${sessionId}|${snapshot?.turnId.orEmpty()}"
    val listState = rememberLazyListState()
    val expandedGroupKeysState = remember(turnKey) { mutableStateOf(emptySet<String>()) }

    // Keep the source list position and expanded groups while the diff occupies the dock.
    if (coveredByDockedReader) return

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        glassPreset = GlassSheetPreset.DENSE_READER
    ) {
        RunProgressInspectorContent(
            platform = platform,
            chatStatus = chatStatus,
            snapshot = snapshot,
            liveTools = liveTools,
            planSteps = planSteps,
            night = night,
            palette = palette,
            onToast = onToast,
            onDismiss = onDismiss,
            onOpenFileDiff = onOpenFileDiff,
            embeddedInDock = false,
            listState = listState,
            expandedGroupKeysState = expandedGroupKeysState,
            turnAnchorMessageId = turnAnchorMessageId
        )
    }
}

@Composable
internal fun RunProgressInspectorContent(
    platform: String,
    chatStatus: String,
    snapshot: RunProgressModels.RunProgressSnapshot?,
    liveTools: List<LiveToolActivity>,
    planSteps: List<WorkbenchModels.PlanStepItem>,
    night: Boolean,
    palette: String,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit = {},
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)? = null,
    embeddedInDock: Boolean = false,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    expandedGroupKeysState: MutableState<Set<String>>? = null,
    turnAnchorMessageId: String? = null
) {
    val ctx = LocalContext.current
    val sheet = rememberUiSkinTokens(night, palette)
    val skin = sheet
    val editorial = !skin.capabilities.floatingChrome
    val inkMain = sheet.colors.inkPrimary
    val inkSub = sheet.colors.inkSecondary
    val accent = sheet.colors.accent
    val glassEdge = sheet.colors.divider
    val platformCol = skin.colors.platformAccent(platform)
    val liveCol = skin.colors.live
    val warnCol = skin.colors.warn
    val dangerCol = skin.colors.danger
    val cardBg = skin.colors.cardBg
    val noteBg = if (editorial) skin.colors.badgeBacking else cardBg
    val cardShape: Shape = RoundedCornerShape(if (editorial) 6.dp else 18.dp)
    val compactCardShape: Shape = RoundedCornerShape(if (editorial) 6.dp else 15.dp)
    val pillShape: Shape = if (editorial) RoundedCornerShape(4.dp) else CircleShape

    val active = chatStatus in setOf("running", "waiting", "streaming")
    val timers = snapshot?.activeWaitTimers.orEmpty()
    val hasBackgroundTasks = !active && RunProgressModels.hasActiveBackgroundTasks(snapshot, liveTools)
    val extensionBlocks = remember(snapshot?.platform, snapshot?.extensions) {
        PocketExtensionRegistry.matchingRunProgressBlocks(
            platform = snapshot?.platform.orEmpty(),
            extensions = snapshot?.extensions.orEmpty(),
        )
    }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val hasExtensionCountdown = extensionBlocks.any { (ext, payload) ->
        ext.needsLiveCountdownTicker(payload, nowMs)
    }
    val ticking = active || hasBackgroundTasks || hasExtensionCountdown || RunProgressModels.hasActiveCountdownTimer(snapshot)
    LaunchedEffect(ticking, snapshot?.turnStartedAt) {
        while (ticking) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val steps = remember(snapshot?.steps, planSteps) {
        progressSteps(snapshot, planSteps)
    }
    val liveActivities = remember(snapshot?.activities, liveTools) {
        progressActivities(snapshot, liveTools)
    }
    val sessionId = snapshot?.sessionId?.takeIf(String::isNotBlank)
        ?: LocalToolChatResources.current?.parentSessionId.orEmpty()
    val turnKey = "${sessionId}|${snapshot?.turnId.orEmpty()}"
    val resources = LocalToolChatResources.current?.takeIf { it.parentSessionId == sessionId }
    val liveAlreadyComplete = remember(liveActivities, snapshot?.observedActivityCount) {
        RunProgressModels.isCompleteTurnActivities(liveActivities, snapshot?.observedActivityCount)
    }
    var fetchedTurnDetail by remember(turnKey, turnAnchorMessageId) { mutableStateOf<TurnProcessDetail?>(null) }
    var loadingFullTurn by remember(turnKey, turnAnchorMessageId) { mutableStateOf(false) }
    val backgroundOnlySnapshot = hasBackgroundTasks && snapshot?.turnId.isNullOrBlank()
    LaunchedEffect(sessionId, turnKey, turnAnchorMessageId, liveAlreadyComplete, backgroundOnlySnapshot, resources, platform) {
        if (liveAlreadyComplete || backgroundOnlySnapshot) {
            loadingFullTurn = false
            return@LaunchedEffect
        }
        val anchorId = turnAnchorMessageId?.takeIf(String::isNotBlank)
        val suppressTrace = PocketExtensionRegistry.resolveChatPlatform(agent = platform, sessionId = sessionId)
            ?.suppressesTurnToolTraceFetch == true
        if (resources == null || anchorId == null || suppressTrace) {
            loadingFullTurn = false
            return@LaunchedEffect
        }
        loadingFullTurn = true
        val detail = try {
            resources.visibleTurnTools(anchorId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        fetchedTurnDetail = detail
        loadingFullTurn = false
    }
    val activities = remember(fetchedTurnDetail, liveActivities, active) {
        val fetched = fetchedTurnDetail
        if (fetched != null) {
            RunProgressModels.mergeFullTurnWithLiveActivities(fetched, liveActivities, active) ?: liveActivities
        } else {
            liveActivities
        }
    }
    val hasCompleteTurnSource = remember(liveAlreadyComplete, fetchedTurnDetail, activities) {
        liveAlreadyComplete || (
            fetchedTurnDetail != null &&
                !fetchedTurnDetail!!.readFailed &&
                fetchedTurnDetail!!.availability == TurnToolAvailability.Recorded &&
                activities.isNotEmpty()
            )
    }
    val activityWindowMeta = remember(activities, snapshot?.observedActivityCount, hasCompleteTurnSource) {
        resolveActivityWindowMeta(
            activities = activities,
            observedActivityCount = snapshot?.observedActivityCount,
            hasCompleteTurnSource = hasCompleteTurnSource
        )
    }
    val activityGroups = remember(activities, hasCompleteTurnSource) {
        buildChronologicalActivityGroups(activities, allowImplicitOrdinals = hasCompleteTurnSource)
    }
    val localExpandedGroupKeysState = remember(turnKey) { mutableStateOf(emptySet<String>()) }
    val activeExpandedGroupKeysState = expandedGroupKeysState ?: localExpandedGroupKeysState
    var expandedGroupKeys by activeExpandedGroupKeysState

    val goal = snapshot?.goal
    val focus = snapshot?.focus?.takeIf { it.isNotBlank() }
    val approval = snapshot?.pendingApproval
    val subagents = snapshot?.subagents.orEmpty()
    val changes = snapshot?.changes?.takeIf { !it.isEmpty }
    val phaseLabel = localizedRunPhaseLabel(snapshot?.phase)
    val elapsedText = if (active || hasBackgroundTasks) RunProgressModels.formatElapsedMmSs(snapshot?.turnStartedAt, nowMs) else ""
    val backgroundCount = snapshot?.backgroundTaskCount?.takeIf { it > 0 }
        ?: liveActivities.count {
            it.toolKind.equals("background", ignoreCase = true) &&
                it.state.lowercase(java.util.Locale.ROOT) in setOf("running", "waiting", "scheduled")
        }

    val copiedFormat = stringResource(R.string.chat_progress_copied_label)
    val goalSectionTitle = stringResource(R.string.chat_progress_goal_title)
    val sheetTitle = stringResource(R.string.chat_progress_sheet_title)
    val stepsSectionTitle = stringResource(R.string.chat_progress_steps_title)
    val subagentsSectionTitle = stringResource(R.string.chat_progress_subagents_title)
    val toolActivitiesTitle = stringResource(R.string.chat_progress_tool_activities)
    val changesChipTitle = changes?.summaryChipLabel().orEmpty().ifBlank { sheetTitle }

    val compoundPreviews = remember(
        approval, goal, focus, snapshot?.compaction, timers, extensionBlocks.size, steps.size, changes, subagents.size,
        activityGroups, expandedGroupKeys, sheetTitle, goalSectionTitle,
        stepsSectionTitle, subagentsSectionTitle, toolActivitiesTitle, changesChipTitle
    ) {
        buildList {
            add(FastScrollPreview("↑", sheetTitle))
            if (approval != null) add(FastScrollPreview("!", approval.title.ifBlank { sheetTitle }))
            if (goal != null) add(FastScrollPreview("◎", goal.title.ifBlank { goalSectionTitle }))
            if (focus != null) add(FastScrollPreview("●", focus))
            if (snapshot?.compaction != null) add(FastScrollPreview("»", sheetTitle))
            if (timers.isNotEmpty()) add(FastScrollPreview("◷", timers.first().label))
            repeat(extensionBlocks.size) { add(FastScrollPreview("·", sheetTitle)) }
            if (steps.isNotEmpty()) add(FastScrollPreview("${steps.count { it.isDone }}/${steps.size}", stepsSectionTitle))
            if (changes != null) add(FastScrollPreview("±", changesChipTitle))
            if (subagents.isNotEmpty()) add(FastScrollPreview("${subagents.size}", subagentsSectionTitle))
            if (activities.isNotEmpty()) {
                val sectionBadge = activityWindowMeta.knownTotalCount?.toString() ?: "${activities.size}"
                add(FastScrollPreview(sectionBadge, toolActivitiesTitle))
                activityGroups.forEach { group ->
                    val groupKey = "${sessionId}:grp:${group.rows.first().id}"
                    val isOpen = group.rows.size == 1 || groupKey in expandedGroupKeys
                    if (group.rows.size > 1) {
                        val grpPos = if (group.hasAbsoluteOrdinals) "#${group.startStep}–${group.endStep}" else "×${group.rows.size}"
                        add(FastScrollPreview(grpPos, toolActivitiesTitle))
                    }
                    if (isOpen) {
                        group.rows.forEachIndexed { localIdx, row ->
                            val pos = if (group.hasAbsoluteOrdinals) {
                                "#${row.activityOrdinal ?: (group.startStep + localIdx)}"
                            } else "\u2022"
                            val rowTitle = row.detailSummary.ifBlank { row.name.ifBlank { toolActivitiesTitle } }
                            add(FastScrollPreview(pos, rowTitle))
                        }
                    }
                }
                val tailPos = if (activityWindowMeta.hasAbsoluteOrdinals) {
                    val lastOrd = activities.lastOrNull()?.activityOrdinal ?: activityWindowMeta.knownTotalCount ?: activities.size
                    "#$lastOrd"
                } else "\u2022"
                add(FastScrollPreview(tailPos, toolActivitiesTitle))
            }
        }
    }
    val totalRows = compoundPreviews.size
    val showRail by remember(listState, totalRows) {
        derivedStateOf { listState.showOverflowFastScroller(totalRows, minItems = 4) }
    }
    val hasInspectorDivBlock = LocalV3DynamicCatalog.current.blockForSlot(POCKET_DIV_SLOT_CHAT_INSPECTOR_EXTRA) != null

    fun copyText(label: String, text: String) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        onToast(String.format(copiedFormat, label))
    }

    Box(
        modifier = modifier.then(
            if (embeddedInDock) Modifier.fillMaxSize()
            else Modifier.fillMaxWidth().fillMaxHeight(0.84f)
        )
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 18.dp,
                end = if (showRail) 28.dp else 18.dp,
                top = if (embeddedInDock) 12.dp else 0.dp,
                bottom = 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            // Header
            item(key = "header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text(
                                text = stringResource(R.string.chat_progress_sheet_title),
                                fontSize = 18.sp,
                                fontFamily = skin.typography.titleFont,
                                fontWeight = FontWeight.Bold,
                                color = inkMain
                            )
                            Box(
                                modifier = Modifier
                                    .clip(pillShape)
                                    .background((if (active) liveCol else if (hasBackgroundTasks) accent else inkSub).copy(alpha = if (night) 0.22f else 0.13f))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = when {
                                        snapshot?.isCompacting == true -> stringResource(R.string.compact_short)
                                        timers.isNotEmpty() -> stringResource(R.string.chat_wait_scheduled)
                                        active && elapsedText.isNotEmpty() -> stringResource(R.string.chat_progress_status_running_elapsed, elapsedText)
                                        active -> stringResource(R.string.chat_progress_status_running)
                                        hasBackgroundTasks && backgroundCount > 0 && elapsedText.isNotEmpty() -> "后台 $backgroundCount 个任务 · $elapsedText"
                                        hasBackgroundTasks && backgroundCount > 0 -> "后台 $backgroundCount 个任务"
                                        hasBackgroundTasks -> "后台任务进行中"
                                        else -> stringResource(R.string.chat_progress_status_ended)
                                    },
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (active) liveCol else if (hasBackgroundTasks) accent else inkSub
                                )
                            }
                            if (phaseLabel.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .clip(pillShape)
                                        .background(platformCol.copy(alpha = if (night) 0.22f else 0.13f))
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(phaseLabel, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = platformCol)
                                }
                            }
                        }
                        Text(localizedRunPlatformLabel(platform), fontSize = 11.5.sp, color = inkSub)
                    }
                    if (!embeddedInDock) {
                        AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
                    }
                }
            }

            // 0. Pending Approval Card
            if (approval != null) {
                item(key = "approval") {
                    Surface(
                        shape = cardShape,
                        color = if (editorial) noteBg else warnCol.copy(alpha = if (night) 0.18f else 0.10f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .border(0.95.dp, warnCol.copy(alpha = 0.42f), cardShape)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(
                                text = stringResource(
                                    if (approval.kind == "permission") R.string.chat_progress_waiting_permission
                                    else R.string.chat_progress_waiting_confirmation
                                ),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = warnCol
                            )
                            Text(approval.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = inkMain, lineHeight = 20.sp)
                            if (approval.summary.isNotBlank()) {
                                Text(approval.summary, fontSize = 12.sp, color = inkSub, lineHeight = 18.sp)
                            }
                        }
                    }
                }
            }

            // 1. Long-Task Goal Card (untruncated, vector target icon — zero emoji)
            if (goal != null) {
                item(key = "goal") {
                    Surface(
                        shape = cardShape,
                        color = if (editorial) noteBg else accent.copy(alpha = if (night) 0.16f else 0.08f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .border(0.9.dp, if (editorial) glassEdge else accent.copy(alpha = 0.28f), cardShape)
                            .clickable {
                                val full = listOf(goal.title, goal.detail).filter { it.isNotBlank() }.joinToString("\n")
                                copyText(goalSectionTitle, full)
                            }
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                RunProgressGoalIcon(tint = accent)
                                Text(
                                    text = goalSectionTitle,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = accent,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = localizedGoalStatusLabel(goal.status),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accent
                                )
                            }
                            Text(goal.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = inkMain, lineHeight = 20.sp)
                            if (goal.detail.isNotBlank() && !goal.detail.trim().equals(goal.title.trim(), ignoreCase = true)) {
                                Text(goal.detail, fontSize = 12.sp, color = inkSub, lineHeight = 18.sp)
                            }
                        }
                    }
                }
            }

            // 2. Focus Strip (untruncated)
            if (focus != null) {
                item(key = "focus") {
                    Surface(
                        shape = compactCardShape,
                        color = cardBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .border(0.85.dp, glassEdge, compactCardShape)
                    ) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 5.dp)
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (active) liveCol else accent)
                            )
                            Text(focus, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = inkMain, lineHeight = 18.sp, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            snapshot?.compaction?.let { event ->
                item(key = "compaction") {
                    Box(Modifier.padding(bottom = 12.dp)) { RunCompactionCard(event, snapshot.turnStartedAt) }
                }
            }
            if (timers.isNotEmpty()) {
                item(key = "waitTimers") {
                    Box(Modifier.padding(bottom = 12.dp)) { RunWaitTimersCard(timers, nowMs) }
                }
            }
            extensionBlocks.forEach { (ext, payload) ->
                item(key = "ext:${ext.extensionKey}") {
                    Box(modifier = Modifier.padding(bottom = 12.dp)) {
                        ext.DetailBlock(
                            payload = payload,
                            nowMs = nowMs,
                        )
                    }
                }
            }

            // 3. Full Steps Checklist
            if (steps.isNotEmpty()) {
                item(key = "steps") {
                    val done = steps.count { it.isDone }
                    val progress = (done.toFloat() / steps.size.toFloat()).coerceIn(0f, 1f)
                    Surface(
                        shape = cardShape,
                        color = cardBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .border(0.85.dp, glassEdge, cardShape)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = stringResource(R.string.chat_progress_steps_title),
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = inkMain,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("$done / ${steps.size}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = accent)
                            }
                            LinearProgressIndicator(
                                progress = { progress },
                                color = accent,
                                trackColor = inkSub.copy(alpha = 0.16f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(pillShape)
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                steps.forEach { step ->
                                    val (glyph, col) = when {
                                        step.isDone -> "✓" to liveCol
                                        step.isInProgress -> "●" to accent
                                        step.isFailed -> "✕" to dangerCol
                                        step.isSkipped -> "–" to inkSub
                                        else -> "○" to inkSub
                                    }
                                    Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth()) {
                                        if (step.isInProgress) RuntimeIndicator(col, true, modifier = Modifier.padding(top = 3.dp))
                                        else Text(glyph, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = col)
                                        Spacer(Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = step.title,
                                                fontSize = 12.5.sp,
                                                fontWeight = if (step.isInProgress) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (step.isDone || step.isSkipped) inkSub else inkMain,
                                                lineHeight = 18.sp
                                            )
                                            if (step.note.isNotBlank()) {
                                                Text(step.note, fontSize = 11.sp, color = inkSub, lineHeight = 15.5.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Collapsible Changes & Artifacts Capsule
            if (changes != null) {
                item(key = "changes") {
                    Box(modifier = Modifier.padding(bottom = 12.dp)) {
                        RunChangesCapsule(
                            changes = changes,
                            night = night,
                            palette = palette,
                            defaultExpanded = false,
                            onCopyPath = ::copyText
                        )
                    }
                }
            }

            // 5. Concurrent Subagents
            if (subagents.isNotEmpty()) {
                item(key = "subagents") {
                    Surface(
                        shape = cardShape,
                        color = cardBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .border(0.85.dp, glassEdge, cardShape)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.chat_progress_subagents_title),
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = inkMain
                            )
                            subagents.forEach { sub ->
                                val col = if (sub.isWorking) liveCol else inkSub
                                val subElapsed = if (sub.isWorking) RunProgressModels.formatElapsedCompact(sub.startedAt, nowMs) else ""
                                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    RuntimeIndicator(col, sub.isWorking, modifier = Modifier.padding(top = 3.dp))
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                            Text(sub.label, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = inkMain, modifier = Modifier.weight(1f))
                                            if (subElapsed.isNotEmpty()) {
                                                Text(subElapsed, fontSize = 10.5.sp, color = inkSub)
                                            }
                                        }
                                        if (sub.summary.isNotBlank()) {
                                            Text(sub.summary, fontSize = 11.5.sp, color = inkSub, lineHeight = 16.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 6. Complete Untruncated Tool & Activity Timeline rendered lazily inside this LazyColumn
            if (activities.isNotEmpty()) {
                progressToolTimelineItems(
                    groups = activityGroups,
                    totalSteps = activities.size,
                    expandedGroupKeys = expandedGroupKeys,
                    onToggleGroup = { key ->
                        expandedGroupKeys = if (key in expandedGroupKeys) {
                            expandedGroupKeys - key
                        } else {
                            expandedGroupKeys + key
                        }
                    },
                    sessionId = sessionId,
                    ink = inkMain,
                    muted = inkSub,
                    cardBg = cardBg,
                    borderColor = glassEdge,
                    night = night,
                    palette = palette,
                    paper = editorial,
                    onOpenFileDiff = onOpenFileDiff,
                    knownTotalSteps = activityWindowMeta.knownTotalCount,
                    hasAbsoluteOrdinals = activityWindowMeta.hasAbsoluteOrdinals,
                    loadingFullTurn = loadingFullTurn,
                    partialHint = fetchedTurnDetail?.availability == TurnToolAvailability.Partial
                )
            }

            if (hasInspectorDivBlock) {
                item(key = "v3_div_inspector_extra") {
                    PocketInspectorDivSlot(
                        slotId = POCKET_DIV_SLOT_CHAT_INSPECTOR_EXTRA,
                        sessionId = sessionId,
                        platform = platform,
                        chatStatus = chatStatus,
                        runProgress = snapshot,
                        tokens = skin,
                        onToast = onToast,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                    )
                }
            }

            if (snapshot?.compaction == null && approval == null && goal == null && focus == null && timers.isEmpty() && extensionBlocks.isEmpty() && steps.isEmpty() && subagents.isEmpty() && activities.isEmpty() && changes == null) {
                item(key = "empty") {
                    Surface(
                        shape = compactCardShape,
                        color = cardBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .border(0.85.dp, glassEdge, compactCardShape)
                    ) {
                        Text(
                            text = stringResource(R.string.chat_progress_empty_turn),
                            fontSize = 12.sp,
                            color = inkSub,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }
        }
        if (showRail && totalRows > 0) {
            ListFastScroller(
                rowCount = totalRows,
                description = stringResource(R.string.common_fast_scroll_named, sheetTitle),
                previewAt = { idx ->
                    compoundPreviews.getOrNull(idx) ?: FastScrollPreview("${idx + 1} / $totalRows", sheetTitle)
                },
                listState = listState,
                hasHeaderRow = false,
                paper = editorial,
                night = night,
                palette = palette,
                ink = inkMain,
                secondary = inkSub,
                accent = accent,
                modifier = Modifier.matchParentSize()
            )
        }
    }
}

@Composable
private fun localizedRunPlatformLabel(platform: String): String = when (platform.trim().lowercase(java.util.Locale.ROOT)) {
    "antigravity" -> stringResource(R.string.settings_agent_antigravity)
    "apm" -> stringResource(R.string.settings_agent_apm)
    "codex" -> stringResource(R.string.settings_agent_codex)
    else -> localizedPlatformLabel(platform).ifBlank { stringResource(R.string.chat_role_assistant) }
}
