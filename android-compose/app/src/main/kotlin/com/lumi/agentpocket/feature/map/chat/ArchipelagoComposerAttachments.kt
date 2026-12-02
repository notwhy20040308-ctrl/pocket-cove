package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

@Composable
internal fun ComposerBanner.previewLabel(night: Boolean, primaryInk: Color): AnnotatedString {
    val time = PocketModels.shortTime(turn.createdAt).ifBlank { stringResource(R.string.chat_banner_prev_fallback) }
    val prefix = when (kind) {
        ComposerBannerKind.QUOTE -> stringResource(R.string.chat_banner_quote_prefix, time)
        ComposerBannerKind.INPLACE_EDIT -> stringResource(R.string.chat_banner_inplace_edit_prefix, time)
        ComposerBannerKind.RE_EDIT -> return AnnotatedString(
            if (turn.status == "cancelled") stringResource(R.string.chat_banner_reedit_cancelled)
            else stringResource(R.string.chat_banner_reedit_time, time)
        )
    }
    val snippet = rememberPreviewMarkdown(PocketModels.truncate(turn.fullText, 28), night, primaryInk)
    return remember(prefix, snippet) { AnnotatedString(prefix) + snippet }
}

@Composable
internal fun ColumnScope.ComposerDraftBanner(
    continuity: ChatContinuity,
    canInPlaceEdit: Boolean,
    activeBanner: ComposerBanner?,
    night: Boolean,
    palette: String = LocalThemePalette.current,
    inkMain: Color,
    accent: Color,
) {
    val paper = LocalChatSurfaces.current.isPaperSurface
    AnimatedVisibility(visible = activeBanner != null) {
        activeBanner?.let { banner ->
            val label = banner.previewLabel(night, inkMain)
            val bannerShape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(16.dp)
            val bannerMod = if (paper) {
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
                    .clip(bannerShape)
                    .background(accent.copy(alpha = if (night) 0.18f else 0.10f))
                    .border(0.8.dp, accent.copy(alpha = 0.28f), bannerShape)
            } else {
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
                    .liquidGlassTier(
                        tier = GlassMaterialTier.FLOATING_ISLAND,
                        shape = bannerShape,
                        night = night,
                        palette = palette,
                        tint = accent,
                        surfaceCore = resolveComposerFloatingSurfaceCore(night, palette, accent),
                        elevation = if (night) 6.dp else 5.dp
                    )
                    .composerTopSpecularRim(bannerShape, night, accent)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = bannerMod.padding(horizontal = 11.dp, vertical = 7.dp)
            ) {
                Text(
                    text = label,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (canInPlaceEdit && banner.kind != ComposerBannerKind.QUOTE &&
                        banner.turn.status !in setOf("rejected", "cancelled")) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(ContinuousCapsule)
                            .background(DreamColors.glassPillActive(night))
                            .clickable {
                                val nextKind = if (banner.kind == ComposerBannerKind.INPLACE_EDIT) ComposerBannerKind.RE_EDIT else ComposerBannerKind.INPLACE_EDIT
                                continuity.composerBanner.value = banner.copy(kind = nextKind)
                            }
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = stringResource(
                                if (banner.kind == ComposerBannerKind.INPLACE_EDIT) R.string.chat_banner_switch_to_new
                                else R.string.chat_banner_switch_to_inplace
                            ),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = inkMain
                        )
                    }
                }
                val cancelBannerDesc = stringResource(R.string.chat_banner_cancel_desc)
                val cancelDesc = stringResource(R.string.common_cancel)
                IconButton(
                    onClick = { continuity.composerBanner.value = null },
                    modifier = Modifier.size(22.dp).semantics { contentDescription = cancelBannerDesc }
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = cancelDesc, tint = accent, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

@Composable
internal fun ComposerAttachments(
    attachments: List<ComposerAttachment>,
    onRetryAttachment: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    night: Boolean = false,
    palette: String = LocalThemePalette.current,
    inkMain: Color = MaterialTheme.colorScheme.onSurface,
    inkSub: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    val tokens = rememberAdaptiveSheetTokens(night = night, palette = palette)
    val paper = tokens.paper
    var previewingId by remember { mutableStateOf<String?>(null) }
    val previewingAttachment = remember(attachments, previewingId) {
        previewingId?.let { id -> attachments.firstOrNull { it.localId == id && it.supportsImagePreview } }
    }

    if (attachments.isNotEmpty()) {
        val cardShape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(15.dp)
        val thumbShape = if (paper) RoundedCornerShape(4.dp) else ContinuousRoundedRectangle(9.dp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
            items(attachments, key = { it.localId }) { att ->
                val chipTint = if (att.state == "error") DreamColors.Danger else accent
                val cardBg = when {
                    att.state == "error" -> DreamColors.Danger.copy(alpha = if (night) 0.22f else 0.12f)
                    paper -> JournalPaper.note(night)
                    else -> resolveComposerFloatingSurfaceCore(night, palette, chipTint)
                }
                val cardBorder = when {
                    att.state == "error" -> DreamColors.Danger.copy(alpha = if (night) 0.48f else 0.36f)
                    paper -> tokens.edge
                    night -> Color.White.copy(alpha = 0.16f)
                    else -> Color.White.copy(alpha = 0.84f)
                }
                val titleColor = if (paper) tokens.inkMain else inkMain
                val subColor = if (paper) tokens.inkSub else inkSub
                val chipMod = if (paper) {
                    Modifier
                        .clip(cardShape)
                        .background(cardBg)
                        .border(0.75.dp, cardBorder, cardShape)
                } else {
                    Modifier
                        .liquidGlassTier(
                            tier = GlassMaterialTier.FLOATING_GEM,
                            shape = cardShape,
                            night = night,
                            palette = palette,
                            tint = chipTint,
                            surfaceCore = cardBg,
                            elevation = if (night) 5.dp else 4.dp
                        )
                        .composerTopSpecularRim(cardShape, night, chipTint)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = chipMod
                        .padding(start = 6.dp, end = 4.dp, top = 5.dp, bottom = 5.dp)
                ) {
                    val canPreview = att.supportsImagePreview
                    val previewImageDesc = stringResource(R.string.chat_attachment_preview_image_desc, att.name)
                    val retryUploadDesc = stringResource(R.string.chat_attachment_retry_upload_desc)
                    val removeAttachmentDesc = stringResource(R.string.chat_attachment_remove_desc)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(if (paper) RoundedCornerShape(4.dp) else ContinuousRoundedRectangle(10.dp))
                            .then(
                                if (canPreview) {
                                    Modifier
                                        .semantics { contentDescription = previewImageDesc }
                                        .clickable { previewingId = att.localId }
                                } else {
                                    Modifier
                                }
                            )
                            .padding(horizontal = 2.dp, vertical = 1.dp)
                    ) {
                        if (att.previewThumb != null) {
                            Image(
                                bitmap = att.previewThumb.asImageBitmap(),
                                contentDescription = att.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(thumbShape)
                                    .border(0.6.dp, cardBorder, thumbShape)
                            )
                            Spacer(Modifier.width(7.dp))
                        } else if (att.state == "uploading") {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = accent
                            )
                            Spacer(Modifier.width(7.dp))
                        }
                        Column {
                            Text(
                                text = att.name,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = titleColor,
                                maxLines = 1,
                                modifier = Modifier.widthIn(max = 116.dp),
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = ComposerAttachmentPreviewPolicy.localizedStatusBadgeText(att.state, att.uploadProgress, att.error),
                                fontSize = 10.sp,
                                color = if (att.state == "error") DreamColors.Danger
                                else if (att.state == "ready") DreamColors.Live
                                else subColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (att.state == "error") {
                        Spacer(Modifier.width(4.dp))
                        Box(
                            modifier = Modifier
                                .clip(if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule)
                                .background(DreamColors.Danger.copy(alpha = 0.18f))
                                .semantics { contentDescription = retryUploadDesc }
                                .clickable { onRetryAttachment(att.localId) }
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                stringResource(R.string.common_retry),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = DreamColors.Danger
                            )
                        }
                    }
                    IconButton(
                        onClick = { onRemoveAttachment(att.localId) },
                        modifier = Modifier.size(24.dp).semantics { contentDescription = removeAttachmentDesc }
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = removeAttachmentDesc, tint = subColor, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }

    previewingAttachment?.let { target ->
        ComposerImagePreviewDialog(
            attachment = target,
            onDismiss = { previewingId = null }
        )
    }
}
