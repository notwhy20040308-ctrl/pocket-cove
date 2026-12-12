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
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun HubComposerHeader(
    title: String,
    theme: UiSkinTokens,
    night: Boolean,
    badgeText: String? = null,
    badgeColor: Color = Color.Unspecified,
    badgeMonospace: Boolean = false,
    showClear: Boolean = false,
    onClear: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = theme
    val resolvedBadgeColor = if (badgeColor == Color.Unspecified) skinTokens.colors.warn else badgeColor
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.weight(1f)) {
                Text(title, fontSize = 18.sp, lineHeight = 23.sp, letterSpacing = (-0.2).sp, fontFamily = skinTokens.typography.titleFont, fontWeight = FontWeight.Bold, color = skinTokens.colors.inkPrimary, maxLines = 1)
                if (!badgeText.isNullOrBlank()) HubTagPill(badgeText, resolvedBadgeColor, night, monospace = badgeMonospace, tokens = theme)
            }
            if (showClear) {
                val clearMod = with(surfaceProvider) {
                    Modifier
                        .controlPillSurface(
                            tokens = skinTokens,
                            shape = skinTokens.shapes.chip,
                            active = false,
                            tint = skinTokens.colors.accent,
                        )
                        .clickable(onClick = onClear)
                        .padding(horizontal = 9.5.dp, vertical = 5.dp)
                }
                Box(clearMod) { Text(stringResource(R.string.common_clear), fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = skinTokens.colors.inkSecondary, maxLines = 1, softWrap = false) }
                Spacer(Modifier.width(7.dp))
            }
            PocketSheetCloseButton(
                onClick = onDismiss,
                contentDescription = stringResource(R.string.common_close_panel),
                tokens = skinTokens,
                provider = surfaceProvider,
            )
        }
        if (skinTokens.capabilities.showEditorialDoubleRules) surfaceProvider.ChromeDivider(skinTokens)
    }
}

@Composable
internal fun HubComposerTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    theme: UiSkinTokens,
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
        color = theme.colors.inkPrimary,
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
        cursorBrush = SolidColor(theme.colors.accent),
        modifier = modifier,
        decorationBox = { innerTextField ->
            Box(modifier = Modifier.fillMaxWidth()) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = textStyle.copy(color = theme.colors.inkSecondary.copy(alpha = if (night) 0.56f else 0.60f), fontWeight = FontWeight.Normal),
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
    theme: UiSkinTokens,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    onPreview: (() -> Unit)? = null,
    onRemove: () -> Unit,
    leading: @Composable () -> Unit = {}
) {
    val skinTokens = theme
    val shape = skinTokens.shapes.chip
    val previewLabel = stringResource(R.string.hub_composer_cd_preview_attachment)
    val removeDesc = stringResource(R.string.hub_composer_cd_remove_attachment, label)
    Row(
        modifier = Modifier.height(34.dp).clip(shape)
            .background(skinTokens.colors.insetBg),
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
            Text(label, Modifier.widthIn(max = 88.dp), color = skinTokens.colors.inkPrimary, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(34.dp).clickable(onClick = onRemove), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Close, removeDesc, tint = skinTokens.colors.inkPrimary, modifier = Modifier.size(15.dp))
        }
    }
}

@Composable
private fun AttachmentThumbnail(att: BacklogModels.IssueDraftAttachment, store: PocketStore, theme: UiSkinTokens) {
    val ctx = LocalContext.current
    val url = "/api/attachments/${att.serverId}?thumb=1"
    var bmp by remember(store.hostId, url) { mutableStateOf<Bitmap?>(PocketAttachmentClient.getCachedBitmap(store.hostId, url, 96)) }
    LaunchedEffect(store.hostId, url) {
        if (bmp == null) bmp = withContext(Dispatchers.IO) {
            runCatching { PocketAttachmentClient.fetchBitmap(ctx, store, url, 96) }.getOrNull()
        }
    }
    Box(Modifier.size(24.dp).clip(RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
        val image = bmp
        if (image != null) {
            Image(image.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(stringResource(R.string.hub_composer_img_fallback), color = theme.colors.inkSecondary, fontSize = 11.sp)
        }
    }
}

@Composable
private fun AttachmentPicker(label: String, theme: UiSkinTokens, onClick: () -> Unit) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = theme
    val pickerMod = with(surfaceProvider) {
        Modifier
            .height(34.dp)
            .controlPillSurface(
                tokens = skinTokens,
                shape = skinTokens.shapes.chip,
                active = false,
                tint = skinTokens.colors.accent,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp)
    }
    Box(
        pickerMod,
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = skinTokens.colors.inkPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
internal fun HubInlineAttachmentBar(
    readyAttachments: List<BacklogModels.IssueDraftAttachment>,
    inFlightUploads: List<IssueUploadSlot>,
    store: PocketStore,
    night: Boolean,
    theme: UiSkinTokens,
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
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = theme.colors.accent)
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
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    theme: UiSkinTokens,
    onSecondary: () -> Unit,
    onPrimary: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = theme
    val pillShape = skinTokens.shapes.chip
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val secondaryMod = with(surfaceProvider) {
            Modifier
                .weight(0.34f)
                .height(44.dp)
                .controlPillSurface(
                    tokens = skinTokens,
                    shape = pillShape,
                    active = false,
                    tint = skinTokens.colors.accent,
                )
                .clickable(onClick = onSecondary)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = secondaryMod
        ) { Text(secondaryLabel, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = skinTokens.colors.inkPrimary, maxLines = 1) }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .weight(0.66f)
                .height(44.dp)
                .clip(pillShape)
                .background(if (primaryEnabled) skinTokens.colors.accent else skinTokens.colors.insetBg)
                .border(0.85.dp, if (primaryEnabled) Color.Transparent else skinTokens.colors.divider.copy(alpha = 0.7f), pillShape)
                .clickable(enabled = primaryEnabled, onClick = onPrimary)
        ) {
            Text(
                text = primaryLabel,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = if (primaryEnabled) skinTokens.colors.onAccent else skinTokens.colors.inkSecondary.copy(alpha = 0.60f),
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
    theme: UiSkinTokens,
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
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = theme
    val resolvedTint = accentColor ?: skinTokens.colors.accent
    val textColor = if (active) resolvedTint else skinTokens.colors.inkPrimary
    val pillMod = with(surfaceProvider) {
        Modifier
            .heightIn(min = 32.dp)
            .controlPillSurface(
                tokens = skinTokens,
                shape = skinTokens.shapes.chip,
                active = active,
                tint = resolvedTint,
            )
            .clickable { expanded = true }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    }

    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = pillMod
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
            accentOverride = theme.colors.accent,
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
                                tint = opt.tint ?: theme.colors.accent,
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
    theme: UiSkinTokens,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    accentColor: Color = theme.colors.accent,
    onToggle: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = theme
    val textColor = if (checked) accentColor else skinTokens.colors.inkSecondary
    val pillMod = with(surfaceProvider) {
        Modifier
            .heightIn(min = 32.dp)
            .controlPillSurface(
                tokens = skinTokens,
                shape = skinTokens.shapes.chip,
                active = checked,
                tint = accentColor,
            )
            .clickable(onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = pillMod
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (checked) accentColor else skinTokens.colors.inkSecondary.copy(alpha = 0.42f))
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
    theme: UiSkinTokens,
    night: Boolean,
    monospace: Boolean = false,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember(initialValue) { mutableStateOf(initialValue) }
    val skinTokens = theme
    val fieldShape = skinTokens.shapes.input
    LocalizedAlertDialog(
        onDismissRequest = onDismiss,
        shape = skinTokens.shapes.dialog,
        title = { Text(title, fontSize = 16.sp, fontFamily = skinTokens.typography.titleFont, fontWeight = FontWeight.Bold) },
        text = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(fieldShape)
                    .background(skinTokens.colors.insetBg)
                    .border(0.85.dp, skinTokens.colors.divider, fieldShape)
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
                Text(stringResource(R.string.common_confirm), color = theme.colors.accent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}
