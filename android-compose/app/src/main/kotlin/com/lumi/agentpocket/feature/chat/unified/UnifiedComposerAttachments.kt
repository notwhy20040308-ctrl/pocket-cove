package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

private const val UNIFIED_ATTACHMENT_MIN_HIT_DP = 44

/**
 * Single-copy draft quote / edit / re-edit banner driven by [LocalUiSkinTokens] and [LocalUiSurfaceProvider].
 */
@Composable
internal fun ColumnScope.UnifiedComposerDraftBanner(
    continuity: ChatContinuity,
    canInPlaceEdit: Boolean,
    activeBanner: ComposerBanner?,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val inkMain = tokens.colors.inkPrimary

    AnimatedVisibility(visible = activeBanner != null) {
        activeBanner?.let { banner ->
            val bannerAccent = if (banner.kind == ComposerBannerKind.QUOTE) tokens.colors.accent else tokens.colors.sealAccent
            val label = banner.previewLabel(tokens.night, inkMain)
            val cancelBannerDesc = stringResource(R.string.chat_banner_cancel_desc)
            val cancelDesc = stringResource(R.string.common_cancel)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
                    .heightIn(min = UNIFIED_ATTACHMENT_MIN_HIT_DP.dp)
                    .let { mod ->
                        with(provider) {
                            mod.floatingOverlaySurface(
                                tokens = tokens,
                                tint = bannerAccent,
                                shape = tokens.shapes.input,
                            )
                        }
                    }
                    .padding(start = 11.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Text(
                    text = label,
                    fontSize = 11.5.sp,
                    fontFamily = tokens.typography.metaFont,
                    fontWeight = FontWeight.SemiBold,
                    color = if (banner.kind == ComposerBannerKind.QUOTE && !tokens.capabilities.floatingChrome) inkMain else bannerAccent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (canInPlaceEdit && banner.kind != ComposerBannerKind.QUOTE &&
                    banner.turn.status !in setOf("rejected", "cancelled")
                ) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .heightIn(min = UNIFIED_ATTACHMENT_MIN_HIT_DP.dp)
                            .clickable {
                                val nextKind = if (banner.kind == ComposerBannerKind.INPLACE_EDIT) {
                                    ComposerBannerKind.RE_EDIT
                                } else {
                                    ComposerBannerKind.INPLACE_EDIT
                                }
                                continuity.composerBanner.value = banner.copy(kind = nextKind)
                            },
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(tokens.shapes.chip)
                                .let { mod ->
                                    with(provider) {
                                        mod.chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = false)
                                    }
                                }
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    if (banner.kind == ComposerBannerKind.INPLACE_EDIT) {
                                        R.string.chat_banner_switch_to_new
                                    } else {
                                        R.string.chat_banner_switch_to_inplace
                                    },
                                ),
                                fontSize = 10.sp,
                                fontFamily = tokens.typography.metaFont,
                                fontWeight = FontWeight.Bold,
                                color = inkMain,
                            )
                        }
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(UNIFIED_ATTACHMENT_MIN_HIT_DP.dp)
                        .semantics { contentDescription = cancelBannerDesc }
                        .clickable { continuity.composerBanner.value = null },
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(26.dp)
                            .clip(tokens.shapes.control)
                            .let { mod -> with(provider) { mod.toolbarButtonSurface(tokens, active = false) } },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = cancelDesc,
                            tint = bannerAccent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Single-copy horizontal attachment chip strip driven by [LocalUiSkinTokens] and [LocalUiSurfaceProvider].
 */
@Composable
internal fun UnifiedComposerAttachmentStrip(
    attachments: List<ComposerAttachment>,
    onRetryAttachment: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val dangerColor = tokens.colors.danger

    var previewingId by remember { mutableStateOf<String?>(null) }
    val previewingAttachment = remember(attachments, previewingId) {
        previewingId?.let { id -> attachments.firstOrNull { it.localId == id && it.supportsImagePreview } }
    }

    if (attachments.isNotEmpty()) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            modifier = Modifier.padding(bottom = 2.dp),
        ) {
            items(attachments, key = { it.localId }) { att ->
                val isError = att.state == "error"
                val isReady = att.state == "ready"
                val previewImageDesc = stringResource(R.string.chat_attachment_preview_image_desc, att.name)
                val retryUploadDesc = stringResource(R.string.chat_attachment_retry_upload_desc)
                val removeAttachmentDesc = stringResource(R.string.chat_attachment_remove_desc)

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .heightIn(min = UNIFIED_ATTACHMENT_MIN_HIT_DP.dp)
                        .let { mod ->
                            with(provider) {
                                mod.floatingOverlaySurface(
                                    tokens = tokens,
                                    tint = if (isError) dangerColor else tokens.colors.accent,
                                    shape = tokens.shapes.input,
                                )
                            }
                        }
                        .padding(start = 6.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .heightIn(min = UNIFIED_ATTACHMENT_MIN_HIT_DP.dp)
                            .clip(tokens.shapes.chip)
                            .then(
                                if (att.supportsImagePreview) {
                                    Modifier
                                        .semantics { contentDescription = previewImageDesc }
                                        .clickable { previewingId = att.localId }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = 2.dp, vertical = 2.dp),
                    ) {
                        if (att.previewThumb != null) {
                            val thumbShape = RoundedCornerShape(8.dp)
                            Image(
                                bitmap = att.previewThumb.asImageBitmap(),
                                contentDescription = att.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(thumbShape)
                                    .border(0.6.dp, tokens.colors.divider, thumbShape),
                            )
                            Spacer(Modifier.width(7.dp))
                        } else if (att.state == "uploading") {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = tokens.colors.accent,
                            )
                            Spacer(Modifier.width(7.dp))
                        }
                        Column {
                            Text(
                                text = att.name,
                                fontSize = 11.5.sp,
                                fontFamily = tokens.typography.bodyFont,
                                fontWeight = FontWeight.Medium,
                                color = inkMain,
                                maxLines = 1,
                                modifier = Modifier.widthIn(max = 116.dp),
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = ComposerAttachmentPreviewPolicy.localizedStatusBadgeText(
                                    state = att.state,
                                    uploadProgress = att.uploadProgress,
                                    error = att.error,
                                ),
                                fontSize = 10.sp,
                                fontFamily = tokens.typography.metaFont,
                                color = when {
                                    isError -> dangerColor
                                    isReady -> tokens.colors.live
                                    else -> inkSub
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (isError) {
                        Spacer(Modifier.width(4.dp))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = UNIFIED_ATTACHMENT_MIN_HIT_DP.dp)
                                .semantics { contentDescription = retryUploadDesc }
                                .clickable { onRetryAttachment(att.localId) },
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(tokens.shapes.chip)
                                    .let { mod ->
                                        with(provider) {
                                            mod.chipSurface(tokens = tokens, tint = dangerColor, selected = true)
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.common_retry),
                                    fontSize = 10.5.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = FontWeight.Bold,
                                    color = dangerColor,
                                )
                            }
                        }
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(UNIFIED_ATTACHMENT_MIN_HIT_DP.dp)
                            .semantics { contentDescription = removeAttachmentDesc }
                            .clickable { onRemoveAttachment(att.localId) },
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(26.dp)
                                .clip(tokens.shapes.control)
                                .let { mod -> with(provider) { mod.toolbarButtonSurface(tokens, active = false) } },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = removeAttachmentDesc,
                                tint = inkSub,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    previewingAttachment?.let { target ->
        UnifiedComposerImagePreviewDialog(
            attachment = target,
            onDismiss = { previewingId = null },
        )
    }
}

/**
 * Unified entry point for pending attachment full-screen image preview across all skins.
 */
@Composable
internal fun UnifiedComposerImagePreviewDialog(
    attachment: ComposerAttachment,
    onDismiss: () -> Unit,
) {
    ComposerImagePreviewDialog(
        attachment = attachment,
        onDismiss = onDismiss,
    )
}

@Composable
internal fun ComposerBanner.previewLabel(
    night: Boolean,
    primaryInk: androidx.compose.ui.graphics.Color,
): androidx.compose.ui.text.AnnotatedString {
    val time = PocketModels.shortTime(turn.createdAt).ifBlank { stringResource(R.string.chat_banner_prev_fallback) }
    val prefix = when (kind) {
        ComposerBannerKind.QUOTE -> stringResource(R.string.chat_banner_quote_prefix, time)
        ComposerBannerKind.INPLACE_EDIT -> stringResource(R.string.chat_banner_inplace_edit_prefix, time)
        ComposerBannerKind.RE_EDIT -> return androidx.compose.ui.text.AnnotatedString(
            if (turn.status == "cancelled") stringResource(R.string.chat_banner_reedit_cancelled)
            else stringResource(R.string.chat_banner_reedit_time, time),
        )
    }
    val snippet = rememberPreviewMarkdown(PocketModels.truncate(turn.fullText, 28), night, primaryInk)
    return remember(prefix, snippet) {
        if (snippet.isEmpty()) androidx.compose.ui.text.AnnotatedString(prefix)
        else androidx.compose.ui.text.AnnotatedString("$prefix \u00B7 ") + snippet
    }
}
