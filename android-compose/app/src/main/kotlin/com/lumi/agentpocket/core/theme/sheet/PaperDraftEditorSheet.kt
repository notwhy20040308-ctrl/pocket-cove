@file:JvmName("PaperStationerySheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Dedicated Paper Stationery Draft Editor Sheet with horizontal ruled writing lines (zero Liquid Glass calls).
 */
@Composable
internal fun PaperDraftEditorSheet(
    continuity: ChatContinuity,
    draft: WorkbenchModels.SessionDraft,
    controls: WorkbenchModels.SendControlMatrix,
    sendMode: WorkbenchModels.SendActionKind,
    onSendModeChange: (WorkbenchModels.SendActionKind) -> Unit,
    pendingAttachments: List<ComposerAttachment>,
    sending: Boolean,
    night: Boolean,
    palette: String,
    onDraftChange: (String) -> Unit,
    onPickImage: (() -> Unit)?,
    onPickFile: (() -> Unit)?,
    onRetryAttachment: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSendAction: (WorkbenchModels.SendActionKind) -> Unit,
    onDismiss: () -> Unit
) {
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val rule = JournalPaper.rule(night)
    val margin = JournalPaper.margin(night)
    val stamp = JournalPaper.stamp(palette, night)
    val anyUploading = pendingAttachments.any { it.state == "uploading" }
    val hasReadyAtt = pendingAttachments.any { it.state == "ready" }
    val canSubmitPayload = !sending && !anyUploading && (draft.text.isNotBlank() || hasReadyAtt)
    val canSendNow = canSubmitPayload && controls.canSend(sendMode, pendingAttachments.isNotEmpty())
    val lines = if (draft.text.isEmpty()) 0 else draft.text.count { it == '\n' } + 1

    JournalBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        fullBleedTop = true
    ) {
        val statusHint = when {
            sendMode == WorkbenchModels.SendActionKind.STEER && !controls.canSteer && controls.canSelectSteer -> controls.steerReason
            !controls.canQueue && !controls.canSteer -> controls.queueReason
            else -> ""
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 14.dp)
                .padding(bottom = 10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.chat_draft_paper_title), fontSize = 16.5.sp, fontWeight = FontWeight.Bold, color = ink)
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(JournalPaper.note(night))
                        .border(0.8.dp, rule, RoundedCornerShape(4.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.chat_draft_stats_autosave, draft.text.length, lines),
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = inkMuted
                    )
                }
                Spacer(Modifier.weight(1f))
                if (draft.text.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .journalIconButton(night, cornerRadius = 5.dp)
                            .clickable { onDraftChange("") }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(stringResource(R.string.common_clear), fontSize = 11.sp, fontWeight = FontWeight.Medium, color = inkMuted)
                    }
                    Spacer(Modifier.width(6.dp))
                }
                JournalCloseButton(night = night, onClick = onDismiss)
            }

            Spacer(Modifier.height(8.dp))

            var previewingAttachmentId by remember { mutableStateOf<String?>(null) }
            val previewingAttachment = remember(pendingAttachments, previewingAttachmentId) {
                previewingAttachmentId?.let { id ->
                    pendingAttachments.firstOrNull { it.localId == id && it.supportsImagePreview }
                }
            }
            if (pendingAttachments.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    items(pendingAttachments, key = { it.localId }) { att ->
                        val previewImageDesc = stringResource(R.string.chat_attachment_preview_image_desc, att.name)
                        val retryUploadDesc = stringResource(R.string.chat_attachment_retry_upload_desc)
                        val removeAttachmentDesc = stringResource(R.string.chat_attachment_remove_desc)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(JournalPaper.note(night))
                                .border(
                                    1.dp,
                                    if (att.state == "error") DreamColors.Danger else rule,
                                    RoundedCornerShape(6.dp)
                                )
                                .padding(start = 6.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                        ) {
                            val canPreview = att.supportsImagePreview
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .then(
                                        if (canPreview) {
                                            Modifier
                                                .semantics { contentDescription = previewImageDesc }
                                                .clickable { previewingAttachmentId = att.localId }
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .padding(end = 2.dp)
                            ) {
                                if (att.previewThumb != null) {
                                    Image(
                                        bitmap = att.previewThumb.asImageBitmap(),
                                        contentDescription = att.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(22.dp).clip(RoundedCornerShape(4.dp))
                                    )
                                    Spacer(Modifier.width(6.dp))
                                } else if (att.state == "uploading") {
                                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp, color = stamp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(
                                    text = att.name,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = ink,
                                    maxLines = 1,
                                    modifier = Modifier.widthIn(max = 110.dp),
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = when (att.state) {
                                        "uploading" -> if (att.uploadProgress > 0) "${att.uploadProgress}%" else "…"
                                        "ready" -> "✓"
                                        else -> stringResource(R.string.chat_attachment_failed)
                                    },
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (att.state == "error") DreamColors.Danger else if (att.state == "ready") stamp else inkMuted
                                )
                            }
                            if (att.state == "error") {
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    stringResource(R.string.common_retry),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = DreamColors.Danger,
                                    modifier = Modifier
                                        .semantics { contentDescription = retryUploadDesc }
                                        .clickable { onRetryAttachment(att.localId) }
                                        .padding(horizontal = 3.dp)
                                )
                            }
                            IconButton(
                                onClick = { onRemoveAttachment(att.localId) },
                                modifier = Modifier.size(22.dp).semantics { contentDescription = removeAttachmentDesc }
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = removeAttachmentDesc, tint = inkMuted, modifier = Modifier.size(13.dp))
                            }
                        }
                    }
                }
            }
            previewingAttachment?.let { target ->
                ComposerImagePreviewDialog(
                    attachment = target,
                    onDismiss = { previewingAttachmentId = null }
                )
            }

            // Ruled Notebook Writing Sheet
            val editorScroll = rememberScrollState()
            var lastLength by remember { mutableIntStateOf(draft.text.length) }
            LaunchedEffect(draft.text.length) {
                val grew = draft.text.length > lastLength
                lastLength = draft.text.length
                if (grew && editorScroll.maxValue > 0 && editorScroll.maxValue - editorScroll.value < 180) {
                    editorScroll.scrollTo(editorScroll.maxValue)
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .heightIn(min = 120.dp)
                    .journalCard(night = night, cornerRadius = 8.dp, stackedShadow = false)
                    .drawBehind {
                        // Left editorial margin line
                        val mx = 14.dp.toPx()
                        drawLine(margin.copy(alpha = 0.28f), Offset(mx, 0f), Offset(mx, size.height), 1.dp.toPx())
                        // Horizontal writing rules matched to 24.dp line height
                        val step = 24.dp.toPx()
                        var y = 34.dp.toPx()
                        while (y < size.height - 6.dp.toPx()) {
                            drawLine(rule.copy(alpha = 0.42f), Offset(mx + 6.dp.toPx(), y), Offset(size.width - 12.dp.toPx(), y), 0.7.dp.toPx())
                            y += step
                        }
                    }
                    .padding(start = 24.dp, end = 14.dp, top = 11.dp, bottom = 10.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(editorScroll)
                ) {
                    BasicTextField(
                        value = continuity.editorValue(draft),
                        onValueChange = { continuity.edit(it, draft, onDraftChange) },
                        textStyle = TextStyle(
                            color = ink,
                            fontSize = 15.sp,
                            lineHeight = 24.sp
                        ),
                        cursorBrush = SolidColor(stamp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 140.dp)
                            .padding(bottom = 18.dp),
                        decorationBox = { inner ->
                            Box(modifier = Modifier.fillMaxWidth()) {
                                if (draft.text.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.chat_draft_paper_placeholder),
                                        fontSize = 14.5.sp,
                                        lineHeight = 24.sp,
                                        color = inkMuted.copy(alpha = 0.72f)
                                    )
                                }
                                inner()
                            }
                        }
                    )
                }
            }

            if (statusHint.isNotEmpty()) {
                Text(
                    text = statusHint,
                    fontSize = 11.sp,
                    color = DreamColors.Warn,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 5.dp, start = 4.dp, end = 4.dp)
                )
            }

            Spacer(Modifier.height(8.dp))

            // Stationery Action Bar (zero glass)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .journalCard(night = night, cornerRadius = 8.dp, note = true, stackedShadow = false)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                if (onPickImage != null) {
                    PaperEditorActionButton(label = stringResource(R.string.chat_draft_action_image), enabled = controls.canQueue, night = night, onClick = onPickImage) {
                        Canvas(Modifier.size(13.dp)) {
                            val sw = 1.4.dp.toPx()
                            drawRoundRect(ink, Offset(size.width * 0.10f, size.height * 0.16f), Size(size.width * 0.80f, size.height * 0.68f), CornerRadius(2.dp.toPx()), style = Stroke(sw))
                            drawCircle(ink, radius = size.width * 0.08f, center = Offset(size.width * 0.34f, size.height * 0.38f))
                            val mtn = Path().apply {
                                moveTo(size.width * 0.20f, size.height * 0.76f)
                                lineTo(size.width * 0.46f, size.height * 0.50f)
                                lineTo(size.width * 0.62f, size.height * 0.64f)
                                lineTo(size.width * 0.74f, size.height * 0.52f)
                                lineTo(size.width * 0.84f, size.height * 0.76f)
                            }
                            drawPath(mtn, ink, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                    }
                }
                if (onPickFile != null) {
                    PaperEditorActionButton(label = stringResource(R.string.chat_draft_action_file), enabled = controls.canQueue, night = night, onClick = onPickFile) {
                        Canvas(Modifier.size(13.dp)) {
                            val sw = 1.4.dp.toPx()
                            val doc = Path().apply {
                                moveTo(size.width * 0.24f, size.height * 0.12f)
                                lineTo(size.width * 0.58f, size.height * 0.12f)
                                lineTo(size.width * 0.78f, size.height * 0.32f)
                                lineTo(size.width * 0.78f, size.height * 0.88f)
                                lineTo(size.width * 0.24f, size.height * 0.88f)
                                close()
                            }
                            drawPath(doc, ink, style = Stroke(sw, join = StrokeJoin.Round))
                            drawLine(ink, Offset(size.width * 0.56f, size.height * 0.12f), Offset(size.width * 0.56f, size.height * 0.34f), sw)
                            drawLine(ink, Offset(size.width * 0.56f, size.height * 0.34f), Offset(size.width * 0.78f, size.height * 0.34f), sw)
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                PaperSendModeStrip(
                    controls = controls,
                    selected = sendMode,
                    hasAttachments = pendingAttachments.isNotEmpty(),
                    night = night,
                    palette = palette,
                    onSelect = onSendModeChange
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (canSendNow) stamp else JournalPaper.inset(night))
                        .border(1.dp, if (canSendNow) stamp else rule, RoundedCornerShape(6.dp))
                        .clickable(enabled = canSendNow) { onSendAction(sendMode) }
                        .padding(horizontal = 12.dp, vertical = 6.5.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Send,
                            contentDescription = null,
                            tint = if (canSendNow) Color.White else inkMuted.copy(alpha = 0.5f),
                            modifier = Modifier.size(13.5.dp)
                        )
                        Text(
                            text = stringResource(if (sending) R.string.chat_draft_sending_paper else R.string.chat_draft_send_paper),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (canSendNow) Color.White else inkMuted.copy(alpha = 0.5f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PaperEditorActionButton(
    label: String,
    enabled: Boolean,
    night: Boolean,
    onClick: () -> Unit,
    icon: @Composable () -> Unit
) {
    val ink = JournalPaper.ink(night)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .journalIconButton(night, cornerRadius = 6.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.5.dp)
    ) {
        icon()
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) ink else ink.copy(alpha = 0.4f)
        )
    }
}
