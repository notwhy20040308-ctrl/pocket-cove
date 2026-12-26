package com.lumi.agentpocket

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Pure two-layer navigation stack for Project Hub:
 * - Opening from `initialTab == 0` starts at `[Overview]`.
 * - Opening directly from a Home domain tile (`1`/`2`/`3`) starts at `[Subpage]`, so system back
 *   exits symmetrically to Home while top-left back pill lets the user jump to `[Overview]` anytime.
 * - Drilling down from `Overview` pushes `[Overview, Subpage]`, so system edge-swipe back pops
 *   smoothly to `[Overview]` instead of dismissing the entire sheet.
 */
internal data class HubBackStack(
    val entries: List<HubPage> = listOf(HubPage.Overview),
    val lastDirection: HubNavDirection = HubNavDirection.Reset
) {
    init {
        require(entries.isNotEmpty()) { "HubBackStack must contain at least one page" }
    }

    val current: HubPage get() = entries.last()
    val isOverview: Boolean get() = current == HubPage.Overview
    val canPop: Boolean get() = entries.size > 1
    val depth: Int get() = entries.size

    fun push(target: HubPage): HubBackStack {
        if (target == current) return this
        if (target == HubPage.Overview) return goToOverview()
        val nextEntries = if (entries.first() == HubPage.Overview) {
            listOf(HubPage.Overview, target)
        } else {
            entries.filterNot { it == target } + target
        }
        return HubBackStack(entries = nextEntries, lastDirection = HubNavDirection.Forward)
    }

    fun goToOverview(): HubBackStack {
        if (entries == listOf(HubPage.Overview)) return this
        return HubBackStack(entries = listOf(HubPage.Overview), lastDirection = HubNavDirection.Backward)
    }

    fun popOrDismiss(): Pair<HubBackStack, Boolean> {
        if (!canPop) return this to false
        return HubBackStack(entries = entries.dropLast(1), lastDirection = HubNavDirection.Backward) to true
    }

    companion object {
        fun initial(initialTab: Int): HubBackStack =
            HubBackStack(entries = listOf(HubPage.fromTabIndex(initialTab)), lastDirection = HubNavDirection.Reset)

        val Saver: Saver<HubBackStack, List<Int>> = Saver(
            save = { stack ->
                buildList {
                    add(stack.lastDirection.ordinal)
                    stack.entries.forEach { add(it.tabIndex) }
                }
            },
            restore = { saved ->
                if (saved.size < 2) HubBackStack()
                else HubBackStack(
                    entries = saved.drop(1).map { HubPage.fromTabIndex(it) }.ifEmpty { listOf(HubPage.Overview) },
                    lastDirection = HubNavDirection.entries.getOrElse(saved.first()) { HubNavDirection.Reset }
                )
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProjectHubKeepAliveOverlay(
    currentVisit: () -> HubOverlayVisit,
    rawState: AgentPocketUiState,
    overviewCache: HubOverviewCache,
    store: PocketStore,
    onRefresh: () -> Unit,
    onUploadIssueAttachment: (Uri, Boolean, (Int) -> Unit, (PendingAttachmentItem?, String?) -> Unit) -> Unit,
    onUpdateIssueDraft: (BacklogModels.IssueDraft) -> Unit,
    onClearIssueDraft: () -> Unit,
    onAppendIssueDraftAttachment: (PendingAttachmentItem) -> Unit,
    onCreateIssue: (project: String, title: String, desc: String, severity: String, module: String, evidenceRef: String?, notifyCoordinator: Boolean) -> Unit,
    onUpdateIssueStatus: (issueId: String, nextStatus: String) -> Unit = { _, _ -> },
    onUpdateIssue: (issueId: String, title: String, desc: String, severity: String, module: String, status: String?, evidenceRef: String?) -> Unit = { _, _, _, _, _, _, _ -> },
    onDiscussIssue: (BacklogModels.IssueItem) -> Unit = {},
    onUpdateIdeaDraft: (BacklogModels.IdeaDraft) -> Unit,
    onClearIdeaDraft: () -> Unit,
    onAppendIdeaDraftAttachment: (PendingAttachmentItem) -> Unit = {},
    onCreateIdea: (project: String, title: String, notes: String, tags: String) -> Unit,
    onUpdateIdeaStatus: (ideaId: String, nextStatus: String) -> Unit,
    onUpdateIdea: (ideaId: String, title: String, notes: String, tags: String, status: String) -> Unit = { id, _, _, _, st -> onUpdateIdeaStatus(id, st) },
    onDiscussIdea: (BacklogModels.IdeaItem) -> Unit = {},
    onPromoteIdeaToIssue: (BacklogModels.IdeaItem) -> Unit,
    onSettleMission: (missionId: String, memberIds: List<String>?, archiveSession: Boolean) -> Unit,
    onHaltMission: (missionId: String, memberIds: List<String>) -> Unit,
    onJumpToSession: (String) -> Unit,
    onJumpToAnchor: (CollabJumpTarget) -> Unit = { onJumpToSession(it.sessionId) },
    onLoadCollabDetail: (String, (CollabTopicDetail?, String?) -> Unit) -> Unit = { _, cb -> cb(null, null) },
    onResolveCollabConflict: (String, String, String, List<String>, String?, String, (Boolean) -> Unit) -> Unit = { _, _, _, _, _, _, cb -> cb(false) },
    onAcceptCollabHandoff: (String, String, Int, String, (Boolean) -> Unit) -> Unit = { _, _, _, _, cb -> cb(false) },
    onRejectCollabHandoff: (String, String, Int, String, String, (Boolean) -> Unit) -> Unit = { _, _, _, _, _, cb -> cb(false) },
    onSetCollabDecision: (String, String, String, String?, (Boolean) -> Unit) -> Unit = { _, _, _, _, cb -> cb(false) },
    onWithdrawCollabDecision: (String, String, String, String, (Boolean) -> Unit) -> Unit = { _, _, _, _, cb -> cb(false) },
    onPostCollabNote: (String, String, (Boolean) -> Unit) -> Unit = { _, _, cb -> cb(false) },
    onDismiss: () -> Unit
) {
    val (visible, openNonce, hubKey, retainedVisits, initialTab, initialProject) = currentVisit()
    val pages = rememberSaveableStateHolder()
    val visitStore = remember { ProjectHubKeepAliveSessionStore() }
    LaunchedEffect(retainedVisits) { visitStore.retainOnly(retainedVisits) }

    var keepMountedDuringExit by remember { mutableStateOf(visible) }
    if (visible && !keepMountedDuringExit) keepMountedDuringExit = true
    if (!visible && !keepMountedDuringExit) return

    val actions = HubSheetActions(
        onRefresh = onRefresh, onAutoRefresh = null,
        onUploadIssueAttachment = onUploadIssueAttachment, onUpdateIssueDraft = onUpdateIssueDraft,
        onClearIssueDraft = onClearIssueDraft, onAppendIssueDraftAttachment = onAppendIssueDraftAttachment,
        onCreateIssue = onCreateIssue, onUpdateIssueStatus = onUpdateIssueStatus, onUpdateIssue = onUpdateIssue,
        onDiscussIssue = onDiscussIssue, onUpdateIdeaDraft = onUpdateIdeaDraft, onClearIdeaDraft = onClearIdeaDraft,
        onAppendIdeaDraftAttachment = onAppendIdeaDraftAttachment, onCreateIdea = onCreateIdea,
        onUpdateIdeaStatus = onUpdateIdeaStatus, onUpdateIdea = onUpdateIdea, onDiscussIdea = onDiscussIdea,
        onPromoteIdeaToIssue = onPromoteIdeaToIssue, onSettleMission = onSettleMission, onHaltMission = onHaltMission,
        onJumpToSession = onJumpToSession, onJumpToAnchor = onJumpToAnchor,
        onLoadCollabDetail = onLoadCollabDetail, onResolveCollabConflict = onResolveCollabConflict,
        onAcceptCollabHandoff = onAcceptCollabHandoff, onRejectCollabHandoff = onRejectCollabHandoff,
        onSetCollabDecision = onSetCollabDecision, onWithdrawCollabDecision = onWithdrawCollabDecision,
        onPostCollabNote = onPostCollabNote, onDismiss = onDismiss
    )
    ProjectHubHost(
        inWindowKeepAlive = true, visible = visible, openNonce = openNonce, hubKey = hubKey,
        retainedVisits = retainedVisits, externalPages = pages, externalVisitStore = visitStore,
        onKeepAliveExitFinished = { if (!visible) keepMountedDuringExit = false },
        rawState = rawState, overviewCache = overviewCache,
        store = store, initialTab = initialTab, initialProject = initialProject, actions = actions
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProjectHubSheet(
    state: AgentPocketUiState,
    store: PocketStore,
    initialTab: Int = 0,
    initialProject: String? = null,
    onRefresh: () -> Unit,
    onAutoRefresh: () -> Unit = onRefresh,
    onUploadIssueAttachment: (Uri, Boolean, (Int) -> Unit, (PendingAttachmentItem?, String?) -> Unit) -> Unit,
    onUpdateIssueDraft: (BacklogModels.IssueDraft) -> Unit,
    onClearIssueDraft: () -> Unit,
    onAppendIssueDraftAttachment: (PendingAttachmentItem) -> Unit,
    onCreateIssue: (project: String, title: String, desc: String, severity: String, module: String, evidenceRef: String?, notifyCoordinator: Boolean) -> Unit,
    onUpdateIssueStatus: (issueId: String, nextStatus: String) -> Unit = { _, _ -> },
    onUpdateIssue: (issueId: String, title: String, desc: String, severity: String, module: String, status: String?, evidenceRef: String?) -> Unit = { _, _, _, _, _, _, _ -> },
    onDiscussIssue: (BacklogModels.IssueItem) -> Unit = {},
    onUpdateIdeaDraft: (BacklogModels.IdeaDraft) -> Unit,
    onClearIdeaDraft: () -> Unit,
    onAppendIdeaDraftAttachment: (PendingAttachmentItem) -> Unit = {},
    onCreateIdea: (project: String, title: String, notes: String, tags: String) -> Unit,
    onUpdateIdeaStatus: (ideaId: String, nextStatus: String) -> Unit,
    onUpdateIdea: (ideaId: String, title: String, notes: String, tags: String, status: String) -> Unit = { id, _, _, _, st -> onUpdateIdeaStatus(id, st) },
    onDiscussIdea: (BacklogModels.IdeaItem) -> Unit = {},
    onPromoteIdeaToIssue: (BacklogModels.IdeaItem) -> Unit,
    onSettleMission: (missionId: String, memberIds: List<String>?, archiveSession: Boolean) -> Unit,
    onHaltMission: (missionId: String, memberIds: List<String>) -> Unit,
    onJumpToSession: (String) -> Unit,
    onJumpToAnchor: (CollabJumpTarget) -> Unit = { onJumpToSession(it.sessionId) },
    onLoadCollabDetail: (String, (CollabTopicDetail?, String?) -> Unit) -> Unit = { _, cb -> cb(null, null) },
    onResolveCollabConflict: (String, String, String, List<String>, String?, String, (Boolean) -> Unit) -> Unit = { _, _, _, _, _, _, cb -> cb(false) },
    onAcceptCollabHandoff: (String, String, Int, String, (Boolean) -> Unit) -> Unit = { _, _, _, _, cb -> cb(false) },
    onRejectCollabHandoff: (String, String, Int, String, String, (Boolean) -> Unit) -> Unit = { _, _, _, _, _, cb -> cb(false) },
    onSetCollabDecision: (String, String, String, String?, (Boolean) -> Unit) -> Unit = { _, _, _, _, cb -> cb(false) },
    onWithdrawCollabDecision: (String, String, String, String, (Boolean) -> Unit) -> Unit = { _, _, _, _, cb -> cb(false) },
    onPostCollabNote: (String, String, (Boolean) -> Unit) -> Unit = { _, _, cb -> cb(false) },
    onDismiss: () -> Unit
) {
    val actions = HubSheetActions(
        onRefresh = onRefresh, onAutoRefresh = onAutoRefresh,
        onUploadIssueAttachment = onUploadIssueAttachment, onUpdateIssueDraft = onUpdateIssueDraft,
        onClearIssueDraft = onClearIssueDraft, onAppendIssueDraftAttachment = onAppendIssueDraftAttachment,
        onCreateIssue = onCreateIssue, onUpdateIssueStatus = onUpdateIssueStatus, onUpdateIssue = onUpdateIssue,
        onDiscussIssue = onDiscussIssue, onUpdateIdeaDraft = onUpdateIdeaDraft, onClearIdeaDraft = onClearIdeaDraft,
        onAppendIdeaDraftAttachment = onAppendIdeaDraftAttachment, onCreateIdea = onCreateIdea,
        onUpdateIdeaStatus = onUpdateIdeaStatus, onUpdateIdea = onUpdateIdea, onDiscussIdea = onDiscussIdea,
        onPromoteIdeaToIssue = onPromoteIdeaToIssue, onSettleMission = onSettleMission, onHaltMission = onHaltMission,
        onJumpToSession = onJumpToSession, onJumpToAnchor = onJumpToAnchor,
        onLoadCollabDetail = onLoadCollabDetail, onResolveCollabConflict = onResolveCollabConflict,
        onAcceptCollabHandoff = onAcceptCollabHandoff, onRejectCollabHandoff = onRejectCollabHandoff,
        onSetCollabDecision = onSetCollabDecision, onWithdrawCollabDecision = onWithdrawCollabDecision,
        onPostCollabNote = onPostCollabNote, onDismiss = onDismiss
    )
    ProjectHubHost(
        inWindowKeepAlive = false, visible = true, openNonce = 0, hubKey = "", retainedVisits = emptySet(),
        rawState = state, overviewCache = remember { HubOverviewCache() },
        store = store, initialTab = initialTab, initialProject = initialProject, actions = actions
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProjectHubHost(
    inWindowKeepAlive: Boolean,
    visible: Boolean,
    openNonce: Int,
    hubKey: String,
    retainedVisits: Set<String>,
    externalPages: SaveableStateHolder? = null,
    externalVisitStore: ProjectHubKeepAliveSessionStore? = null,
    onKeepAliveExitFinished: () -> Unit = {},
    rawState: AgentPocketUiState,
    overviewCache: HubOverviewCache,
    store: PocketStore,
    initialTab: Int,
    initialProject: String?,
    actions: HubSheetActions,
) {
    val rawHub = rawState.projectHub
    val pages = externalPages ?: rememberSaveableStateHolder()
    val visitStore = externalVisitStore ?: remember { ProjectHubKeepAliveSessionStore() }
    val projectOptions = remember(rawHub, rawState.projects, rawState.sessions) {
        HubProjectScopeStore.buildScopeOptions(rawHub, rawState.projects, rawState.sessions)
    }
    val availableProjectKeys = remember(projectOptions) {
        projectOptions.mapTo(LinkedHashSet()) { it.key }
    }
    val totalOpenIssues = remember(rawHub.issues) {
        rawHub.issues.count { it.isActiveWork() }
    }
    var selectedProject by remember(store.hostId) {
        mutableStateOf(
            HubProjectScopeStore.resolveInitialScope(
                explicitProject = initialProject,
                rawSavedValue = HubProjectScopeStore.readRawSavedValue(store),
                availableKeys = availableProjectKeys,
                coordinators = rawHub.coordinators,
                allowUnlisted = rawHub.loading || rawHub.lastSyncedMs == 0L,
            )
        )
    }

    LaunchedEffect(visible, openNonce, hubKey, initialProject, store.hostId) {
        if (!visible) return@LaunchedEffect
        val existingVisit = if (inWindowKeepAlive && hubKey.isNotBlank()) visitStore.snapshotFor(hubKey) else null
        if (existingVisit != null) {
            selectedProject = existingVisit.selectedProject
        } else {
            val resolved = HubProjectScopeStore.resolveInitialScope(
                explicitProject = initialProject,
                rawSavedValue = HubProjectScopeStore.readRawSavedValue(store),
                availableKeys = availableProjectKeys,
                coordinators = rawHub.coordinators,
                allowUnlisted = rawHub.loading || rawHub.lastSyncedMs == 0L,
            )
            selectedProject = resolved
            if (!initialProject.isNullOrBlank() && resolved != null) {
                HubProjectScopeStore.saveScope(store, resolved, rawHub.coordinators)
            }
        }
    }

    LaunchedEffect(visible, selectedProject, availableProjectKeys, rawHub.loading, rawHub.lastSyncedMs) {
        val current = selectedProject ?: return@LaunchedEffect
        if (visible && !rawHub.loading && rawHub.lastSyncedMs > 0L &&
            availableProjectKeys.isNotEmpty() && current !in availableProjectKeys
        ) {
            selectedProject = null
        }
    }

    val onSelectProject: (String?) -> Unit = { nextKey ->
        val canonical = HubProjectScopeStore.resolveCanonicalKey(nextKey, rawHub.coordinators)
        selectedProject = canonical
        HubProjectScopeStore.saveScope(store, canonical, rawHub.coordinators)
    }
    val onRecordProjectOperation: (String) -> Unit = { rawProject ->
        val canonical = HubProjectScopeStore.resolveCanonicalKey(rawProject, rawHub.coordinators)
        if (canonical != null) {
            HubProjectScopeStore.saveScope(store, canonical, rawHub.coordinators)
            if (selectedProject != null && selectedProject != canonical) {
                selectedProject = canonical
            }
        }
    }

    val filteredHub = remember(rawHub, rawState.projects, selectedProject) {
        HubProjectScopeStore.filterHubForScope(rawHub, selectedProject, rawState.projects)
    }
    val state = rememberHubSheetState(rawState, filteredHub)
    val hub = state.projectHub
    val summary = remember(hub) { hub.summary() }
    val effectiveMissions = remember(hub) { hub.effectiveMissions() }
    val night = state.nightMode
    val palette = state.themePalette
    val theme = rememberUiSkinTokens(night, palette)
    val skinTokens = theme
    val inkMain = skinTokens.colors.inkPrimary
    val accent = skinTokens.colors.accent
    val host = rememberHubHostSession(
        inWindowKeepAlive = inWindowKeepAlive, visible = visible, openNonce = openNonce, hubKey = hubKey,
        retainedVisits = retainedVisits, visitStore = visitStore, state = state,
        store = store, initialTab = initialTab,
        initialProject = initialProject, selectedProject = selectedProject,
        projectOptions = projectOptions, totalOpenIssues = totalOpenIssues,
        onSelectProject = onSelectProject, onRecordProjectOperation = onRecordProjectOperation,
        actions = actions
    )
    val activeMissionMembers = summary.attentionMembers + summary.workingMembers + summary.standbyMembers

    if (actions.onAutoRefresh != null) {
        LaunchedEffect(visible, openNonce) {
            if (!visible) return@LaunchedEffect
            delay(320L)
            actions.onAutoRefresh.invoke()
        }
    }

    val sheetContent: @Composable ColumnScope.() -> Unit = {
        HubSheetFrame {
            HubTopBar(
                host = host, hub = hub, summary = summary, activeMissionMembers = activeMissionMembers,
                night = night, palette = palette, theme = theme, actions = actions
            )
            HubPageContent(
                host = host, pages = pages, state = state, effectiveMissions = effectiveMissions,
                summary = summary, store = store, theme = theme,
                actions = actions,
                resolveOverview = {
                    remember(selectedProject, hub.issues, hub.ideas, hub.batches) {
                        overviewCache.resolve(selectedProject, hub)
                    }
                }
            )
        }
    }

    if (inWindowKeepAlive) {
        BackHandler(enabled = visible) {
            if (host.canInterceptBack) host.onSystemBackPress() else actions.onDismiss()
        }
        ProjectHubInWindowSheetContainer(
            visible = visible, skinTokens = skinTokens, night = night, palette = palette,
            inkMain = inkMain, accent = accent, onDismiss = actions.onDismiss,
            onExitFinished = onKeepAliveExitFinished, content = sheetContent
        )
    } else {
        AdaptiveThemeBottomSheet(
            onDismissRequest = actions.onDismiss, night = night, palette = palette, cornerRadius = 30.dp,
            interceptBackPress = host.canInterceptBack, onBackPress = host.onSystemBackPress,
            content = sheetContent
        )
    }

    ProjectHubModalOverlays(
        state = state, effectiveMissions = effectiveMissions, store = store, accent = accent,
        modals = host.modals, actions = actions,
        selectedProject = host.selectedProject,
        projectOptions = host.projectOptions,
        onRecordProjectOperation = host.onRecordProjectOperation,
        onRequestSettle = host.requestSettle, onRequestHalt = host.requestHalt
    )
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ProjectHubInWindowSheetContainer(
    visible: Boolean,
    skinTokens: UiSkinTokens,
    night: Boolean,
    palette: String,
    inkMain: Color,
    accent: Color,
    onDismiss: () -> Unit,
    onExitFinished: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val reduceMotion = LocalReduceMotion.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestOnExitFinished by rememberUpdatedState(onExitFinished)
    val entryFraction = 0.18f
    val hiddenFraction = remember { Animatable(if (reduceMotion) 0f else entryFraction) }
    var entering by remember { mutableStateOf(visible && !reduceMotion) }
    var sheetHeightPx by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(visible) {
        if (visible) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
            if (reduceMotion) hiddenFraction.snapTo(0f) else hiddenFraction.animateTo(0f, panelEntryAnimation)
            entering = false
        } else {
            entering = false
            hiddenFraction.animateTo(1f, tween(if (reduceMotion) 70 else 190, easing = FastOutSlowInEasing))
            latestOnExitFinished()
        }
    }

    val dragController = rememberHubSheetDragController(
        visible = visible, scope = scope, hiddenFraction = hiddenFraction,
        readSheetHeightPx = { sheetHeightPx }, onDismiss = { latestOnDismiss() }
    )
    val sheetNestedScroll: NestedScrollConnection = dragController.nestedScroll
    val maxScrimAlpha = if (skinTokens.capabilities.floatingChrome) (if (night) 0.56f else 0.30f) else (if (night) 0.54f else 0.28f)
    val scrimColor = skinTokens.colors.scrimColor

    Box(
        modifier = Modifier.fillMaxSize().then(
            if (!visible) Modifier.focusProperties { canFocus = false }.semantics { invisibleToUser() } else Modifier
        )
    ) {
        Box(
            modifier = Modifier.fillMaxSize()
                .graphicsLayer {
                    val hidden = hiddenFraction.value
                    val tint = if (entering) enteringPanelTint(1f - hidden / entryFraction) else 1f
                    alpha = maxScrimAlpha * (1f - hidden).coerceIn(0f, 1f) * tint
                }
                .background(scrimColor)
                .then(
                    if (visible) Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { latestOnDismiss() }
                    ) else Modifier
                )
        )
        Box(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().statusBarsPadding().padding(top = 12.dp)
                .then(if (visible) Modifier.imePadding() else Modifier)
                .nestedScroll(sheetNestedScroll)
                .onSizeChanged { sheetHeightPx = it.height.toFloat() }
                .graphicsLayer {
                    val hidden = hiddenFraction.value.coerceIn(0f, 1f)
                    translationY = size.height * hidden
                    alpha = if (entering) enteringPanelContentAlpha(1f - hidden / entryFraction) else 1f
                }
                .then(
                    if (visible) Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    ) else Modifier
                )
        ) {
            ProjectHubSheetSurface(
                visible = visible, paper = !skinTokens.capabilities.floatingChrome, night = night, palette = palette,
                paperPageColor = skinTokens.colors.canvasBg,
                inkMain = inkMain, accent = accent, dragController = dragController, content = content
            )
        }
    }
}

@Composable
private fun HubSheetFrame(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().fillMaxHeight(0.90f).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) { content() }
}

@Composable
internal fun HubHeaderCtaPill(
    label: String,
    hasDraft: Boolean,
    height: Dp,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    night: Boolean,
    ctaColor: Color,
    ctaShape: Shape,
    onClick: () -> Unit
) {
    val skinTokens = LocalUiSkinTokens.current
    val solidSeal = !skinTokens.capabilities.floatingChrome
    val bg = if (solidSeal) ctaColor else ctaColor.copy(alpha = if (night) 0.22f else 0.12f)
    val borderColor = if (solidSeal) ctaColor else ctaColor.copy(alpha = if (night) 0.44f else 0.30f)
    val contentColor = if (solidSeal) skinTokens.colors.onAccent else ctaColor
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(height)
            .clip(ctaShape)
            .background(bg)
            .border(0.8.dp, borderColor, ctaShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (hasDraft) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(skinTokens.colors.warn))
            } else {
                Icon(Icons.Rounded.Add, contentDescription = null, tint = contentColor, modifier = Modifier.size(13.5.dp))
            }
            Text(label, fontSize = 11.5.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold, color = contentColor, maxLines = 1)
        }
    }
}
