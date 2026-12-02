package com.lumi.agentpocket

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import java.util.Locale

@Composable
internal fun IdeaCard(
    idea: BacklogModels.IdeaItem,
    store: PocketStore,
    pending: Boolean,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    onPreview: (SharedAttachment) -> Unit,
    onUpdateStatus: (String, String) -> Unit,
    onEdit: (BacklogModels.IdeaItem) -> Unit,
    onDiscuss: (BacklogModels.IdeaItem) -> Unit,
    onPromote: (BacklogModels.IdeaItem) -> Unit,
    position: HubGroupPosition = HubGroupPosition.IN_CONTAINER,
    detail: HubIdeaDetailSpec? = null,
    writable: Boolean = true,
    expanded: Boolean? = null,
    onExpandedChange: (Boolean) -> Unit = {}
) {
    val stage = BacklogModels.ideaSimpleStage(idea)
    val refs = remember(idea.notes) { idea.attachmentRefs() }
    val body = remember(idea.notes) { idea.cleanNotes() }
    val previewSummary = remember(body, refs.size) {
        BacklogModels.cleanIdeaPreviewSummary(body, refs.size)
    }
    val fallbackMeta = remember(idea.id, idea.tags) {
        val tag = idea.tags.firstOrNull { it.isNotBlank() }?.let { "#$it" }
        listOfNotNull(idea.id.takeIf { it.isNotBlank() }, tag).joinToString(" · ")
    }
    val subtitleLeft = previewSummary.ifBlank { fallbackMeta }
    val promotedText = idea.promotedTo?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.hub_idea_promoted_fmt, it) }
    val syncPendingText = if (pending || idea.localPending) stringResource(R.string.hub_status_sync_pending) else null
    val metaLabels = remember(idea.tags, promotedText, syncPendingText) {
        idea.tags.filter { it.isNotBlank() }.map { "#$it" } +
            listOfNotNull(promotedText, syncPendingText)
    }
    val hasDetails = body.isNotBlank() || refs.isNotEmpty() || metaLabels.isNotEmpty()
    val liveColor = if (theme.paper) JournalPaper.pine(night) else DreamColors.Live
    val actionPlan = remember(idea) { HubCardActionPolicy.resolveIdeaActions(idea) }
    val acceptance = actionPlan.acceptance
    val dot = when {
        acceptance != null -> hubAcceptanceInk(night)
        stage == BacklogModels.IdeaStage.Advancing -> theme.accent
        stage == BacklogModels.IdeaStage.Delivered -> liveColor
        else -> theme.inkSub.copy(alpha = 0.52f)
    }
    val statusColor = when {
        acceptance != null -> hubAcceptanceInk(night)
        stage == BacklogModels.IdeaStage.Advancing -> theme.accent
        stage == BacklogModels.IdeaStage.Delivered -> liveColor.copy(alpha = if (night) 0.90f else 0.85f)
        else -> theme.inkSub
    }
    val statusAccented = acceptance != null || stage == BacklogModels.IdeaStage.Advancing || stage == BacklogModels.IdeaStage.Delivered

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
                HubCardMenuKind.EDIT -> onEdit(idea)
                HubCardMenuKind.HANDOFF_COORDINATOR -> onDiscuss(idea)
                HubCardMenuKind.IDEA_PROMOTE_TO_ISSUE -> onPromote(idea)
                HubCardMenuKind.IDEA_MARK_SHIPPED,
                HubCardMenuKind.STATUS_SHELVE,
                HubCardMenuKind.STATUS_REOPEN -> spec.nextStatus?.let { onUpdateStatus(idea.id, it) }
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
                HubCardMenuKind.EDIT -> onEdit(idea)
                HubCardMenuKind.HANDOFF_COORDINATOR -> onDiscuss(idea)
                HubCardMenuKind.IDEA_PROMOTE_TO_ISSUE -> onPromote(idea)
                HubCardMenuKind.IDEA_MARK_SHIPPED,
                HubCardMenuKind.STATUS_SHELVE,
                HubCardMenuKind.STATUS_REOPEN -> spec.nextStatus?.let { onUpdateStatus(idea.id, it) }
                else -> Unit
            }
        }
    }

    if (detail != null) {
        val style = detail.style
        val original = idea.originalText.orEmpty().trim()
        if (writable && acceptance != null) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HubStatusBadge(badgeLabel, statusColor, statusAccented, theme, night)
                HubAcceptanceActions(acceptance, theme, night) { onUpdateStatus(idea.id, it) }
            }
        }
        ThemeIdeaDetail(detail.page, style,
            title = { Text(idea.title, color = style.ink, fontSize = style.titleSize, lineHeight = style.titleSize * 1.25f, fontWeight = FontWeight.Bold) },
            body = {
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(style.gap)) {
                        val titleShown = IdeaDetailPart.Title in detail.page.detail
                        if (original.isNotEmpty() && original != body && (original != idea.title || !titleShown)) {
                            Text(original, color = style.ink, fontSize = style.bodySize, lineHeight = style.bodySize * 1.45f)
                        }
                        if (body.isNotBlank() || (!titleShown && original.isEmpty())) {
                            Text(body.ifBlank { idea.title }, color = style.ink,
                                fontSize = style.bodySize, lineHeight = style.bodySize * 1.45f)
                        }
                    }
                }
                if (refs.isNotEmpty()) HubAttachmentStrip(refs, store, night, style.muted, style.accent, style.divider, onPreview)
                HubMetadata(listOf(idea.id) + metaLabels, theme, night)
            },
            actions = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (writable && acceptance == null) {
                        HubStatusBadge(badgeLabel, statusColor, statusAccented, theme, night, menuItems = badgeMenuItems)
                        HubActionChip(primaryLabel, style.accent, night, primary = true) { onDiscuss(idea) }
                    }
                    detail.onCopy?.let { copy -> HubActionChip(stringResource(if (detail.copied) R.string.common_copied else R.string.common_copy), style.accent, night, onClick = copy) }
                    if (writable) HubCardOverflowMenuButton(overflowItems, night, theme)
                }
            }
        )
        return
    }

    HubDetailCard(
        id = idea.id,
        title = idea.title,
        status = badgeLabel,
        dot = dot,
        theme = theme,
        night = night,
        statusColor = statusColor,
        statusAccented = statusAccented,
        statusMenuItems = if (writable) badgeMenuItems else emptyList(),
        position = position,
        hideSubtitleWhenExpanded = previewSummary.isNotBlank(),
        hasDetails = hasDetails,
        onQuickEdit = if (writable) ({ onEdit(idea) }) else null,
        controlledExpanded = expanded,
        onExpandedChange = onExpandedChange,
        subtitle = {
            val time = PocketModels.shortTime(idea.updatedAt.ifBlank { idea.createdAt }).substringAfterLast(' ')
            if (subtitleLeft.isNotEmpty() || time.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = subtitleLeft,
                        modifier = Modifier.weight(1f),
                        lineHeight = 15.sp,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = theme.inkSub
                    )
                    if (time.isNotBlank()) {
                        Text(
                            text = time,
                            lineHeight = 15.sp,
                            fontSize = 11.sp,
                            color = theme.inkSub.copy(alpha = 0.82f),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        },
        acceptanceActions = acceptance?.takeIf { writable }?.let { review ->
            { HubAcceptanceActions(review, theme, night) { onUpdateStatus(idea.id, it) } }
        },
        actions = {
            if (writable && acceptance == null) {
                HubActionChip(primaryLabel, theme.accent, night, primary = true) { onDiscuss(idea) }
            }
            Spacer(Modifier.weight(1f))
            if (writable) HubCardOverflowMenuButton(overflowItems, night, theme)
        }
    ) {
        HubBody(body, theme)
        if (refs.isNotEmpty()) HubAttachmentStrip(refs, store, night, theme.inkSub, theme.accent, theme.edge, onPreview)
        HubMetadata(metaLabels, theme, night)
    }
}

private fun formatTagsPillLabel(rawTags: String, emptyLabel: String): String {
    val list = rawTags.split(',', '，', ' ')
        .map { it.trim().removePrefix("#") }
        .filter { it.isNotEmpty() }
        .distinct()
    return when {
        list.isEmpty() -> emptyLabel
        list.size == 1 -> "#${list.first()}"
        else -> "#${list.first()} +${list.size - 1}"
    }
}

private fun toggleTagInCsv(rawTags: String, tag: String): String {
    val cur = rawTags.split(',', '，')
        .map { it.trim().removePrefix("#") }
        .filter { it.isNotEmpty() }
        .toMutableList()
    if (tag in cur) cur.remove(tag) else cur.add(tag)
    return cur.joinToString(",")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickCaptureIdeaSheet(
    draft: BacklogModels.IdeaDraft,
    localProjects: List<Pair<String, String>>? = null,
    initialProject: String? = null,
    store: PocketStore,
    night: Boolean,
    palette: String,
    onUpdateDraft: (BacklogModels.IdeaDraft) -> Unit,
    onClearDraft: () -> Unit,
    onAttachmentUploaded: (PendingAttachmentItem) -> Unit,
    onUploadAttachment: (Uri, Boolean, (Int) -> Unit, (PendingAttachmentItem?, String?) -> Unit) -> Unit,
    onPreviewAttachment: (SharedAttachment) -> Unit = {},
    onSubmit: (project: String, title: String, notes: String, tags: String) -> Unit,
    onDismiss: () -> Unit
) {
    val theme = rememberAdaptiveSheetTokens(night, palette)

    // Keep text fields strictly in synchronous local Compose state to prevent
    // async StateFlow recomposition races from jumping Chinese IME cursors (ISS-033).
    var project by remember { mutableStateOf(initialProject?.takeIf { localProjects != null && !draft.hasContent() && draft.project == "local" } ?: draft.project) }
    var title by remember { mutableStateOf(draft.title) }
    var notes by remember { mutableStateOf(draft.notes) }
    var tags by remember { mutableStateOf(draft.tags) }
    var showCustomTagsDialog by remember { mutableStateOf(false) }
    val readyAttachments = draft.attachments
    var inFlightUploads by remember { mutableStateOf<List<IssueUploadSlot>>(emptyList()) }
    val anyUploading = inFlightUploads.any { it.uploading }
    val hasDraftContent = title.isNotBlank() || notes.isNotBlank() || tags.isNotBlank() || readyAttachments.isNotEmpty()
    val ctx = LocalContext.current
    val tagPresets = listOf(
        stringResource(R.string.hub_tag_ux),
        stringResource(R.string.hub_tag_visual),
        stringResource(R.string.hub_tag_swarm),
        stringResource(R.string.hub_tag_perf),
        stringResource(R.string.hub_tag_arch),
        stringResource(R.string.hub_tag_multiplatform)
    )
    val projectChoices = localProjects ?: listOf(
        "agent-pocket" to "AgentPocket",
        "demo-project" to "Demo Project"
    )
    val projectPillLabel = projectChoices.firstOrNull { it.first.equals(project, ignoreCase = true) }?.second
        ?: ProjectCoordinatorStore.projectDisplayName(project)

    fun syncDraft(
        nextProject: String = project,
        nextTitle: String = title,
        nextNotes: String = notes,
        nextTags: String = tags,
        nextAttachments: List<BacklogModels.IssueDraftAttachment> = readyAttachments
    ) {
        onUpdateDraft(
            BacklogModels.IdeaDraft(
                project = nextProject,
                title = nextTitle,
                notes = nextNotes,
                tags = nextTags,
                attachments = nextAttachments
            )
        )
    }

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

    val selectedTagSet = remember(tags) {
        tags.split(',', '，', ' ').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.toSet()
    }
    val clearTagsLabel = stringResource(R.string.hub_idea_tags_clear)
    val tagMenuOptions = buildList {
        if (selectedTagSet.isNotEmpty()) {
            add(HubMetaMenuOption("__clear__", clearTagsLabel, selected = false, tint = theme.inkSub))
        }
        tagPresets.forEach { tag ->
            add(HubMetaMenuOption(tag, "#$tag", selected = tag in selectedTagSet))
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
            titlePlaceholder = stringResource(R.string.hub_idea_title_placeholder),
            body = notes,
            onBodyChange = {
                notes = it
                syncDraft(nextNotes = it)
            },
            bodyPlaceholder = stringResource(R.string.hub_idea_notes_placeholder),
            header = {
                HubComposerHeader(
                    title = stringResource(R.string.hub_idea_new_title),
                    theme = theme,
                    night = night,
                    badgeText = if (hasDraftContent) stringResource(R.string.hub_cta_draft) else null,
                    showClear = hasDraftContent && !anyUploading,
                    onClear = {
                        inFlightUploads = emptyList()
                        project = localProjects?.firstOrNull()?.first ?: "agent-pocket"
                        title = ""
                        notes = ""
                        tags = ""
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
                        label = formatTagsPillLabel(tags, stringResource(R.string.hub_idea_tags_label)),
                        theme = theme,
                        night = night,
                        palette = palette,
                        accentColor = theme.accent,
                        active = selectedTagSet.isNotEmpty(),
                        options = tagMenuOptions,
                        extraActionLabel = stringResource(R.string.hub_idea_tags_custom_action),
                        onExtraAction = { showCustomTagsDialog = true },
                        onSelect = { key ->
                            val nextTags = if (key == "__clear__") "" else toggleTagInCsv(tags, key)
                            tags = nextTags
                            syncDraft(nextTags = nextTags)
                        }
                    )
                }
            },
            actions = {
                HubComposerActionBar(
                    secondaryLabel = stringResource(if (hasDraftContent) R.string.hub_save_draft else R.string.common_cancel),
                    primaryLabel = when {
                        anyUploading -> stringResource(R.string.hub_uploading_attachments)
                        readyAttachments.isNotEmpty() -> stringResource(R.string.hub_idea_submit_with_att, readyAttachments.size)
                        else -> stringResource(R.string.hub_idea_submit)
                    },
                    primaryEnabled = title.trim().isNotEmpty() && !anyUploading,
                    night = night,
                    theme = theme,
                    onSecondary = onDismiss,
                    onPrimary = {
                        val finalNotes = BacklogModels.appendAttachmentsToText(notes, readyAttachments)
                        onSubmit(project, title, finalNotes, tags)
                    }
                )
            }
        )
    }

    if (showCustomTagsDialog) {
        HubComposerCustomInputDialog(
            title = stringResource(R.string.hub_idea_tags_custom_title),
            placeholder = stringResource(R.string.hub_idea_tags_custom_placeholder),
            initialValue = tags,
            theme = theme,
            night = night,
            onConfirm = { custom ->
                tags = custom
                syncDraft(nextTags = custom)
                showCustomTagsDialog = false
            },
            onDismiss = { showCustomTagsDialog = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditIdeaSheet(
    idea: BacklogModels.IdeaItem,
    store: PocketStore,
    night: Boolean,
    palette: String,
    onUploadAttachment: (Uri, Boolean, (Int) -> Unit, (PendingAttachmentItem?, String?) -> Unit) -> Unit,
    onPreviewAttachment: (SharedAttachment) -> Unit = {},
    onSubmit: (title: String, notes: String, tags: String, status: String) -> Unit,
    onDismiss: () -> Unit
) {
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val liveColor = if (theme.paper) JournalPaper.pine(night) else DreamColors.Live

    val initialStageKey = remember(idea.id, idea.status) {
        when (idea.status.trim().lowercase(Locale.ROOT)) {
            "shipped" -> "shipped"
            "parked" -> "parked"
            else -> "pending"
        }
    }
    var title by remember(idea.id) { mutableStateOf(idea.title) }
    var notes by remember(idea.id) { mutableStateOf(idea.cleanNotes()) }
    var tags by remember(idea.id) { mutableStateOf(idea.tags.joinToString(",")) }
    var stageKey by remember(idea.id) { mutableStateOf(initialStageKey) }
    var showCustomTagsDialog by remember { mutableStateOf(false) }
    var readyAttachments by remember(idea.id) {
        mutableStateOf(
            idea.attachmentRefs().map { ref ->
                BacklogModels.IssueDraftAttachment(
                    serverId = ref.serverId,
                    name = ref.name,
                    mimeType = BacklogModels.guessMimeTypeFromName(ref.name, ref.isImage),
                    size = 0L,
                    isImage = ref.isImage
                )
            }
        )
    }
    var inFlightUploads by remember(idea.id) { mutableStateOf<List<IssueUploadSlot>>(emptyList()) }
    val anyUploading = inFlightUploads.any { it.uploading }
    val ctx = LocalContext.current
    val tagPresets = listOf(
        stringResource(R.string.hub_tag_ux),
        stringResource(R.string.hub_tag_visual),
        stringResource(R.string.hub_tag_swarm),
        stringResource(R.string.hub_tag_perf),
        stringResource(R.string.hub_tag_arch),
        stringResource(R.string.hub_tag_multiplatform)
    )
    val selectedTagSet = remember(tags) {
        tags.split(',', '，', ' ').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.toSet()
    }
    val clearTagsLabel = stringResource(R.string.hub_idea_tags_clear)
    val tagMenuOptions = buildList {
        if (selectedTagSet.isNotEmpty()) {
            add(HubMetaMenuOption("__clear__", clearTagsLabel, selected = false, tint = theme.inkSub))
        }
        tagPresets.forEach { tag ->
            add(HubMetaMenuOption(tag, "#$tag", selected = tag in selectedTagSet))
        }
    }
    val activeIdeaLabel = stringResource(R.string.hub_idea_stage_active_option)
    val shippedIdeaLabel = stringResource(R.string.hub_ideas_filter_shipped)
    val shelvedIdeaLabel = stringResource(R.string.hub_status_shelved)
    // Factual status options only; no manual fake advancing switch.
    val stageOptions = listOf(
        HubMetaMenuOption("pending", activeIdeaLabel, selected = stageKey == "pending", tint = theme.accent),
        HubMetaMenuOption("shipped", shippedIdeaLabel, selected = stageKey == "shipped", tint = liveColor),
        HubMetaMenuOption("parked", shelvedIdeaLabel, selected = stageKey == "parked", tint = theme.inkSub)
    )
    val stagePillLabel = when (stageKey) {
        "shipped" -> shippedIdeaLabel
        "parked" -> shelvedIdeaLabel
        else -> activeIdeaLabel
    }
    val stagePillColor = when (stageKey) {
        "shipped" -> liveColor
        "pending" -> theme.accent
        else -> theme.inkSub
    }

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
                    val srvId = uploaded.serverId.trim()
                    if (srvId.isNotEmpty()) {
                        val nextAtt = BacklogModels.IssueDraftAttachment(
                            serverId = srvId,
                            name = uploaded.name.ifBlank { srvId },
                            mimeType = uploaded.mimeType.ifBlank { "application/octet-stream" },
                            size = uploaded.size.coerceAtLeast(0L),
                            isImage = uploaded.isImage
                        )
                        readyAttachments = if (readyAttachments.any { it.serverId == srvId }) {
                            readyAttachments.map { if (it.serverId == srvId) nextAtt else it }
                        } else {
                            readyAttachments + nextAtt
                        }
                    }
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
            onTitleChange = { title = it },
            titlePlaceholder = stringResource(R.string.hub_idea_title_placeholder),
            body = notes,
            onBodyChange = { notes = it },
            bodyPlaceholder = stringResource(R.string.hub_idea_notes_placeholder),
            header = {
                HubComposerHeader(
                    title = stringResource(R.string.hub_idea_edit_title),
                    theme = theme,
                    night = night,
                    badgeText = idea.id,
                    badgeColor = theme.inkSub,
                    badgeMonospace = true,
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
                        readyAttachments = readyAttachments.filterNot { it.serverId == removeId }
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
                        label = formatTagsPillLabel(tags, stringResource(R.string.hub_idea_tags_label)),
                        theme = theme,
                        night = night,
                        palette = palette,
                        accentColor = theme.accent,
                        active = selectedTagSet.isNotEmpty(),
                        options = tagMenuOptions,
                        extraActionLabel = stringResource(R.string.hub_idea_tags_custom_action),
                        onExtraAction = { showCustomTagsDialog = true },
                        onSelect = { key ->
                            tags = if (key == "__clear__") "" else toggleTagInCsv(tags, key)
                        }
                    )
                    HubComposerMetaDropdownPill(
                        label = stagePillLabel,
                        theme = theme,
                        night = night,
                        palette = palette,
                        accentColor = stagePillColor,
                        active = stageKey != "parked",
                        options = stageOptions,
                        onSelect = { stageKey = it }
                    )
                }
            },
            actions = {
                HubComposerActionBar(
                    secondaryLabel = stringResource(R.string.common_cancel),
                    primaryLabel = stringResource(if (anyUploading) R.string.hub_uploading_attachments else R.string.hub_save_changes),
                    primaryEnabled = title.trim().isNotEmpty() && !anyUploading,
                    night = night,
                    theme = theme,
                    onSecondary = onDismiss,
                    onPrimary = {
                        val finalNotes = BacklogModels.appendAttachmentsToText(notes, readyAttachments)
                        val nextStatus = when {
                            stageKey == initialStageKey -> idea.status
                            stageKey == "pending" -> "inbox"
                            else -> stageKey
                        }
                        onSubmit(title, finalNotes, tags, nextStatus)
                    }
                )
            }
        )
    }

    if (showCustomTagsDialog) {
        HubComposerCustomInputDialog(
            title = stringResource(R.string.hub_idea_tags_custom_title),
            placeholder = stringResource(R.string.hub_idea_tags_custom_placeholder),
            initialValue = tags,
            theme = theme,
            night = night,
            onConfirm = { custom ->
                tags = custom
                showCustomTagsDialog = false
            },
            onDismiss = { showCustomTagsDialog = false }
        )
    }
}
