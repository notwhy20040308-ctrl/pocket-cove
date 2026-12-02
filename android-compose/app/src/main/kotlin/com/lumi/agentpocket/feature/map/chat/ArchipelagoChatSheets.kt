package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R

@Composable
internal fun ArchipelagoModelSheets(
    state: ChatProjection,
    continuity: ChatContinuity,
    onFetchModelSettings: () -> Unit,
    onSaveModelSettings: (String, String, (Boolean) -> Unit) -> Unit,
    onRefreshStatus: () -> Unit,
    onFetchSessionTelemetry: (String, Boolean) -> Unit,
    onLoadMoreTelemetrySteps: () -> Unit,
    onSelectFixtureScenario: (WorkbenchModels.FixtureScenario) -> Unit,
    onToast: (String) -> Unit,
    hasModelSettings: Boolean,
) {
    val night = state.nightMode
    val palette = state.themePalette
    var showModelSettingsSheet by continuity.showModelSettingsSheet
    var showQuickModelSheet by continuity.showQuickModelSheet

    if (showQuickModelSheet) {
        QuickModelThinkingSheet(
            state = state,
            night = night,
            palette = palette,
            onFetchModelSettings = onFetchModelSettings,
            onSaveModelSettings = onSaveModelSettings,
            onDismiss = { showQuickModelSheet = false }
        )
    }

    // Unified Model, Thinking Effort, Account Quota & Session Context Sheet
    if (showModelSettingsSheet) {
        UnifiedModelQuotaContextSheet(
            state = state,
            hasModelSettings = hasModelSettings,
            night = night,
            palette = palette,
            onFetchModelSettings = onFetchModelSettings,
            onSaveModelSettings = onSaveModelSettings,
            onRefreshStatus = onRefreshStatus,
            onFetchSessionTelemetry = onFetchSessionTelemetry,
            onLoadMoreTelemetrySteps = onLoadMoreTelemetrySteps,
            onSelectFixtureScenario = onSelectFixtureScenario,
            onToast = onToast,
            onDismiss = { showModelSettingsSheet = false }
        )
    }
}

@Composable
internal fun ArchipelagoDraftSheets(
    state: ChatProjection,
    continuity: ChatContinuity,
    onPickAttachment: (Boolean) -> Unit,
    onRetryAttachment: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onDraftEditor: (Boolean) -> Unit,
    onUpdateDraft: (String) -> Unit,
    sendMode: WorkbenchModels.SendActionKind,
    selectSendMode: (WorkbenchModels.SendActionKind) -> Unit,
    submitDraft: (String, WorkbenchModels.SendActionKind) -> Boolean,
    allowsAttachments: Boolean,
) {
    val night = state.nightMode
    val palette = state.themePalette
    val inkMain = DreamColors.inkPrimary(night, palette)
    val controls = state.sendControls
    var showAttachSheet by continuity.showAttachSheet
    val showLongEditor by continuity.showLongEditor
    val sessionSending = state.sending

    // Full-screen Long-Text + Attachment Draft Editor Sheet
    if (showLongEditor) {
        FullScreenDraftEditorSheet(
            continuity = continuity,
            draft = state.activeDraft,
            controls = controls,
            sendMode = sendMode,
            onSendModeChange = {
                selectSendMode(it)
            },
            pendingAttachments = if (allowsAttachments) state.pendingAttachments else emptyList(),
            sending = sessionSending,
            night = night,
            palette = palette,
            onDraftChange = onUpdateDraft,
            onPickImage = if (allowsAttachments) { { onPickAttachment(true) } } else null,
            onPickFile = if (allowsAttachments) { { onPickAttachment(false) } } else null,
            onRetryAttachment = onRetryAttachment,
            onRemoveAttachment = onRemoveAttachment,
            onSendAction = { actionKind ->
                if (submitDraft(state.activeDraft.text, actionKind)) {
                    onDraftEditor(false)
                }
            },
            onDismiss = { onDraftEditor(false) }
        )
    }

    if (showAttachSheet && allowsAttachments) {
        val accent = DreamColors.themeAccent(palette, night)
        val inkSub = DreamColors.inkSecondary(night, palette)
        StableGlassBottomSheet(
            onDismissRequest = { showAttachSheet = false },
            night = night,
            palette = palette,
            cornerRadius = 26.dp,
            preset = GlassSheetPreset.LIGHT_ACTION
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 18.dp).padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.chat_attach_sheet_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = inkMain,
                        modifier = Modifier.weight(1f)
                    )
                    SheetCloseButton(night = night, inkMain = inkMain, onClick = { showAttachSheet = false })
                }
                GlassAttachActionRow(
                    isImage = true,
                    label = stringResource(R.string.chat_attach_pick_image),
                    night = night,
                    accent = accent,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = {
                        showAttachSheet = false
                        onPickAttachment(true)
                    }
                )
                GlassAttachActionRow(
                    isImage = false,
                    label = stringResource(R.string.chat_attach_pick_file),
                    night = night,
                    accent = accent,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = {
                        showAttachSheet = false
                        onPickAttachment(false)
                    }
                )
            }
        }
    }
}

@Composable
private fun GlassAttachActionRow(
    isImage: Boolean,
    label: String,
    night: Boolean,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    onClick: () -> Unit
) {
    val rowShape = ContinuousRoundedRectangle(16.dp)
    val rowFill = if (night) Color.White.copy(alpha = 0.065f) else Color.White.copy(alpha = 0.44f)
    val rowBorder = if (night) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.72f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(rowFill)
            .border(0.75.dp, rowBorder, rowShape)
            .glassTouchLumen(shape = rowShape, night = night, accent = accent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 14.dp)
    ) {
        Canvas(modifier = Modifier.size(20.dp)) {
            val sw = 1.65.dp.toPx()
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val w = size.width
            val h = size.height
            if (isImage) {
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(w * 0.12f, h * 0.16f),
                    size = Size(w * 0.76f, h * 0.68f),
                    cornerRadius = CornerRadius(3.dp.toPx()),
                    style = stroke
                )
                drawCircle(color = accent, radius = 1.4.dp.toPx(), center = Offset(w * 0.34f, h * 0.36f))
                val mountain = Path().apply {
                    moveTo(w * 0.18f, h * 0.72f)
                    lineTo(w * 0.44f, h * 0.48f)
                    lineTo(w * 0.60f, h * 0.63f)
                    lineTo(w * 0.72f, h * 0.52f)
                    lineTo(w * 0.84f, h * 0.72f)
                }
                drawPath(mountain, color = accent, style = stroke)
            } else {
                val doc = Path().apply {
                    moveTo(w * 0.24f, h * 0.12f)
                    lineTo(w * 0.58f, h * 0.12f)
                    lineTo(w * 0.78f, h * 0.32f)
                    lineTo(w * 0.78f, h * 0.88f)
                    lineTo(w * 0.24f, h * 0.88f)
                    close()
                }
                drawPath(doc, color = accent, style = stroke)
                val fold = Path().apply {
                    moveTo(w * 0.58f, h * 0.12f)
                    lineTo(w * 0.58f, h * 0.32f)
                    lineTo(w * 0.78f, h * 0.32f)
                }
                drawPath(fold, color = accent, style = stroke)
            }
        }
        Text(
            text = label,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = inkMain,
            modifier = Modifier.weight(1f)
        )
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = inkSub.copy(alpha = 0.72f),
            modifier = Modifier.size(18.dp)
        )
    }
}
