package com.lumi.agentpocket

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditIssueSheet(
    issue: BacklogModels.IssueItem,
    store: PocketStore,
    night: Boolean,
    palette: String,
    onUploadAttachment: (Uri, Boolean, (Int) -> Unit, (PendingAttachmentItem?, String?) -> Unit) -> Unit,
    onPreviewAttachment: (SharedAttachment) -> Unit = {},
    onSubmit: (title: String, desc: String, severity: String, module: String, status: String?, evidenceRef: String?) -> Unit,
    onDismiss: () -> Unit
) {
    val theme = rememberUiSkinTokens(night, palette)
    val dangerColor = theme.colors.danger
    val warnColor = theme.colors.warn
    val liveColor = theme.colors.live

    val normalizedStatus = remember(issue.id, issue.status) { issue.status.trim().lowercase(Locale.ROOT) }
    val (stageStep, _) = remember(issue) { BacklogModels.issueStageStep(issue) }
    val isAdvancingFact = stageStep == 2
    val canToggleStatus = !isAdvancingFact && normalizedStatus in setOf("open", "wontfix", "closed")

    var title by remember(issue.id) { mutableStateOf(issue.title) }
    var desc by remember(issue.id) { mutableStateOf(BacklogModels.stripAttachmentSection(issue.description)) }
    var severity by remember(issue.id) {
        mutableStateOf(
            issue.severity.trim().lowercase(Locale.ROOT).takeIf { it in setOf("p0", "p1", "p2") } ?: "p1"
        )
    }
    var module by remember(issue.id) { mutableStateOf(issue.module) }
    var status by remember(issue.id) {
        mutableStateOf(
            when (normalizedStatus) {
                "wontfix" -> "wontfix"
                "closed" -> "closed"
                else -> "open"
            }
        )
    }
    var showCustomModuleDialog by remember { mutableStateOf(false) }
    var readyAttachments by remember(issue.id) {
        mutableStateOf(
            issue.attachmentRefs().map { ref ->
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
    var inFlightUploads by remember(issue.id) { mutableStateOf<List<IssueUploadSlot>>(emptyList()) }
    val anyUploading = inFlightUploads.any { it.uploading }

    val ctx = LocalContext.current
    val severityOptions = listOf(
        HubMetaMenuOption("p0", stringResource(R.string.hub_severity_p0), selected = severity == "p0", tint = dangerColor),
        HubMetaMenuOption("p1", stringResource(R.string.hub_severity_p1), selected = severity == "p1", tint = warnColor),
        HubMetaMenuOption("p2", stringResource(R.string.hub_severity_p2), selected = severity == "p2", tint = theme.colors.accent)
    )
    val severityPillLabel = when (severity) {
        "p0" -> "P0"
        "p2" -> "P2"
        else -> "P1"
    }
    val severityPillColor = when (severity) {
        "p0" -> dangerColor
        "p2" -> theme.colors.accent
        else -> warnColor
    }
    val unassignedLabel = stringResource(R.string.hub_status_unassigned)
    val shelvedLabel = stringResource(R.string.hub_status_shelved)
    val completedLabel = stringResource(R.string.hub_status_completed)
    // Only factual human-owned statuses; never offer a manual fake advancing toggle.
    val statusOptions = listOf(
        HubMetaMenuOption("open", unassignedLabel, selected = status == "open", tint = theme.colors.accent),
        HubMetaMenuOption("wontfix", shelvedLabel, selected = status == "wontfix", tint = theme.colors.inkSecondary),
        HubMetaMenuOption("closed", completedLabel, selected = status == "closed", tint = liveColor)
    )
    val statusPillLabel = when (status) {
        "wontfix" -> shelvedLabel
        "closed" -> completedLabel
        else -> unassignedLabel
    }
    val statusPillColor = when (status) {
        "closed" -> liveColor
        "open" -> theme.colors.accent
        else -> theme.colors.inkSecondary
    }
    val modulePresets = listOf("android/ui", "android/chat", "gateway/codex", "gateway/antigravity", "relay", "apm")
    val clearModuleLabel = stringResource(R.string.hub_module_clear)
    val moduleMenuOptions = buildList {
        if (module.isNotBlank()) {
            add(HubMetaMenuOption("", clearModuleLabel, selected = false, tint = theme.colors.inkSecondary))
        }
        modulePresets.forEach { preset ->
            add(HubMetaMenuOption(preset, preset, selected = module.equals(preset, ignoreCase = true), monospace = true))
        }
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
            titlePlaceholder = stringResource(R.string.hub_issue_title_placeholder),
            body = desc,
            onBodyChange = { desc = it },
            bodyPlaceholder = stringResource(R.string.hub_issue_desc_placeholder),
            header = {
                HubComposerHeader(
                    title = stringResource(R.string.hub_issue_edit_title),
                    theme = theme,
                    night = night,
                    badgeText = issue.displayKey() + issue.legacyId.takeIf { it.isNotBlank() && it != issue.displayKey() }
                        ?.let { stringResource(R.string.issue_original_number, it) }.orEmpty(),
                    badgeColor = theme.colors.inkSecondary,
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
                        label = severityPillLabel,
                        theme = theme,
                        night = night,
                        palette = palette,
                        accentColor = severityPillColor,
                        active = true,
                        options = severityOptions,
                        onSelect = { severity = it }
                    )
                    HubComposerMetaDropdownPill(
                        label = module.ifBlank { stringResource(R.string.hub_module_label) },
                        theme = theme,
                        night = night,
                        palette = palette,
                        accentColor = theme.colors.accent,
                        active = module.isNotBlank(),
                        monospace = module.isNotBlank(),
                        options = moduleMenuOptions,
                        extraActionLabel = stringResource(R.string.hub_module_custom_action),
                        onExtraAction = { showCustomModuleDialog = true },
                        onSelect = { module = it }
                    )
                    if (canToggleStatus) {
                        HubComposerMetaDropdownPill(
                            label = statusPillLabel,
                            theme = theme,
                            night = night,
                            palette = palette,
                            accentColor = statusPillColor,
                            active = status != "wontfix",
                            options = statusOptions,
                            onSelect = { status = it }
                        )
                    } else {
                        HubStatusBadge(
                            label = stringResource(R.string.hub_status_advancing),
                            color = liveColor,
                            accented = true,
                            theme = theme,
                            night = night
                        )
                        issue.batchId?.takeIf { it.isNotBlank() }?.let { batchId ->
                            HubTagPill(batchId, theme.colors.inkSecondary, night, monospace = true)
                        }
                    }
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
                        val origHadAttachmentIds = BacklogModels.parseAttachmentIds(issue.evidenceRef).isNotEmpty()
                        val nextEvidenceRef = when {
                            readyAttachments.isNotEmpty() -> readyAttachments.map { it.serverId }.filter { it.isNotBlank() }.joinToString(",")
                            origHadAttachmentIds -> null
                            else -> issue.evidenceRef
                        }
                        val finalDesc = BacklogModels.appendAttachmentsToText(desc, readyAttachments)
                        onSubmit(title, finalDesc, severity, module, if (canToggleStatus) status else null, nextEvidenceRef)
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
                showCustomModuleDialog = false
            },
            onDismiss = { showCustomModuleDialog = false }
        )
    }
}
