package com.lumi.agentpocket

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.contract.render.LocalUiSurfaceRenderState
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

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
    val provider = LocalUiSurfaceProvider.current
    val activeTokens = LocalUiSkinTokens.current
    val tokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(provider, night, palette) {
            provider.resolveTokens(night = night, palette = palette)
        }
    }
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val divider = tokens.colors.divider
    val chipShape = tokens.shapes.chip
    val cardShape = tokens.shapes.card
    val anyUploading = pendingAttachments.any { it.state == "uploading" }
    val hasReadyAtt = pendingAttachments.any { it.state == "ready" }
    val canSubmitPayload = !sending && !anyUploading && (draft.text.isNotBlank() || hasReadyAtt)
    val canSendNow = canSubmitPayload && controls.canSend(sendMode, pendingAttachments.isNotEmpty())
    val lines = if (draft.text.isEmpty()) 0 else draft.text.count { it == '\n' } + 1

    PocketBottomSheetHost(
        onDismiss = onDismiss,
        spec = UiBottomSheetSpec(
            cornerRadius = if (tokens.capabilities.floatingChrome) 26.dp else tokens.shapes.sheetTopCorner,
            contentColor = inkMain,
            fullBleedTop = true,
            animateEntrance = !LocalReduceMotion.current,
            windowBlur = provider.supportsLiveBackdrop,
        ),
        tokens = tokens,
        provider = provider,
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
                Text(
                    text = stringResource(
                        if (tokens.capabilities.showEditorialDoubleRules) R.string.chat_draft_paper_title
                        else R.string.chat_composer_expand_editor
                    ),
                    fontSize = 16.5.sp,
                    fontFamily = tokens.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = inkMain
                )
                Spacer(Modifier.width(7.dp))
                Box(
                    modifier = Modifier
                        .clip(chipShape)
                        .background(tokens.colors.insetBg)
                        .border(0.75.dp, divider, chipShape)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.chat_draft_stats_autosave, draft.text.length, lines),
                        fontSize = 10.5.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.Medium,
                        color = inkSub
                    )
                }
                Spacer(Modifier.weight(1f))
                if (draft.text.isNotEmpty()) {
                    val clearMod = with(provider) {
                        Modifier.controlPillSurface(
                            tokens = tokens,
                            shape = chipShape,
                            active = false,
                            tint = accent,
                        )
                    }
                    Box(
                        modifier = clearMod
                            .clickable { onDraftChange("") }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(stringResource(R.string.common_clear), fontSize = 11.sp, fontWeight = FontWeight.Medium, color = inkSub)
                    }
                    Spacer(Modifier.width(6.dp))
                }
                PocketSheetCloseButton(
                    onClick = onDismiss,
                    contentDescription = stringResource(R.string.common_close_panel),
                    tokens = tokens,
                    provider = provider,
                )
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
                        val isError = att.state == "error"
                        val chipMod = with(provider) {
                            Modifier.chipSurface(
                                tokens = tokens,
                                tint = if (isError) tokens.colors.danger else accent,
                                selected = isError,
                            )
                        }
                        Box(modifier = chipMod) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(start = 6.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                            ) {
                                val canPreview = att.supportsImagePreview
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(chipShape)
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
                                        color = if (isError) tokens.colors.danger else if (att.state == "ready") tokens.colors.live else inkSub
                                    )
                                }
                                if (isError) {
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        stringResource(R.string.common_retry),
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = tokens.colors.danger,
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

            // Properly scrollable Writing Canvas:
            // Outer Column holds verticalScroll, inner BasicTextField grows naturally with content
            // so the cursor and bottom lines are NEVER clipped in half above the keyboard!
            val editorScroll = rememberScrollState()
            var lastLength by remember { mutableIntStateOf(draft.text.length) }
            LaunchedEffect(draft.text.length) {
                val grew = draft.text.length > lastLength
                lastLength = draft.text.length
                if (grew && editorScroll.maxValue > 0 && editorScroll.maxValue - editorScroll.value < 180) {
                    editorScroll.scrollTo(editorScroll.maxValue)
                }
            }
            val editorialRules = tokens.capabilities.showEditorialDoubleRules
            var editorFocused by remember { mutableStateOf(false) }
            val focusedProgress by animateFloatAsState(
                targetValue = if (editorFocused) 1f else 0f,
                animationSpec = tween(durationMillis = if (LocalReduceMotion.current) 0 else 240),
                label = "draftEditorFocus",
            )
            val parentRenderState = LocalUiSurfaceRenderState.current
            val editorRenderState = remember(parentRenderState, focusedProgress) {
                parentRenderState.copy(focused = maxOf(parentRenderState.focused, focusedProgress))
            }
            CompositionLocalProvider(LocalUiSurfaceRenderState provides editorRenderState) {
                val editorSurfaceMod = with(provider) {
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .heightIn(min = 120.dp)
                        .cardSurface(
                            tokens = tokens,
                            elevated = false,
                            accentEdge = if (tokens.capabilities.floatingChrome) accent else null,
                        )
                }
                Box(
                    modifier = editorSurfaceMod
                        .then(
                            if (editorialRules) {
                                Modifier.drawBehind {
                                    val mx = 14.dp.toPx()
                                    drawLine(
                                        tokens.colors.sealAccent.copy(alpha = 0.28f),
                                        Offset(mx, 0f),
                                        Offset(mx, size.height),
                                        1.dp.toPx()
                                    )
                                    val step = 24.dp.toPx()
                                    var y = 34.dp.toPx()
                                    while (y < size.height - 6.dp.toPx()) {
                                        drawLine(
                                            divider.copy(alpha = 0.42f),
                                            Offset(mx + 6.dp.toPx(), y),
                                            Offset(size.width - 12.dp.toPx(), y),
                                            0.7.dp.toPx()
                                        )
                                        y += step
                                    }
                                }
                            } else {
                                Modifier
                            }
                        )
                        .padding(
                            start = if (editorialRules) 24.dp else 13.dp,
                            end = 13.dp,
                            top = 11.dp,
                            bottom = 10.dp
                        )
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
                                lineHeight = if (editorialRules) 24.sp else 22.sp
                            ),
                            cursorBrush = SolidColor(accent),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 140.dp)
                                .onFocusChanged { editorFocused = it.isFocused }
                                .padding(bottom = 18.dp),
                            decorationBox = { inner ->
                                Box(modifier = Modifier.fillMaxWidth()) {
                                    if (draft.text.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.chat_draft_placeholder),
                                            fontSize = 14.5.sp,
                                            lineHeight = if (editorialRules) 24.sp else 21.sp,
                                            color = inkSub.copy(alpha = 0.72f)
                                        )
                                    }
                                    inner()
                                }
                            }
                        )
                    }
                }
            }

            if (statusHint.isNotEmpty()) {
                Text(
                    text = statusHint,
                    fontSize = 11.sp,
                    color = tokens.colors.warn,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 5.dp, start = 4.dp, end = 4.dp)
                )
            }

            Spacer(Modifier.height(8.dp))

            // Compact Single-Row Floating Action Toolbar (maximizes writing height above keyboard!)
            val toolbarSurfaceMod = with(provider) {
                Modifier
                    .fillMaxWidth()
                    .floatingOverlaySurface(
                        tokens = tokens,
                        tint = accent,
                        shape = cardShape,
                    )
            }
            Box(
                modifier = toolbarSurfaceMod
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (onPickImage != null) {
                        DraftEditorActionPill(
                            label = stringResource(R.string.chat_draft_action_image),
                            enabled = controls.canQueue,
                            tokens = tokens,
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
                        DraftEditorActionPill(
                            label = stringResource(R.string.chat_draft_action_file),
                            enabled = controls.canQueue,
                            tokens = tokens,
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
                    // Adaptive Send Capsule
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(chipShape)
                            .background(
                                if (canSendNow) {
                                    Brush.linearGradient(listOf(accent, accent.copy(alpha = 0.84f)))
                                } else {
                                    Brush.linearGradient(listOf(tokens.colors.pillIdleBg, tokens.colors.insetBg))
                                }
                            )
                            .border(
                                0.9.dp,
                                if (canSendNow) tokens.colors.onAccent.copy(alpha = 0.36f) else divider,
                                chipShape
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
                                tint = if (canSendNow) tokens.colors.onAccent else inkSub.copy(alpha = 0.55f),
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = stringResource(if (sending) R.string.chat_composer_sending else R.string.common_send),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (canSendNow) tokens.colors.onAccent else inkSub.copy(alpha = 0.55f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DraftEditorActionPill(
    label: String,
    enabled: Boolean,
    tokens: UiSkinTokens,
    onClick: () -> Unit,
    icon: @Composable () -> Unit
) {
    val provider = LocalUiSurfaceProvider.current
    val pillMod = with(provider) {
        Modifier.controlPillSurface(
            tokens = tokens,
            shape = tokens.shapes.chip,
            active = false,
            tint = tokens.colors.accent,
        )
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = pillMod
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        icon()
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) tokens.colors.inkPrimary else tokens.colors.inkPrimary.copy(alpha = 0.42f)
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
    val provider = LocalUiSurfaceProvider.current
    val activeTokens = LocalUiSkinTokens.current
    val tokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(provider, night, palette) {
            provider.resolveTokens(night = night, palette = palette)
        }
    }
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val divider = tokens.colors.divider
    val cardShape = tokens.shapes.card

    PocketBottomSheetHost(
        onDismiss = onDismiss,
        spec = UiBottomSheetSpec(
            cornerRadius = tokens.shapes.sheetTopCorner,
            contentColor = inkMain,
            animateEntrance = !LocalReduceMotion.current,
            windowBlur = provider.supportsLiveBackdrop,
        ),
        tokens = tokens,
        provider = provider,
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
                Text(
                    text = stringResource(R.string.chat_fixture_title),
                    fontSize = 17.5.sp,
                    fontFamily = tokens.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = inkMain,
                    modifier = Modifier.weight(1f)
                )
                PocketSheetCloseButton(
                    onClick = onDismiss,
                    contentDescription = stringResource(R.string.common_close_panel),
                    tokens = tokens,
                    provider = provider,
                )
            }
            Text(stringResource(R.string.chat_fixture_subtitle), fontSize = 12.sp, color = inkSub)
            Spacer(Modifier.height(2.dp))
            WorkbenchModels.FixtureScenario.entries.forEach { sc ->
                val selected = current == sc
                Surface(
                    shape = cardShape,
                    color = if (selected) tokens.colors.softTint(accent) else tokens.colors.cardBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(if (selected) 1.2.dp else 0.85.dp, if (selected) accent else divider, cardShape)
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
