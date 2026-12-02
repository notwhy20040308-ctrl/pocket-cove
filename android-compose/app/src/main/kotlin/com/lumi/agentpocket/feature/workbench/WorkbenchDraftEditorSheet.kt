package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullScreenDraftEditorSheet(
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
    val theme = rememberAdaptiveSheetTokens(night, palette)
    if (theme.paper) {
        PaperDraftEditorSheet(
            continuity = continuity,
            draft = draft,
            controls = controls,
            sendMode = sendMode,
            onSendModeChange = onSendModeChange,
            pendingAttachments = pendingAttachments,
            sending = sending,
            night = night,
            palette = palette,
            onDraftChange = onDraftChange,
            onPickImage = onPickImage,
            onPickFile = onPickFile,
            onRetryAttachment = onRetryAttachment,
            onRemoveAttachment = onRemoveAttachment,
            onSendAction = onSendAction,
            onDismiss = onDismiss
        )
        return
    }
    val inkMain = theme.inkMain
    val inkSub = theme.inkSub
    val accent = theme.accent
    val glassEdge = theme.edge
    val anyUploading = pendingAttachments.any { it.state == "uploading" }
    val hasReadyAtt = pendingAttachments.any { it.state == "ready" }
    val canSubmitPayload = !sending && !anyUploading && (draft.text.isNotBlank() || hasReadyAtt)
    val canSendNow = canSubmitPayload && controls.canSend(sendMode, pendingAttachments.isNotEmpty())
    val lines = if (draft.text.isEmpty()) 0 else draft.text.count { it == '\n' } + 1

    StableGlassBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        cornerRadius = 26.dp,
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
            // Compact Header: title + stats pill + clear + close
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.chat_composer_expand_editor), fontSize = 16.5.sp, fontWeight = FontWeight.Bold, color = inkMain)
                Spacer(Modifier.width(7.dp))
                Box(
                    modifier = Modifier
                        .clip(ContinuousCapsule)
                        .background(if (night) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.045f))
                        .border(0.75.dp, glassEdge, ContinuousCapsule)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.chat_draft_stats_autosave, draft.text.length, lines),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = inkSub
                    )
                }
                Spacer(Modifier.weight(1f))
                if (draft.text.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(ContinuousCapsule)
                            .background(if (night) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.045f))
                            .border(0.75.dp, glassEdge, ContinuousCapsule)
                            .clickable { onDraftChange("") }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(stringResource(R.string.common_clear), fontSize = 11.sp, fontWeight = FontWeight.Medium, color = inkSub)
                    }
                    Spacer(Modifier.width(6.dp))
                }
                SheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
            }

            Spacer(Modifier.height(7.dp))

            // Compact single-line attachment chips (preserves vertical writing area above IME!)
            var previewingAttachmentId by remember { mutableStateOf<String?>(null) }
            val previewingAttachment = remember(pendingAttachments, previewingAttachmentId) {
                previewingAttachmentId?.let { id ->
                    pendingAttachments.firstOrNull { it.localId == id && it.supportsImagePreview }
                }
            }
            if (pendingAttachments.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 7.dp)) {
                    items(pendingAttachments, key = { it.localId }) { att ->
                        val previewImageDesc = stringResource(R.string.chat_attachment_preview_image_desc, att.name)
                        val retryUploadDesc = stringResource(R.string.chat_attachment_retry_upload_desc)
                        val removeAttachmentDesc = stringResource(R.string.chat_attachment_remove_desc)
                        Box(
                            modifier = Modifier.liquidGlass(
                                shape = ContinuousCapsule,
                                night = night,
                                tint = if (att.state == "error") DreamColors.Danger else Color.Unspecified,
                                style = LiquidGlassStyle.CARD
                            )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(start = 6.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                            ) {
                                val canPreview = att.supportsImagePreview
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(ContinuousCapsule)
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
                                            modifier = Modifier.size(24.dp).clip(CircleShape)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                    } else if (att.state == "uploading") {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.8.dp, color = accent)
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    Text(
                                        text = att.name,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = inkMain,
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
                                        color = if (att.state == "error") DreamColors.Danger else if (att.state == "ready") DreamColors.Live else inkSub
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
                                    Icon(Icons.Rounded.Close, contentDescription = removeAttachmentDesc, tint = inkSub, modifier = Modifier.size(13.dp))
                                }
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

            // Properly scrollable Liquid Glass Writing Canvas:
            // Outer Column holds verticalScroll, inner BasicTextField grows naturally with content
            // so the cursor and bottom lines are NEVER clipped in half above the keyboard!
            val editorShape = ContinuousRoundedRectangle(18.dp)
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
                    .liquidGlass(shape = editorShape, night = night, tint = accent, style = LiquidGlassStyle.CARD)
                    .padding(horizontal = 13.dp, vertical = 10.dp)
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
                            color = inkMain,
                            fontSize = 15.sp,
                            lineHeight = 22.sp
                        ),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 140.dp)
                            .padding(bottom = 18.dp),
                        decorationBox = { inner ->
                            Box(modifier = Modifier.fillMaxWidth()) {
                                if (draft.text.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.chat_draft_placeholder),
                                        fontSize = 14.5.sp,
                                        lineHeight = 21.sp,
                                        color = inkSub.copy(alpha = 0.72f)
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

            // Compact Single-Row Floating Liquid Glass Action Toolbar (maximizes writing height above keyboard!)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(
                        shape = ContinuousRoundedRectangle(20.dp),
                        night = night,
                        tint = accent,
                        style = LiquidGlassStyle.DOCK,
                        elevation = 6.dp
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (onPickImage != null) {
                        GlassEditorActionPill(
                            label = stringResource(R.string.chat_draft_action_image),
                            enabled = controls.canQueue,
                            night = night,
                            ink = inkMain,
                            onClick = onPickImage
                        ) {
                            Canvas(Modifier.size(13.dp)) {
                                val sw = 1.4.dp.toPx()
                                drawRoundRect(
                                    color = inkMain,
                                    topLeft = Offset(size.width * 0.10f, size.height * 0.16f),
                                    size = Size(size.width * 0.80f, size.height * 0.68f),
                                    cornerRadius = CornerRadius(2.5.dp.toPx()),
                                    style = Stroke(sw)
                                )
                                drawCircle(inkMain, radius = size.width * 0.08f, center = Offset(size.width * 0.34f, size.height * 0.38f))
                                val mtn = Path().apply {
                                    moveTo(size.width * 0.20f, size.height * 0.76f)
                                    lineTo(size.width * 0.46f, size.height * 0.50f)
                                    lineTo(size.width * 0.62f, size.height * 0.64f)
                                    lineTo(size.width * 0.74f, size.height * 0.52f)
                                    lineTo(size.width * 0.84f, size.height * 0.76f)
                                }
                                drawPath(mtn, inkMain, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                            }
                        }
                    }
                    if (onPickFile != null) {
                        GlassEditorActionPill(
                            label = stringResource(R.string.chat_draft_action_file),
                            enabled = controls.canQueue,
                            night = night,
                            ink = inkMain,
                            onClick = onPickFile
                        ) {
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
                                drawPath(doc, inkMain, style = Stroke(sw, join = StrokeJoin.Round))
                                drawLine(inkMain, Offset(size.width * 0.56f, size.height * 0.12f), Offset(size.width * 0.56f, size.height * 0.34f), sw)
                                drawLine(inkMain, Offset(size.width * 0.56f, size.height * 0.34f), Offset(size.width * 0.78f, size.height * 0.34f), sw)
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    SendModeChoices(
                        controls = controls,
                        selected = sendMode,
                        hasAttachments = pendingAttachments.isNotEmpty(),
                        night = night,
                        accent = accent,
                        palette = palette,
                        onSelect = onSendModeChange
                    )
                    // Glossy Liquid Glass Send Capsule
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(ContinuousCapsule)
                            .background(
                                if (canSendNow) {
                                    Brush.linearGradient(listOf(accent, accent.copy(alpha = 0.82f)))
                                } else {
                                    Brush.linearGradient(
                                        listOf(
                                            if (night) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.07f),
                                            if (night) Color.White.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.05f)
                                        )
                                    )
                                }
                            )
                            .border(
                                0.9.dp,
                                if (canSendNow) Color.White.copy(alpha = 0.42f) else glassEdge,
                                ContinuousCapsule
                            )
                            .clickable(enabled = canSendNow) { onSendAction(sendMode) }
                            .padding(horizontal = 13.dp, vertical = 7.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.Send,
                                contentDescription = null,
                                tint = if (canSendNow) Color.White else inkSub.copy(alpha = 0.55f),
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = stringResource(if (sending) R.string.chat_composer_sending else R.string.common_send),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (canSendNow) Color.White else inkSub.copy(alpha = 0.55f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassEditorActionPill(
    label: String,
    enabled: Boolean,
    night: Boolean,
    ink: Color,
    onClick: () -> Unit,
    icon: @Composable () -> Unit
) {
    if (TRACE_GLASS) GlassProbe.hit("GlassEditorActionPill")
    val edge = if (night) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.84f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .clip(ContinuousCapsule)
            .background(if (night) Color.White.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.56f))
            .border(0.8.dp, edge, ContinuousCapsule)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        icon()
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) ink else ink.copy(alpha = 0.42f)
        )
    }
}

/**
 * Workbench Fixture Scenario Selector Sheet for verifying P-14 contract states cleanly.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FixtureScenarioSheet(
    current: WorkbenchModels.FixtureScenario,
    night: Boolean,
    palette: String,
    onSelect: (WorkbenchModels.FixtureScenario) -> Unit,
    onDismiss: () -> Unit
) {
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val inkMain = theme.inkMain
    val inkSub = theme.inkSub
    val accent = theme.accent
    val glassEdge = theme.edge

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.chat_fixture_title), fontSize = 17.5.sp, fontWeight = FontWeight.Bold, color = inkMain, modifier = Modifier.weight(1f))
                AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
            }
            Text(stringResource(R.string.chat_fixture_subtitle), fontSize = 12.sp, color = inkSub)
            Spacer(Modifier.height(2.dp))
            WorkbenchModels.FixtureScenario.entries.forEach { sc ->
                val selected = current == sc
                Surface(
                    shape = ContinuousRoundedRectangle(16.dp),
                    color = if (selected) accent.copy(alpha = if (night) 0.20f else 0.11f) else DreamColors.glassCard(night),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(if (selected) 1.2.dp else 0.85.dp, if (selected) accent else glassEdge, ContinuousRoundedRectangle(16.dp))
                        .clickable {
                            onSelect(sc)
                            onDismiss()
                        }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(sc.label, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = inkMain)
                            Spacer(Modifier.height(2.dp))
                            Text(sc.description, fontSize = 11.5.sp, color = inkSub)
                        }
                        if (selected) {
                            Text(stringResource(R.string.chat_outline_current), fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = accent)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Compact Crystal Glass Update Banner shown on the Workbench when a newer verified signed APK is published.
 */
