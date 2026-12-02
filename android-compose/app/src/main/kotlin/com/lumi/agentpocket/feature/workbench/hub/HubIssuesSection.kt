package com.lumi.agentpocket

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.lumi.agentpocket.R

@Composable
internal fun IssuesAndBatchesTab(
    issues: List<BacklogModels.IssueItem>,
    batches: List<BacklogModels.BatchTrainItem>,
    filter: String,
    onFilterChange: (String) -> Unit,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    issueCard: @Composable (BacklogModels.IssueItem, HubGroupPosition) -> Unit
) {
    var sortModeKey by rememberSaveable { mutableStateOf(HubIssueSortMode.RECENT.name) }
    val sortMode = HubIssueSortMode.fromKey(sortModeKey)
    val visible = remember(issues, filter, sortMode) {
        BacklogModels.hubIssues(issues, filter, sortMode).filterNot { BacklogModels.issueStageStep(it).first == 0 }
    }
    val shelved = remember(issues, sortMode) {
        BacklogModels.filterAndSortIssues(
            issues.filter { BacklogModels.issueStageStep(it).first == 0 },
            "all",
            sortMode
        )
    }
    var showShelved by rememberSaveable { mutableStateOf(false) }
    val activeBatches = remember(batches) { batches.filter { it.isActive() } }
    val filters = listOf(
        "active" to stringResource(R.string.hub_issues_filter_active),
        BacklogModels.PENDING_ACCEPTANCE to stringResource(R.string.hub_status_pending_acceptance),
        "closed" to stringResource(R.string.hub_issues_filter_closed),
        "all" to stringResource(R.string.common_all)
    )
    val counts = remember(issues) {
        mapOf(
            "active" to issues.count { it.isActiveWork() },
            BacklogModels.PENDING_ACCEPTANCE to issues.count { it.isPendingAcceptance() },
            "closed" to issues.count { BacklogModels.issueStageStep(it).first == 4 },
            "all" to issues.size
        )
    }
    val emptyLabel = stringResource(R.string.hub_issues_empty)
    val shelvedHeading = stringResource(R.string.hub_status_shelved)
    val listState = rememberLazyListState()
    val palette = LocalThemePalette.current
    val hasActiveBatchesRow = activeBatches.isNotEmpty() && filter != BacklogModels.PENDING_ACCEPTANCE
    val issuesHeaderLabel = stringResource(R.string.hub_issues_filter_active)
    val fastScrollPreviews = remember(visible, shelved, showShelved, hasActiveBatchesRow, filter, issuesHeaderLabel, shelvedHeading) {
        buildList<FastScrollPreview> {
            add(FastScrollPreview("1", issuesHeaderLabel))
            if (hasActiveBatchesRow) {
                add(FastScrollPreview("•", activeBatches.first().title))
            }
            if (visible.isEmpty()) {
                add(FastScrollPreview("0", emptyLabel))
            } else {
                visible.forEach { item ->
                    add(FastScrollPreview(item.id, item.title))
                }
            }
            if (shelved.isNotEmpty() && filter != "closed" && filter != BacklogModels.PENDING_ACCEPTANCE) {
                add(FastScrollPreview("${shelved.size}", shelvedHeading))
                if (showShelved) {
                    shelved.forEach { item ->
                        add(FastScrollPreview(item.id, item.title))
                    }
                }
            }
        }
    }
    val showRail by remember(listState, fastScrollPreviews.size) {
        derivedStateOf { listState.showOverflowFastScroller(fastScrollPreviews.size, minItems = 3) }
    }
    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 2.dp, end = if (showRail) 12.dp else 0.dp, bottom = 28.dp)
    ) {
        item("filters") {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                HubFilterRow(filters, filter, onFilterChange, night, theme.inkMain, theme.accent, theme.edge, counts)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HubIssueSortTogglePill(
                        sortMode = sortMode,
                        night = night,
                        theme = theme,
                        onToggle = { sortModeKey = sortMode.toggled().name }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (activeBatches.isNotEmpty() && filter != BacklogModels.PENDING_ACCEPTANCE) {
            item("active_batches") {
                HubGroupCard(night = night, theme = theme) {
                    activeBatches.forEachIndexed { idx, batch ->
                        if (idx > 0) HubInsetDivider(night, theme, startInset = 14.dp)
                        key("batch:${batch.id}") { BatchProgressRow(batch, theme, night) }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
        if (visible.isEmpty()) {
            item("empty") {
                HubGroupCard(night = night, theme = theme) {
                    OverviewEmptyRow(emptyLabel, theme)
                }
            }
        } else {
            itemsIndexed(visible, key = { _, it -> "issue:${it.id}" }) { index, item ->
                issueCard(item, hubPositionFor(index, visible.size))
            }
        }
        if (shelved.isNotEmpty() && filter != "closed" && filter != BacklogModels.PENDING_ACCEPTANCE) {
            item("shelved") {
                Spacer(Modifier.height(14.dp))
                HubGroupHeading(shelvedHeading, shelved.size, showShelved, theme) { showShelved = !showShelved }
                if (showShelved) Spacer(Modifier.height(6.dp))
            }
            if (showShelved) {
                itemsIndexed(shelved, key = { _, it -> "issue:${it.id}" }) { index, item ->
                    issueCard(item, hubPositionFor(index, shelved.size))
                }
            }
        }
    }
    if (showRail && fastScrollPreviews.isNotEmpty()) {
        ListFastScroller(
            rowCount = fastScrollPreviews.size,
            description = stringResource(
                R.string.common_fast_scroll_named,
                stringResource(R.string.hub_page_issues)
            ),
            previewAt = { idx -> fastScrollPreviews.getOrNull(idx) },
            listState = listState,
            hasHeaderRow = false,
            paper = theme.paper,
            night = night,
            palette = palette,
            ink = theme.inkMain,
            secondary = theme.inkSub,
            accent = theme.accent,
            modifier = Modifier.fillMaxSize()
        )
    }
    }
}

@Composable
private fun HubIssueSortTogglePill(
    sortMode: HubIssueSortMode,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    onToggle: () -> Unit
) {
    val active = sortMode == HubIssueSortMode.NUMBER_DESC
    val shape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val bg = when {
        active -> theme.accent.copy(alpha = if (night) (if (theme.paper) 0.20f else 0.22f) else (if (theme.paper) 0.11f else 0.13f))
        theme.paper -> JournalPaper.card(night)
        night -> Color.White.copy(alpha = 0.045f)
        else -> Color.White.copy(alpha = 0.42f)
    }
    val borderColor = when {
        active -> theme.accent.copy(alpha = if (theme.paper) 0.68f else if (night) 0.50f else 0.36f)
        theme.paper -> JournalPaper.rule(night)
        night -> Color.White.copy(alpha = 0.10f)
        else -> theme.inkMain.copy(alpha = 0.08f)
    }
    val fgColor = if (active) theme.accent else if (theme.paper) JournalPaper.inkMuted(night) else theme.inkSub
    val sortLabel = when (sortMode) {
        HubIssueSortMode.RECENT -> stringResource(R.string.hub_sort_recent_short)
        HubIssueSortMode.NUMBER_DESC -> stringResource(R.string.hub_sort_number_short)
    }
    val desc = when (sortMode) {
        HubIssueSortMode.RECENT -> stringResource(R.string.hub_sort_cd_recent)
        HubIssueSortMode.NUMBER_DESC -> stringResource(R.string.hub_sort_cd_number)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .heightIn(min = 26.dp)
            .clip(shape)
            .background(bg)
            .border(if (theme.paper && active) 0.9.dp else 0.75.dp, borderColor, shape)
            .semantics {
                contentDescription = desc
                stateDescription = sortLabel
            }
            .clickable(onClick = onToggle)
            .padding(horizontal = 8.5.dp, vertical = 4.dp)
    ) {
        HubSortBarsIcon(tint = fgColor)
        Text(
            text = sortLabel,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontFamily = if (active) FontFamily.Monospace else FontFamily.Default,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = fgColor,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun HubSortBarsIcon(tint: Color) {
    Canvas(modifier = Modifier.size(11.dp)) {
        val stroke = 1.35.dp.toPx()
        val w = size.width
        val h = size.height
        val y1 = h * 0.22f
        val y2 = h * 0.50f
        val y3 = h * 0.78f
        drawLine(tint, Offset(w * 0.08f, y1), Offset(w * 0.92f, y1), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.08f, y2), Offset(w * 0.68f, y2), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.08f, y3), Offset(w * 0.42f, y3), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
internal fun IssueCard(
    issue: BacklogModels.IssueItem,
    sessions: List<PocketModels.SessionItem>,
    store: PocketStore,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    onPreview: (SharedAttachment) -> Unit,
    onJump: (String) -> Unit,
    onUpdateStatus: (String, String) -> Unit = { _, _ -> },
    onEdit: (BacklogModels.IssueItem) -> Unit = {},
    onDiscuss: (BacklogModels.IssueItem) -> Unit = {},
    workingRow: Boolean = false,
    writable: Boolean = true,
    position: HubGroupPosition = HubGroupPosition.IN_CONTAINER
) {
    val owner = remember(issue, sessions) { BacklogModels.resolveIssueAssignee(issue, sessions) }
    val refs = remember(issue) { issue.attachmentRefs() }
    val cleanDesc = remember(issue.description) { BacklogModels.stripAttachmentSection(issue.description) }
    val actionPlan = remember(issue, owner) { HubCardActionPolicy.resolveIssueActions(issue, owner) }
    val factState = actionPlan.factState ?: HubIssueFactState.UNASSIGNED
    val acceptance = actionPlan.acceptance
    val syncPendingLabel = if (issue.localPending) stringResource(R.string.hub_status_sync_pending) else null
    val metaLabels = remember(issue, syncPendingLabel) {
        listOfNotNull(
            issue.shortSeverityLabel(),
            issue.module,
            issue.batchId,
            issue.fixedCommit?.take(8),
            syncPendingLabel
        )
    }
    val hasDetails = cleanDesc.isNotBlank() || refs.isNotEmpty() || !issue.evidenceRef.isNullOrBlank() || metaLabels.isNotEmpty()
    val isP0 = issue.severityRank() == 0 && issue.isActiveWork()
    val liveColor = if (theme.paper) JournalPaper.pine(night) else DreamColors.Live
    val dangerColor = if (theme.paper) JournalPaper.margin(night) else DreamColors.Danger
    val warnColor = if (theme.paper) JournalPaper.warn(night) else DreamColors.Warn

    val dot = when {
        acceptance != null -> hubAcceptanceInk(night)
        workingRow || factState == HubIssueFactState.ADVANCING -> liveColor
        isP0 -> dangerColor
        issue.severityRank() == 1 && issue.isActiveWork() -> warnColor
        factState == HubIssueFactState.COMPLETED -> liveColor.copy(alpha = 0.78f)
        else -> theme.inkSub.copy(alpha = 0.52f)
    }
    val statusColor = when {
        acceptance != null -> hubAcceptanceInk(night)
        factState == HubIssueFactState.ADVANCING -> liveColor
        isP0 -> dangerColor
        factState == HubIssueFactState.COMPLETED -> liveColor.copy(alpha = if (night) 0.90f else 0.85f)
        else -> theme.inkSub
    }
    val statusAccented = acceptance != null || factState == HubIssueFactState.ADVANCING || factState == HubIssueFactState.COMPLETED || isP0

    val badgeOnClick: (() -> Unit)? = when {
        !actionPlan.badgeAction.directJumpSessionId.isNullOrBlank() -> {
            { onJump(actionPlan.badgeAction.directJumpSessionId) }
        }
        actionPlan.badgeAction.directHandoff -> {
            { onDiscuss(issue) }
        }
        else -> null
    }
    val badgeLabel = actionPlan.localizedBadgeLabel()
    val primaryLabel = actionPlan.primary.localizedLabel()
    val badgeMenuItems = actionPlan.badgeAction.menu.map { spec ->
        val tint = when {
            spec.accented -> theme.accent
            spec.liveTone -> liveColor
            spec.muted -> theme.inkSub
            else -> null
        }
        HubOverflowMenuItem(
            label = spec.localizedLabel(),
            tint = tint,
            bold = spec.accented || spec.liveTone
        ) {
            when (spec.kind) {
                HubCardMenuKind.EDIT -> onEdit(issue)
                HubCardMenuKind.HANDOFF_COORDINATOR -> onDiscuss(issue)
                HubCardMenuKind.JUMP_ASSIGNEE_SESSION,
                HubCardMenuKind.JUMP_COORDINATOR_SESSION -> spec.sessionId?.let(onJump)
                HubCardMenuKind.STATUS_SHELVE,
                HubCardMenuKind.STATUS_RESOLVE,
                HubCardMenuKind.STATUS_REOPEN -> spec.nextStatus?.let { onUpdateStatus(issue.id, it) }
                else -> Unit
            }
        }
    }
    val overflowItems = actionPlan.overflow.map { spec ->
        val tint = when {
            spec.accented -> theme.accent
            spec.liveTone -> liveColor
            spec.muted -> theme.inkSub
            else -> null
        }
        HubOverflowMenuItem(
            label = spec.localizedLabel(),
            tint = tint,
            bold = spec.accented || spec.liveTone
        ) {
            when (spec.kind) {
                HubCardMenuKind.EDIT -> onEdit(issue)
                HubCardMenuKind.HANDOFF_COORDINATOR -> onDiscuss(issue)
                HubCardMenuKind.JUMP_ASSIGNEE_SESSION,
                HubCardMenuKind.JUMP_COORDINATOR_SESSION -> spec.sessionId?.let(onJump)
                HubCardMenuKind.STATUS_SHELVE,
                HubCardMenuKind.STATUS_RESOLVE,
                HubCardMenuKind.STATUS_REOPEN -> spec.nextStatus?.let { onUpdateStatus(issue.id, it) }
                else -> Unit
            }
        }
    }

    HubDetailCard(
        id = issue.id,
        title = issue.title,
        status = badgeLabel,
        dot = dot,
        theme = theme,
        night = night,
        statusColor = statusColor,
        statusAccented = statusAccented,
        statusOnClick = badgeOnClick.takeIf { writable },
        statusMenuItems = if (writable) badgeMenuItems else emptyList(),
        position = position,
        hasDetails = hasDetails,
        onQuickEdit = if (writable) ({ onEdit(issue) }) else null,
        subtitle = {
            val time = PocketModels.shortTime(BacklogIssueParser.effectiveIssueTimeRaw(issue)).substringAfterLast(' ')
            Text(
                text = listOf(issue.id, time).filter { it.isNotBlank() }.joinToString(" · "),
                maxLines = 1,
                softWrap = false,
                color = theme.inkSub,
                lineHeight = 15.sp,
                fontSize = 11.sp
            )
        },
        acceptanceActions = acceptance?.takeIf { writable }?.let { review ->
            { HubAcceptanceActions(review, theme, night) { onUpdateStatus(issue.id, it) } }
        },
        actions = {
            if (writable && acceptance == null) {
                val primaryColor = when (actionPlan.primary.kind) {
                    HubCardPrimaryKind.JUMP_SESSION -> liveColor
                    HubCardPrimaryKind.HANDOFF_COORDINATOR,
                    HubCardPrimaryKind.UPDATE_STATUS -> theme.accent
                }
                HubActionChip(primaryLabel, primaryColor, night, primary = true) {
                    when (actionPlan.primary.kind) {
                        HubCardPrimaryKind.JUMP_SESSION -> actionPlan.primary.sessionId?.let(onJump)
                        HubCardPrimaryKind.HANDOFF_COORDINATOR -> onDiscuss(issue)
                        HubCardPrimaryKind.UPDATE_STATUS -> actionPlan.primary.nextStatus?.let { onUpdateStatus(issue.id, it) }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            if (writable) HubCardOverflowMenuButton(overflowItems, night, theme)
        }
    ) {
        HubBody(cleanDesc, theme)
        if (refs.isNotEmpty()) HubAttachmentStrip(refs, store, night, theme.inkSub, theme.accent, theme.edge, onPreview)
        else issue.evidenceRef?.let { HubBody(it, theme) }
        HubMetadata(metaLabels, theme, night)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickCaptureIssueSheet(
    draft: BacklogModels.IssueDraft,
    localProjects: List<Pair<String, String>>? = null,
    initialProject: String? = null,
    store: PocketStore,
    night: Boolean,
    palette: String,
    onUpdateDraft: (BacklogModels.IssueDraft) -> Unit,
    onClearDraft: () -> Unit,
    onAttachmentUploaded: (PendingAttachmentItem) -> Unit,
    onUploadAttachment: (Uri, Boolean, (Int) -> Unit, (PendingAttachmentItem?, String?) -> Unit) -> Unit,
    onPreviewAttachment: (SharedAttachment) -> Unit = {},
    onSubmit: (project: String, title: String, desc: String, severity: String, module: String, evidenceRef: String?, notifyCoordinator: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val dangerColor = if (theme.paper) JournalPaper.margin(night) else DreamColors.Danger
    val warnColor = if (theme.paper) JournalPaper.warn(night) else DreamColors.Warn

    // Keep text fields strictly in synchronous local Compose state to prevent
    // async StateFlow recomposition races from jumping Chinese IME cursors (ISS-033).
    var project by remember { mutableStateOf(initialProject?.takeIf { localProjects != null && !draft.hasContent() && draft.project == "local" } ?: draft.project) }
    var title by remember { mutableStateOf(draft.title) }
    var desc by remember { mutableStateOf(draft.description) }
    var module by remember { mutableStateOf(draft.module) }
    var severity by remember { mutableStateOf(draft.severity) }
    var notifyCoordinator by remember { mutableStateOf(draft.notifyCoordinator) }
    var showCustomModuleDialog by remember { mutableStateOf(false) }
    val readyAttachments = draft.attachments
    var inFlightUploads by remember { mutableStateOf<List<IssueUploadSlot>>(emptyList()) }

    fun syncDraft(
        nextProject: String = project,
        nextTitle: String = title,
        nextDesc: String = desc,
        nextSeverity: String = severity,
        nextModule: String = module,
        nextAttachments: List<BacklogModels.IssueDraftAttachment> = readyAttachments,
        nextNotifyCoordinator: Boolean = notifyCoordinator
    ) {
        onUpdateDraft(
            BacklogModels.IssueDraft(
                project = nextProject,
                title = nextTitle,
                description = nextDesc,
                severity = nextSeverity,
                module = nextModule,
                attachments = nextAttachments,
                notifyCoordinator = nextNotifyCoordinator
            )
        )
    }

    val ctx = LocalContext.current
    fun enqueueUpload(uri: Uri, preferImage: Boolean) {
        val slotId = java.util.UUID.randomUUID().toString()
        inFlightUploads = inFlightUploads + IssueUploadSlot(
            slotId = slotId,
            name = ctx.getString(if (preferImage) R.string.hub_uploading_image else R.string.hub_uploading_file),
            uploading = true,
            progress = 5
        )
        onUploadAttachment(
            uri,
            preferImage,
            { pct ->
                inFlightUploads = inFlightUploads.map { s ->
                    if (s.slotId == slotId) s.copy(progress = pct) else s
                }
            },
            complete@{ uploaded, err ->
                if (inFlightUploads.none { it.slotId == slotId }) return@complete
                if (uploaded != null) {
                    onAttachmentUploaded(uploaded)
                    inFlightUploads = inFlightUploads.filterNot { it.slotId == slotId }
                } else {
                    inFlightUploads = inFlightUploads.map { s ->
                        if (s.slotId == slotId) s.copy(uploading = false, error = err ?: ctx.getString(R.string.hub_upload_failed)) else s
                    }
                }
            }
        )
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) enqueueUpload(uri, true)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) enqueueUpload(uri, false)
    }

    val anyUploading = inFlightUploads.any { it.uploading }
    val hasDraftContent = title.isNotBlank() || desc.isNotBlank() || module.isNotBlank() || readyAttachments.isNotEmpty()

    val severityOptions = listOf(
        HubMetaMenuOption("p0", stringResource(R.string.hub_severity_p0), selected = severity == "p0", tint = dangerColor),
        HubMetaMenuOption("p1", stringResource(R.string.hub_severity_p1), selected = severity == "p1", tint = warnColor),
        HubMetaMenuOption("p2", stringResource(R.string.hub_severity_p2), selected = severity == "p2", tint = theme.accent)
    )
    val severityPillLabel = when (severity) {
        "p0" -> "P0"
        "p2" -> "P2"
        else -> "P1"
    }
    val severityPillColor = when (severity) {
        "p0" -> dangerColor
        "p2" -> theme.accent
        else -> warnColor
    }
    val projectChoices = localProjects ?: listOf(
        "agent-pocket" to "AgentPocket",
        "AIProjectManager" to "APM",
        "demo-project" to "Demo Project"
    )
    val projectPillLabel = projectChoices.firstOrNull { it.first.equals(project, ignoreCase = true) }?.second
        ?: ProjectCoordinatorStore.projectDisplayName(project)
    val modulePresets = listOf("android/ui", "android/chat", "gateway/codex", "gateway/antigravity", "relay", "apm")
    val clearModuleLabel = stringResource(R.string.hub_module_clear)
    val moduleMenuOptions = buildList {
        if (module.isNotBlank()) {
            add(HubMetaMenuOption("", clearModuleLabel, selected = false, tint = theme.inkSub))
        }
        modulePresets.forEach { preset ->
            add(HubMetaMenuOption(preset, preset, selected = module.equals(preset, ignoreCase = true), monospace = true))
        }
    }

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        cornerRadius = 28.dp
    ) {
        HubEditorForm(
            theme = theme,
            night = night,
            title = title,
            onTitleChange = {
                title = it
                syncDraft(nextTitle = it)
            },
            titlePlaceholder = stringResource(R.string.hub_issue_title_placeholder),
            body = desc,
            onBodyChange = {
                desc = it
                syncDraft(nextDesc = it)
            },
            bodyPlaceholder = stringResource(R.string.hub_issue_desc_placeholder),
            header = {
                HubComposerHeader(
                    title = stringResource(R.string.hub_issue_new_title),
                    theme = theme,
                    night = night,
                    badgeText = if (hasDraftContent) stringResource(R.string.hub_cta_draft) else null,
                    showClear = hasDraftContent && !anyUploading,
                    onClear = {
                        inFlightUploads = emptyList()
                        project = localProjects?.firstOrNull()?.first ?: "agent-pocket"
                        title = ""
                        desc = ""
                        module = ""
                        severity = "p1"
                        notifyCoordinator = false
                        onClearDraft()
                    },
                    onDismiss = onDismiss
                )
            },
            attachments = {
                HubInlineAttachmentBar(
                    readyAttachments = readyAttachments,
                    inFlightUploads = inFlightUploads,
                    store = store,
                    night = night,
                    theme = theme,
                    onPickImage = { imagePicker.launch(arrayOf("image/*")) },
                    onPickFile = { filePicker.launch(arrayOf("*/*")) },
                    onRemoveReady = { removeId ->
                        syncDraft(nextAttachments = readyAttachments.filterNot { it.serverId == removeId })
                    },
                    onDismissSlot = { slotId ->
                        inFlightUploads = inFlightUploads.filterNot { it.slotId == slotId }
                    },
                    onPreviewAttachment = onPreviewAttachment
                )
            },
            attributes = {
                HubComposerMetaBar {
                    HubComposerMetaDropdownPill(
                        label = severityPillLabel,
                        theme = theme,
                        night = night,
                        palette = palette,
                        accentColor = severityPillColor,
                        active = true,
                        options = severityOptions,
                        onSelect = { nextKey ->
                            severity = nextKey
                            syncDraft(nextSeverity = nextKey)
                        }
                    )
                    HubComposerMetaDropdownPill(
                        label = projectPillLabel,
                        theme = theme,
                        night = night,
                        palette = palette,
                        accentColor = theme.accent,
                        active = true,
                        options = projectChoices.map { (key, lbl) ->
                            HubMetaMenuOption(key, lbl, selected = project.equals(key, ignoreCase = true))
                        },
                        onSelect = { nextKey ->
                            project = nextKey
                            syncDraft(nextProject = nextKey)
                        }
                    )
                    HubComposerMetaDropdownPill(
                        label = module.ifBlank { stringResource(R.string.hub_module_label) },
                        theme = theme,
                        night = night,
                        palette = palette,
                        accentColor = theme.accent,
                        active = module.isNotBlank(),
                        monospace = module.isNotBlank(),
                        options = moduleMenuOptions,
                        extraActionLabel = stringResource(R.string.hub_module_custom_action),
                        onExtraAction = { showCustomModuleDialog = true },
                        onSelect = { nextMod ->
                            module = nextMod
                            syncDraft(nextModule = nextMod)
                        }
                    )
                    HubComposerMetaTogglePill(
                        label = stringResource(R.string.hub_issue_notify_coord),
                        checked = notifyCoordinator,
                        theme = theme,
                        night = night,
                        accentColor = theme.accent,
                        onToggle = {
                            val next = !notifyCoordinator
                            notifyCoordinator = next
                            syncDraft(nextNotifyCoordinator = next)
                        }
                    )
                }
            },
            actions = {
                HubComposerActionBar(
                    secondaryLabel = stringResource(if (hasDraftContent) R.string.hub_save_draft else R.string.common_cancel),
                    primaryLabel = when {
                        anyUploading -> stringResource(R.string.hub_uploading_attachments)
                        readyAttachments.isNotEmpty() -> stringResource(R.string.hub_issue_submit_with_att, readyAttachments.size)
                        else -> stringResource(R.string.hub_issue_submit)
                    },
                    primaryEnabled = title.trim().isNotEmpty() && !anyUploading,
                    night = night,
                    theme = theme,
                    onSecondary = onDismiss,
                    onPrimary = {
                        val evidenceRef = readyAttachments.map { it.serverId }.filter { it.isNotBlank() }.joinToString(",").ifBlank { null }
                        val finalDesc = BacklogModels.appendAttachmentsToText(desc, readyAttachments)
                        onSubmit(project, title, finalDesc, severity, module, evidenceRef, notifyCoordinator)
                    }
                )
            }
        )
    }

    if (showCustomModuleDialog) {
        HubComposerCustomInputDialog(
            title = stringResource(R.string.hub_module_custom_title),
            placeholder = stringResource(R.string.hub_module_custom_placeholder),
            initialValue = module,
            theme = theme,
            night = night,
            monospace = true,
            onConfirm = { custom ->
                module = custom
                syncDraft(nextModule = custom)
                showCustomModuleDialog = false
            },
            onDismiss = { showCustomModuleDialog = false }
        )
    }
}
