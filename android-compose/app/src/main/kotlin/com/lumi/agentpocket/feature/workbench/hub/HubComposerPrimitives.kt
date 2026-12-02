package com.lumi.agentpocket

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun HubComposerHeader(
    title: String,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    badgeText: String? = null,
    badgeColor: Color = DreamColors.Warn,
    badgeMonospace: Boolean = false,
    showClear: Boolean = false,
    onClear: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val pillShape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.weight(1f)) {
                Text(title, fontSize = 18.sp, lineHeight = 23.sp, letterSpacing = (-0.2).sp, fontFamily = if (theme.paper) FontFamily.Serif else FontFamily.Default, fontWeight = FontWeight.Bold, color = theme.inkMain, maxLines = 1)
                if (!badgeText.isNullOrBlank()) HubTagPill(badgeText, badgeColor, night, monospace = badgeMonospace)
            }
            if (showClear) {
                Box(
                    Modifier.clip(pillShape).background(if (theme.paper) JournalPaper.card(night) else theme.pillIdleBg)
                        .border(0.75.dp, theme.edge, pillShape).clickable(onClick = onClear).padding(horizontal = 9.5.dp, vertical = 5.dp)
                ) { Text(stringResource(R.string.common_clear), fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = theme.inkSub, maxLines = 1, softWrap = false) }
                Spacer(Modifier.width(7.dp))
            }
            AdaptiveSheetCloseButton(night = night, inkMain = theme.inkMain, onClick = onDismiss)
        }
        if (theme.paper) JournalEditorialRule(night = night)
    }
}

@Composable
internal fun HubComposerTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 13.5.sp,
    fontWeight: FontWeight = FontWeight.Normal,
    fontFamily: FontFamily = FontFamily.Default,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6
) {
    val textStyle = TextStyle(
        color = theme.inkMain,
        fontSize = fontSize,
        fontWeight = fontWeight,
        fontFamily = fontFamily,
        lineHeight = (fontSize.value + 6f).sp
    )
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        textStyle = textStyle,
        cursorBrush = SolidColor(theme.accent),
        modifier = modifier,
        decorationBox = { innerTextField ->
            Box(modifier = Modifier.fillMaxWidth()) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = textStyle.copy(color = theme.inkSub.copy(alpha = if (night) 0.56f else 0.60f), fontWeight = FontWeight.Normal),
                        maxLines = if (singleLine) 1 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                innerTextField()
            }
        }
    )
}

internal data class IssueUploadSlot(
    val slotId: String,
    val name: String,
    val uploading: Boolean = true,
    val progress: Int = 0,
    val error: String = ""
)

@Composable
private fun AttachmentChip(
    label: String,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    onPreview: (() -> Unit)? = null,
    onRemove: () -> Unit,
    leading: @Composable () -> Unit = {}
) {
    val shape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val previewLabel = stringResource(R.string.hub_composer_cd_preview_attachment)
    val removeDesc = stringResource(R.string.hub_composer_cd_remove_attachment, label)
    Row(
        modifier = Modifier.height(34.dp).clip(shape)
            .background(if (theme.paper) JournalPaper.inset(night) else theme.pillIdleBg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier.fillMaxHeight()
                .then(if (onPreview == null) Modifier else Modifier.clickable(onClickLabel = previewLabel, onClick = onPreview))
                .padding(start = 7.dp, end = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            leading()
            Text(label, Modifier.widthIn(max = 88.dp), color = theme.inkMain, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(34.dp).clickable(onClick = onRemove), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Close, removeDesc, tint = theme.inkMain, modifier = Modifier.size(15.dp))
        }
    }
}

@Composable
private fun AttachmentThumbnail(att: BacklogModels.IssueDraftAttachment, store: PocketStore, theme: AdaptiveSheetTokens) {
    val ctx = LocalContext.current
    val url = "/api/attachments/${att.serverId}?thumb=1"
    val bmp by produceState<Bitmap?>(PocketAttachmentClient.getCachedBitmap(url, 96), url, store) {
        value = value ?: withContext(Dispatchers.IO) {
            runCatching { PocketAttachmentClient.fetchBitmap(ctx, store, url, 96) }.getOrNull()
        }
    }
    Box(Modifier.size(24.dp).clip(RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
        val image = bmp
        if (image != null) {
            Image(image.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(stringResource(R.string.hub_composer_img_fallback), color = theme.inkSub, fontSize = 11.sp)
        }
    }
}

@Composable
private fun AttachmentPicker(label: String, theme: AdaptiveSheetTokens, onClick: () -> Unit) {
    val shape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    Box(
        Modifier.height(34.dp).clip(shape).border(0.75.dp, theme.edge, shape)
            .clickable(onClick = onClick).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = theme.inkMain, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
internal fun HubInlineAttachmentBar(
    readyAttachments: List<BacklogModels.IssueDraftAttachment>,
    inFlightUploads: List<IssueUploadSlot>,
    store: PocketStore,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    onPickImage: () -> Unit,
    onPickFile: () -> Unit,
    onRemoveReady: (String) -> Unit,
    onDismissSlot: (String) -> Unit,
    onPreviewAttachment: (SharedAttachment) -> Unit
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        item { AttachmentPicker(stringResource(R.string.hub_composer_add_image), theme, onPickImage) }
        item { AttachmentPicker(stringResource(R.string.hub_composer_add_file), theme, onPickFile) }
        items(readyAttachments, key = { "ready:${it.serverId}" }) { att ->
            AttachmentChip(
                label = att.name, theme = theme, night = night,
                onPreview = {
                    onPreviewAttachment(SharedAttachment(att.name, "/api/attachments/${att.serverId}",
                        att.mimeType.ifBlank { BacklogModels.guessMimeTypeFromName(att.name, att.isImage) }))
                },
                onRemove = { onRemoveReady(att.serverId) }
            ) {
                if (att.isImage) AttachmentThumbnail(att, store, theme)
            }
        }
        items(inFlightUploads, key = { "slot:${it.slotId}" }) { slot ->
            AttachmentChip(
                label = if (slot.uploading) "${slot.progress}%" else slot.error.ifBlank { slot.name },
                theme = theme, night = night,
                onRemove = { onDismissSlot(slot.slotId) }
            ) {
                if (slot.uploading) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = theme.accent)
                }
            }
        }
    }
}

@Composable
internal fun HubComposerActionBar(
    secondaryLabel: String,
    primaryLabel: String,
    primaryEnabled: Boolean,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    onSecondary: () -> Unit,
    onPrimary: () -> Unit
) {
    val pillShape = if (theme.paper) RoundedCornerShape(8.dp) else ContinuousCapsule
    val secondaryBg = if (theme.paper) JournalPaper.card(night) else theme.pillIdleBg
    val disabledBg = when {
        theme.paper -> JournalPaper.inset(night)
        night -> Color.White.copy(alpha = 0.08f)
        else -> theme.inkMain.copy(alpha = 0.08f)
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.weight(0.34f).height(44.dp).clip(pillShape).background(secondaryBg).border(0.85.dp, theme.edge, pillShape).clickable(onClick = onSecondary)
        ) { Text(secondaryLabel, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = theme.inkMain, maxLines = 1) }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .weight(0.66f)
                .height(44.dp)
                .clip(pillShape)
                .background(if (primaryEnabled) theme.accent else disabledBg)
                .border(0.85.dp, if (primaryEnabled) Color.Transparent else theme.edge.copy(alpha = 0.7f), pillShape)
                .clickable(enabled = primaryEnabled, onClick = onPrimary)
        ) {
            Text(
                text = primaryLabel,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = when {
                    !primaryEnabled -> theme.inkSub.copy(alpha = 0.60f)
                    theme.paper -> JournalPaper.onSeal(night)
                    else -> Color.White
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Single-row compact horizontal scrollable attribute capsule strip sitting directly above the action bar.
 * Frees 60%+ of sheet height for uninterrupted title/body writing and eliminates wrapped form labels.
 */
@Composable
internal fun HubComposerMetaBar(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

internal data class HubMetaMenuOption(
    val key: String,
    val label: String,
    val selected: Boolean = false,
    val tint: Color? = null,
    val monospace: Boolean = false
)

@Composable
internal fun HubComposerMetaDropdownPill(
    label: String,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    palette: String,
    accentColor: Color? = null,
    active: Boolean = false,
    monospace: Boolean = false,
    options: List<HubMetaMenuOption>,
    extraActionLabel: String? = null,
    onExtraAction: (() -> Unit)? = null,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val shape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val resolvedTint = accentColor ?: theme.accent
    val bg = when {
        active && theme.paper -> resolvedTint.copy(alpha = if (night) 0.22f else 0.12f)
        active -> resolvedTint.copy(alpha = if (night) 0.22f else 0.12f)
        theme.paper -> JournalPaper.card(night)
        night -> Color.White.copy(alpha = 0.07f)
        else -> Color.White.copy(alpha = 0.66f)
    }
    val borderColor = when {
        active -> resolvedTint.copy(alpha = if (night) 0.62f else 0.46f)
        theme.paper -> JournalPaper.rule(night)
        night -> Color.White.copy(alpha = 0.16f)
        else -> theme.inkMain.copy(alpha = 0.14f)
    }
    val textColor = when {
        active -> resolvedTint
        else -> theme.inkMain
    }

    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .heightIn(min = 32.dp)
                .clip(shape)
                .background(bg)
                .border(if (theme.paper) 0.9.dp else 0.8.dp, borderColor, shape)
                .clickable { expanded = true }
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                color = textColor,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = "▾",
                fontSize = 10.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = textColor.copy(alpha = 0.78f),
                maxLines = 1,
                softWrap = false
            )
        }
        AdaptiveDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            night = night,
            palette = palette,
            paper = theme.paper,
            accentOverride = theme.accent,
            minWidth = 152.dp,
            maxWidth = 224.dp
        ) {
            options.forEach { opt ->
                AdaptiveDropdownMenuItem(
                    label = opt.label,
                    tint = opt.tint,
                    emphasized = opt.selected,
                    trailing = if (opt.selected) {
                        {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = stringResource(R.string.hub_composer_cd_selected),
                                tint = opt.tint ?: theme.accent,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelect(opt.key)
                    }
                )
            }
            if (!extraActionLabel.isNullOrBlank() && onExtraAction != null) {
                AdaptiveDropdownMenuDivider()
                AdaptiveDropdownMenuItem(
                    label = extraActionLabel,
                    emphasized = true,
                    onClick = {
                        expanded = false
                        onExtraAction()
                    }
                )
            }
        }
    }
}

@Composable
internal fun HubComposerMetaTogglePill(
    label: String,
    checked: Boolean,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    accentColor: Color = theme.accent,
    onToggle: () -> Unit
) {
    val shape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val bg = when {
        checked -> accentColor.copy(alpha = if (night) 0.24f else 0.14f)
        theme.paper -> JournalPaper.card(night)
        night -> Color.White.copy(alpha = 0.07f)
        else -> Color.White.copy(alpha = 0.66f)
    }
    val borderColor = when {
        checked -> accentColor.copy(alpha = if (night) 0.66f else 0.50f)
        theme.paper -> JournalPaper.rule(night)
        night -> Color.White.copy(alpha = 0.16f)
        else -> theme.inkMain.copy(alpha = 0.14f)
    }
    val textColor = if (checked) accentColor else theme.inkSub
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .heightIn(min = 32.dp)
            .clip(shape)
            .background(bg)
            .border(if (theme.paper) 0.9.dp else 0.8.dp, borderColor, shape)
            .clickable(onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (checked) accentColor else theme.inkSub.copy(alpha = 0.42f))
        )
        Text(
            text = label,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
internal fun HubComposerCustomInputDialog(
    title: String,
    placeholder: String,
    initialValue: String,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    monospace: Boolean = false,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember(initialValue) { mutableStateOf(initialValue) }
    val fieldShape = if (theme.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(12.dp)
    LocalizedAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(fieldShape)
                    .background(if (theme.paper) JournalPaper.inset(night) else DreamColors.glassInset(night))
                    .border(0.85.dp, theme.edge, fieldShape)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                HubComposerTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = placeholder,
                    theme = theme,
                    night = night,
                    fontSize = 13.5.sp,
                    fontFamily = if (monospace && draft.isNotEmpty()) FontFamily.Monospace else FontFamily.Default,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(draft.trim()) }) {
                Text(stringResource(R.string.common_confirm), color = theme.accent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}
