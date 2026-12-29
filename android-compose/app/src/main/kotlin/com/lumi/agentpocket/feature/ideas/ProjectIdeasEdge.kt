package com.lumi.agentpocket

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.launch

private val b0MountSerial = AtomicLong(1L)

internal fun insertIdea(value: TextFieldValue, text: String): TextFieldValue {
    val start = value.selection.min
    return TextFieldValue(value.text.replaceRange(start, value.selection.max, text), TextRange(start + text.length))
}

private val SERVER_GOAL_TERMINAL_STATUSES = setOf("completed", "done", "canceled", "cancelled", "failed")
private val SERVER_GOAL_ACTIVE_STATUSES = setOf("active", "running", "in_progress", "paused", "blocked")

/**
 * Local persistent dismissal store for active long-goals on platforms without a server-side
 * `/goal/clear` RPC (e.g. Antigravity). Keyed by `sessionId|title|startedAt` so manually
 * deleted goals vanish immediately across refresh/SSE/reopen while any brand-new `/goal`
 * still surfaces cleanly.
 */
internal object GoalDismissalStore {
    private const val PREFS_NAME = "agent_pocket_goal_dismissals"
    private const val KEY_FINGERPRINTS = "fingerprints"
    private const val MAX_ENTRIES = 64

    private val hydrated = java.util.concurrent.atomic.AtomicBoolean(false)
    private val dismissedState = mutableStateOf<Set<String>>(emptySet())

    fun hydrate(context: android.content.Context) {
        if (!hydrated.compareAndSet(false, true)) return
        val loaded = runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
                .getStringSet(KEY_FINGERPRINTS, emptySet())
                ?.toSet()
                .orEmpty()
        }.getOrDefault(emptySet())
        if (loaded.isNotEmpty()) {
            dismissedState.value = dismissedState.value + loaded
        }
    }

    fun fingerprint(sessionId: String, goal: RunProgressModels.RunGoal): String =
        "${sessionId.trim()}|${goal.title.trim()}|${goal.startedAt.orEmpty().trim()}"

    fun dismiss(context: android.content.Context, sessionId: String, goal: RunProgressModels.RunGoal?) {
        if (sessionId.isBlank() || goal == null) return
        val key = fingerprint(sessionId, goal)
        val updated = (dismissedState.value + key).let { set ->
            if (set.size > MAX_ENTRIES) set.toList().takeLast(MAX_ENTRIES).toSet() else set
        }
        dismissedState.value = updated
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
                .edit()
                .putStringSet(KEY_FINGERPRINTS, HashSet(updated))
                .apply()
        }
    }

    fun isDismissed(sessionId: String, goal: RunProgressModels.RunGoal?): Boolean {
        if (sessionId.isBlank() || goal == null) return false
        return fingerprint(sessionId, goal) in dismissedState.value
    }
}

internal fun isSessionLongGoal(goal: RunProgressModels.RunGoal?): Boolean {
    if (goal == null) return false
    return goal.mode.trim().equals("long_goal", ignoreCase = true)
}

internal fun isServerGoalTerminal(goal: RunProgressModels.RunGoal?): Boolean {
    if (!isSessionLongGoal(goal)) return false
    val status = goal?.status?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
    return status in SERVER_GOAL_TERMINAL_STATUSES
}

internal fun isServerGoalActive(goal: RunProgressModels.RunGoal?): Boolean {
    if (!isSessionLongGoal(goal)) return false
    val status = goal!!.status.trim().lowercase(java.util.Locale.ROOT)
    if (status in SERVER_GOAL_TERMINAL_STATUSES) return false
    return status in SERVER_GOAL_ACTIVE_STATUSES || status.isEmpty()
}

internal fun resolveGoalModeActiveForSession(
    sessionId: String,
    chatStatus: String?,
    sessionStatus: String?,
    runProgress: RunProgressModels.RunProgressSnapshot?,
    receiptGroups: Collection<List<SlashReceipt>>,
    sessionGoal: RunProgressModels.RunGoal? = null,
): Boolean {
    val effectiveGoal = sessionGoal ?: runProgress?.goal
    if (effectiveGoal != null && GoalDismissalStore.isDismissed(sessionId, effectiveGoal)) {
        return false
    }
    if (isSessionLongGoal(effectiveGoal)) {
        if (isServerGoalTerminal(effectiveGoal)) return false
        if (isServerGoalActive(effectiveGoal)) return true
    }
    if (sessionId.isNotBlank()) {
        val hasActiveGoalReceipt = receiptGroups.any { list ->
            list.any { receipt ->
                receipt.intent.sid == sessionId && isGoalModeActiveReceipt(receipt)
            }
        }
        if (hasActiveGoalReceipt) return true
    }
    return isSessionLongGoal(effectiveGoal) && isChatSessionRunning(chatStatus, sessionStatus, runProgress)
}

internal fun shouldShowProjectIdeasEdge(
    hasChoices: Boolean,
    hasPendingApproval: Boolean,
    hasOpenedAttachment: Boolean,
    hasOpenedRichMedia: Boolean,
    hasProcessTurn: Boolean,
    pureReadingMode: Boolean = false,
    useMapMode: Boolean = false,
    suppressedByReadingMode: Boolean = pureReadingMode || useMapMode,
    hubEnabled: Boolean = true,
): Boolean = hubEnabled &&
    hasChoices &&
    !hasPendingApproval &&
    !hasOpenedAttachment &&
    !hasOpenedRichMedia &&
    !hasProcessTurn &&
    !suppressedByReadingMode

@Composable
internal fun ProjectIdeasEdge(
    state: ChatProjection,
    continuity: ChatContinuity,
    top: Dp,
    bottom: Dp,
    updateDraft: (String) -> Unit,
    topTuckedSide: ChromeTuckSide = ChromeTuckSide.NONE,
    suppressedByReadingMode: Boolean = false,
    sessionDocuments: List<SessionDocumentMention> = emptyList(),
) {
    val hubEnabled = LocalEngineeringHubController.current.enabled
    val host = LocalProjectIdeas.current ?: return
    val session = state.activeSession ?: return
    val sessionProject = host.key(session.projectId, session.projectName)
    val starredHost = LocalStarredDocumentHost.current
    val resolvedSessionDocuments = remember(
        sessionDocuments,
        session.id,
        session.displayTitle,
        sessionProject,
        session.projectId,
        state.mapData.turns,
    ) {
        if (sessionDocuments.isNotEmpty()) {
            sessionDocuments
        } else {
            collectSessionDocumentMentions(
                sessionId = session.id,
                sessionTitle = resolveChatTopBarTitle(session),
                projectKey = sessionProject ?: session.projectId,
                turns = state.mapData.turns,
            )
        }
    }
    LaunchedEffect(starredHost, session.id, resolvedSessionDocuments) {
        if (starredHost != null && resolvedSessionDocuments.isNotEmpty()) {
            starredHost.store.observeMentions(resolvedSessionDocuments)
        }
    }
    val choices = remember(host.hub, host.projectNames, session.projectId, session.projectName) {
        host.choices(session.projectId, session.projectName)
    }
    val fallbackProjectLabel = stringResource(R.string.hub_title)
    val resolvedChoices = remember(choices, fallbackProjectLabel) {
        resolveDrawerChoicesWithFallback(choices, fallbackProjectLabel)
    }
    if (!shouldShowProjectIdeasEdge(
            hasChoices = resolvedChoices.isNotEmpty(),
            hasPendingApproval = state.runProgress?.pendingApproval != null,
            hasOpenedAttachment = continuity.openedAttachment.value != null,
            hasOpenedRichMedia = continuity.openedRichMedia.value != null,
            hasProcessTurn = continuity.processTurn.value != null,
            pureReadingMode = suppressedByReadingMode,
            useMapMode = state.useMapMode,
            hubEnabled = hubEnabled,
        )
    ) return
    key(session.id) {
        val showHandle = resolveEdgeHandleVisible(
            hubEnabled = hubEnabled,
            projectPreference = host.handlePreference(session.projectId, session.projectName),
        )
        EdgeArcCaptureLayer(
            state = state,
            continuity = continuity,
            sessionProject = sessionProject,
            choices = resolvedChoices,
            showHandle = showHandle,
            host = host,
            top = top,
            bottom = bottom,
            topTuckedSide = topTuckedSide,
            updateDraft = updateDraft,
        )
    }
}

@Composable
private fun EdgeArcCaptureLayer(
    state: ChatProjection,
    continuity: ChatContinuity,
    sessionProject: String?,
    choices: Map<String, String>,
    showHandle: Boolean,
    host: ProjectIdeasHost,
    top: Dp,
    bottom: Dp,
    topTuckedSide: ChromeTuckSide,
    updateDraft: (String) -> Unit,
) {
    val prefs = host.prefs
    val activeSessionId = state.activeSession?.id.orEmpty()
    val defaultProject = sessionProject?.takeIf(choices::containsKey) ?: choices.keys.first()
    var recentProjects by remember(prefs, activeSessionId) { mutableStateOf(prefs.recentProjects(activeSessionId)) }
    val project = recentProjects.restoreDrawerProject(choices.keys, defaultProject)

    var position by remember(prefs) { mutableStateOf(SidebarPosition(prefs.left(state.edgeHandleLeft), prefs.height())) }
    val heightAnim = remember(prefs) { Animatable(position.height) }
    var overlayState by remember { mutableStateOf(EdgeArcOverlayState()) }
    var captureOpen by remember { mutableStateOf(false) }
    var captureAutoFocus by remember { mutableStateOf(true) }
    var pendingDraftText by remember(prefs, activeSessionId, project) {
        mutableStateOf(prefs.captureDraft(activeSessionId, project))
    }
    val coroutineScope = rememberCoroutineScope()

    val slashController = LocalSlashController.current
    val goalModeActive = resolveGoalModeActiveForSession(
        sessionId = activeSessionId,
        chatStatus = state.chatStatus,
        sessionStatus = state.activeSession?.status,
        runProgress = state.runProgress,
        receiptGroups = slashController?.receipts?.values.orEmpty(),
        sessionGoal = state.sessionGoal,
    )

    val material = sidebarMaterial(state.nightMode, state.themePalette)
    val density = LocalDensity.current
    val statusBarTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    val navigationBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    val imeBottomPx = WindowInsets.ime.getBottom(density).toFloat()
    val latestImeBottomPx by rememberUpdatedState(imeBottomPx)

    // Reactive sync from Settings Left/Right side switch (preserves existing vertical height!)
    LaunchedEffect(state.edgeHandleLeft) {
        if (position.left != state.edgeHandleLeft) {
            position = position.copy(left = state.edgeHandleLeft)
        }
    }

    LaunchedEffect(prefs, activeSessionId, project, captureOpen) {
        pendingDraftText = prefs.captureDraft(activeSessionId, project)
    }

    val quickNoteTag = stringResource(R.string.hub_tag_quick_note)
    val latestQuickNoteTag by rememberUpdatedState(quickNoteTag)
    val boundScope = remember(project, activeSessionId) {
        B0Scope(project, activeSessionId, b0MountSerial.getAndIncrement())
    }
    val latestScope by rememberUpdatedState(boundScope)
    val latestProject by rememberUpdatedState(project)
    val latestState by rememberUpdatedState(state)
    val latestHost by rememberUpdatedState(host)
    val latestUpdateDraft by rememberUpdatedState(updateDraft)
    var intentSeq by remember { mutableLongStateOf(0L) }

    val intentBus = remember(boundScope, continuity) {
        ScopedUiIntentBus(
            boundScope = boundScope,
            currentScope = { latestScope.copy(session = latestState.activeSession?.id.orEmpty()) },
            canInsertDraft = { latestState.activeSession?.writable == true },
            currentDraftText = { continuity.editorValue(latestState.activeDraft).text },
            onInsertText = { text ->
                val current = continuity.editorValue(latestState.activeDraft)
                continuity.edit(insertIdea(current, text), latestState.activeDraft, latestUpdateDraft)
                true
            },
            onQuickCaptureIdea = { proj, title, notes, tags ->
                latestHost.createIdea?.let { create ->
                    create(proj, title, notes, tags)
                    latestHost.refresh()
                } != null
            }
        )
    }

    fun openQuickCapture() {
        val imeOpenNow = latestImeBottomPx > 0f
        captureAutoFocus = shouldAutoFocusQuickNoteOnOpen(
            hostComposerFocused = continuity.composerFocused.value,
            imeOpen = imeOpenNow,
        )
        recentProjects = prefs.recentProjects(activeSessionId)
        captureOpen = true
        host.refresh()
    }

    LaunchedEffect(continuity.ideaPanelRequested.value) {
        if (continuity.ideaPanelRequested.value) {
            continuity.ideaPanelRequested.value = false
            openQuickCapture()
        }
    }

    DisposableEffect(continuity) {
        onDispose {
            continuity.ideaPanelRequested.value = false
            continuity.edgeArcActive.value = false
            continuity.edgeArcStage.value = EdgeArcStage.RESTING
            continuity.quickCaptureActive.value = false
            continuity.quickCaptureFocused.value = false
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val targetHandleTopInset = resolveEdgeHandleTopClearance(
            baseTop = top,
            statusBarTop = statusBarTop,
            handleLeft = position.left,
            topTuckedSide = topTuckedSide,
        )
        val handleTopInset by animateDpAsState(
            targetValue = targetHandleTopInset,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
            label = "edgeHandleTopClearance",
        )
        val handleBottomInset = maxOf(bottom, sidebarComposerClearance(navigationBottom))
        val displayHeight = if (overlayState.verticalSliding) position.height else heightAnim.value
        val handlePlacement = placeEdgeHandle(maxHeight, handleTopInset, handleBottomInset, displayHeight)
        val viewportWidthPx = with(density) { maxWidth.toPx() }
        val safeTopDp = maxOf(statusBarTop + 8.dp, handleTopInset)
        val safeBottomDp = (maxHeight - handleBottomInset).coerceAtLeast(safeTopDp)
        val safeTopPx = with(density) { safeTopDp.toPx() }
        val safeBottomPx = with(density) { safeBottomDp.toPx() }
        val trackTopPx = with(density) { handlePlacement.panelTop.toPx() }
        val trackTravelPx = with(density) { handlePlacement.handleTravel.toPx() }
        val hitHeightPx = with(density) { EDGE_HANDLE_HIT_HEIGHT_DP.dp.toPx() }

        val currentHandleCenterY = trackTopPx + trackTravelPx * displayHeight + hitHeightPx / 2f

        if (captureOpen) {
            val viewportHeightPx = with(density) { maxHeight.toPx() }
            val chatBottomPx = with(density) { bottom.toPx() }

            QuickIdeaCaptureOverlay(
                visible = captureOpen,
                leftSide = position.left,
                handleCenterYPx = currentHandleCenterY,
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
                safeTopPx = safeTopPx,
                safeBottomPx = safeBottomPx,
                chatBottomPx = chatBottomPx,
                imeBottomPx = imeBottomPx,
                autoFocusOnOpen = captureAutoFocus,
                continuity = continuity,
                project = project,
                projects = choices,
                sessionId = activeSessionId,
                preferences = prefs,
                material = material,
                canCapture = host.createIdea != null,
                externalDragging = overlayState.verticalSliding,
                onSelectProject = { next ->
                    if (project != next) {
                        recentProjects = listOf(next)
                        prefs.saveProject(activeSessionId, next)
                    }
                },
                onCapture = { title ->
                    val reqId = B0RequestId("idea-capture-${boundScope.mountGeneration}-${++intentSeq}")
                    intentBus.submit(
                        reqId,
                        B0Intent.QuickCaptureIdea(title, notes = "", tags = latestQuickNoteTag),
                    ) is B0Receipt.Applied
                },
                onDraftChanged = { next -> pendingDraftText = next },
                onDismiss = { captureOpen = false },
            )
        }

        // A cancelled gesture animates back. A panel handoff releases the overlay immediately.
        EdgeArcDockOverlay(
            state = overlayState,
            viewportWidthPx = viewportWidthPx,
            safeTopPx = safeTopPx,
            safeBottomPx = safeBottomPx,
            night = state.nightMode,
            palette = state.themePalette,
            paper = material.paper,
        )

        // P-1JK: Keep the handle visibly mounted on the edge beside the open sticky note so tapping
        // toggles the note and vertical sliding glides the sticky note smoothly along in real time.
        if (showHandle && handlePlacement.height >= EDGE_HANDLE_HIT_HEIGHT_DP.dp && maxWidth > 0.dp) {
            val sideFraction by animateFloatAsState(
                targetValue = if (position.left) 0f else 1f,
                animationSpec = spring(
                    dampingRatio = 0.78f,
                    stiffness = 720f,
                ),
                label = "edgeHandleSideFraction",
            )
            val effectiveHitWidthDp = if (captureOpen) {
                EDGE_HANDLE_CAPTURE_OPEN_HIT_WIDTH_DP
            } else {
                EDGE_HANDLE_HIT_WIDTH_DP
            }
            val tabX = (maxWidth - effectiveHitWidthDp.dp).coerceAtLeast(0.dp) * sideFraction
            val tabXPx = with(density) { tabX.toPx() }
            val handleTopPx = with(density) { handlePlacement.handleTop.toPx() }

            val scheduledTaskSummary = ScheduleCountSummary.fromSnapshot(state.scheduledTasks)
            EdgeArcHandle(
                modifier = Modifier
                    .absoluteOffset { IntOffset(tabX.roundToPx(), handlePlacement.handleTop.roundToPx()) }
                    .systemGestureExclusion(),
                left = position.left,
                height = position.height,
                material = material,
                viewportWidthPx = viewportWidthPx,
                safeTopPx = safeTopPx,
                safeBottomPx = safeBottomPx,
                trackTopPx = trackTopPx,
                trackTravelPx = trackTravelPx,
                tabXPx = tabXPx,
                handleTopPx = handleTopPx,
                overlayActive = overlayState.active || overlayState.verticalSliding,
                pressing = overlayState.pressing,
                hasPendingDraft = shouldShowQuickNoteDraftBead(
                    captureOpen = captureOpen,
                    draftText = pendingDraftText,
                ),
                goalModeActive = goalModeActive,
                scheduledTaskSummary = scheduledTaskSummary,
                hitWidthDp = effectiveHitWidthDp,
                onQuickCapture = {
                    if (captureOpen) captureOpen = false else openQuickCapture()
                },
                onOpenHub = {
                    captureOpen = false
                    latestHost.onOpenHub(latestProject)
                },
                onOpenGoalInspector = {
                    captureOpen = false
                    continuity.showGoalInspectorSheet.value = true
                },
                onOpenScheduledTasks = {
                    captureOpen = false
                    continuity.showScheduledTasksSheet.value = true
                },
                onOpenDocs = {
                    captureOpen = false
                    continuity.showSessionDocsSheet.value = true
                },
                onOverlayChange = { next ->
                    overlayState = next
                    continuity.edgeArcActive.value = next.isEngaged
                    continuity.edgeArcStage.value = next.stage
                },
                onMove = { side, fraction ->
                    position = SidebarPosition(side, fraction)
                    coroutineScope.launch { heightAnim.snapTo(fraction) }
                },
                onPersist = { saved ->
                    position = saved
                    coroutineScope.launch { heightAnim.snapTo(saved.height) }
                    prefs.place(saved.left, saved.height)
                    if (saved.left != latestState.edgeHandleLeft) {
                        latestHost.onSelectEdgeHandleSide?.invoke(saved.left)
                    }
                },
            )
        }
    }
}
