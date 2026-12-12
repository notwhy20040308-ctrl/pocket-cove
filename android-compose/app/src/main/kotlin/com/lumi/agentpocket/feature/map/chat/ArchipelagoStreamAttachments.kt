package com.lumi.agentpocket

import android.graphics.Bitmap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal data class ResolvedAttachmentMeta(
    val name: String,
    val mediaType: String,
    val kind: String,
    val url: String,
    val thumbUrl: String,
    val viewOriginalDesc: String,
    val viewOriginalNamedDesc: String,
    val viewAttachmentNamedDesc: String,
)

@Composable
internal fun resolveAttachmentBubbleMeta(att: JSONObject): ResolvedAttachmentMeta {
    val attId = att.streamDisplayField("id")
    val name = att.streamDisplayField("name").ifBlank { stringResource(R.string.chat_attachment_fallback_name) }
    val mediaType = att.streamDisplayField("mediaType")
    val kind = att.streamDisplayField("kind").ifBlank { if (mediaType.startsWith("image/")) "image" else "file" }
    val url = att.streamDisplayField("url").ifBlank { if (attId.isNotEmpty()) "/api/attachments/$attId" else "" }
    val thumbUrl = att.streamDisplayField("thumbUrl").ifBlank { url }
    return ResolvedAttachmentMeta(
        name = name,
        mediaType = mediaType,
        kind = kind,
        url = url,
        thumbUrl = thumbUrl,
        viewOriginalDesc = stringResource(R.string.chat_attachment_view_original_desc),
        viewOriginalNamedDesc = stringResource(R.string.chat_attachment_view_original_named_desc, name),
        viewAttachmentNamedDesc = stringResource(R.string.chat_attachment_view_file_named_desc, name),
    )
}

@Composable
internal fun AttachmentImageFailedPlaceholder(
    name: String,
    spec: AttachmentBubbleVisualSpec,
    icon: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        icon()
        Text(
            text = name,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = spec.primaryInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.chat_attachment_load_failed_retry),
            fontSize = 10.5.sp,
            color = spec.secondaryInk,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun AttachmentFileChipRow(
    meta: ResolvedAttachmentMeta,
    spec: AttachmentBubbleVisualSpec,
    containerModifier: Modifier,
    onImageTap: (SharedAttachment) -> Unit,
    icon: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .then(containerModifier)
            .semantics { contentDescription = meta.viewAttachmentNamedDesc }
            .clickable(enabled = meta.url.isNotEmpty()) { onImageTap(SharedAttachment(meta.name, meta.url, meta.mediaType)) }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        icon()
        Text(
            text = meta.name,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = spec.primaryInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun JSONObject.streamDisplayField(key: String) = if (isNull(key)) "" else optString(key, "")

/**
 * Pure skin-driven visual token resolver for chat attachment placeholders & file chips (ISS-212).
 * - Floating chrome skins: neutral [GlassMaterialTier.INLAY_CONTROL] translucent inlay with hairline pearlescent rim.
 * - Editorial stationery skins: warm stationery stock with crisp rule and `8.dp` corners (strictly 0 [GlassProbe] hits).
 */
internal fun resolveAttachmentBubbleVisualSpec(
    tokens: UiSkinTokens,
    onAccentSurface: Boolean = false,
): AttachmentBubbleVisualSpec {
    val night = tokens.night
    val palette = tokens.palette
    return if (!tokens.capabilities.floatingChrome) {
        AttachmentBubbleVisualSpec(
            paper = true,
            glassTier = null,
            containerFill = if (night) Color(0xFF332C24) else Color(0xFFF0E4CD),
            borderColor = if (night) Color(0xFF745A3E) else Color(0xFFC5A675),
            borderWidthDp = 0.75f,
            imageCornerRadiusDp = 8f,
            fileCornerRadiusDp = 8f,
            iconTint = tokens.colors.accent,
            accentTint = tokens.colors.sealAccent,
            primaryInk = tokens.colors.inkPrimary,
            secondaryInk = tokens.colors.inkSecondary,
            loaderTrackColor = tokens.colors.divider,
        )
    } else if (onAccentSurface) {
        AttachmentBubbleVisualSpec(
            paper = false,
            glassTier = GlassMaterialTier.INLAY_CONTROL,
            containerFill = Color.White.copy(alpha = if (night) 0.14f else 0.18f),
            borderColor = Color.White.copy(alpha = if (night) 0.28f else 0.36f),
            borderWidthDp = 0.65f,
            imageCornerRadiusDp = 14f,
            fileCornerRadiusDp = 11f,
            iconTint = Color.White.copy(alpha = 0.94f),
            accentTint = Color.White.copy(alpha = 0.86f),
            primaryInk = Color.White.copy(alpha = 0.94f),
            secondaryInk = Color.White.copy(alpha = 0.76f),
            loaderTrackColor = Color.White.copy(alpha = 0.22f),
        )
    } else {
        val inlaySpec = resolveGlassMaterialSpec(
            tier = GlassMaterialTier.INLAY_CONTROL,
            night = night,
            palette = palette,
        )
        val inkMain = tokens.colors.inkPrimary
        val inkSub = tokens.colors.inkSecondary
        val containerFill = if (night) {
            Color.White.copy(alpha = 0.085f)
        } else {
            lerp(Color.White, inlaySpec.inlayFill, 0.36f).copy(alpha = 0.56f)
        }
        val borderColor = if (night) {
            Color.White.copy(alpha = 0.16f)
        } else {
            lerp(inkMain, Color.White, 0.70f).copy(alpha = 0.34f)
        }
        AttachmentBubbleVisualSpec(
            paper = false,
            glassTier = GlassMaterialTier.INLAY_CONTROL,
            containerFill = containerFill,
            borderColor = borderColor,
            borderWidthDp = 0.65f,
            imageCornerRadiusDp = 14f,
            fileCornerRadiusDp = 11f,
            iconTint = inlaySpec.accentTint,
            accentTint = inlaySpec.accentTint,
            primaryInk = inkMain.copy(alpha = 0.90f),
            secondaryInk = inkSub.copy(alpha = 0.80f),
            loaderTrackColor = inkMain.copy(alpha = if (night) 0.16f else 0.11f),
        )
    }
}

internal fun resolveAttachmentBubbleVisualSpec(
    paper: Boolean,
    night: Boolean,
    palette: String,
    onAccentSurface: Boolean = false,
): AttachmentBubbleVisualSpec = resolveAttachmentBubbleVisualSpec(
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(
        editorialSurface = paper,
        night = night,
        palette = palette,
    ),
    onAccentSurface = onAccentSurface,
)

internal data class AttachmentThumbnailState(
    val bitmap: Bitmap?,
    val loading: Boolean,
    val failed: Boolean,
    val retry: () -> Unit,
)

@Composable
internal fun rememberAttachmentThumbnailState(
    thumbUrl: String,
    resources: ChatResources,
): AttachmentThumbnailState {
    var bmp by remember(resources.attachmentHostId, thumbUrl) { mutableStateOf<Bitmap?>(null) }
    var loading by remember(resources.attachmentHostId, thumbUrl) { mutableStateOf(true) }
    var failed by remember(resources.attachmentHostId, thumbUrl) { mutableStateOf(false) }
    var retryKey by remember(resources.attachmentHostId, thumbUrl) { mutableIntStateOf(0) }
    LaunchedEffect(resources.attachmentHostId, thumbUrl, retryKey) {
        loading = true
        failed = false
        val loaded = withContext(Dispatchers.IO) { runCatching { resources.thumbnail(thumbUrl) }.getOrNull() }
        bmp = loaded
        failed = loaded == null
        loading = false
    }
    return AttachmentThumbnailState(
        bitmap = bmp,
        loading = loading,
        failed = failed,
        retry = { retryKey++ },
    )
}

@Composable
internal fun AttachmentImageLoadingPlaceholder(
    spec: AttachmentBubbleVisualSpec,
    indicator: @Composable () -> Unit = {
        AttachmentSoftLoadingIndicator(
            tint = spec.iconTint,
            trackColor = spec.loaderTrackColor,
            modifier = Modifier.size(13.dp),
        )
    },
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            AttachmentImageFrameIcon(
                tint = spec.iconTint.copy(alpha = spec.iconTint.alpha * 0.68f),
                accentTint = spec.accentTint.copy(alpha = spec.accentTint.alpha * 0.68f),
                modifier = Modifier.size(22.dp),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            indicator()
            Text(
                text = stringResource(R.string.chat_attachment_loading_image),
                fontSize = 10.5.sp,
                color = spec.secondaryInk,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun AttachmentSoftLoadingIndicator(
    tint: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
) {
    val motion = rememberVisibleDecorativeMotion(active = true)
    val angleState = rememberDecorativePhase(
        enabled = motion.enabled,
        durationMillis = 980,
        targetValue = 360f,
        repeatMode = RepeatMode.Restart,
        easing = LinearEasing,
    )
    Canvas(modifier = modifier.then(motion.modifier)) {
        val angle = angleState?.value ?: -45f
        val strokeWidth = 1.45.dp.toPx()
        val inset = strokeWidth * 0.5f
        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
        val topLeft = Offset(inset, inset)
        drawArc(
            color = trackColor,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
        )
        drawArc(
            color = tint.copy(alpha = tint.alpha * 0.86f),
            startAngle = angle,
            sweepAngle = 108f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
        )
    }
}

@Composable
internal fun AttachmentImageFrameIcon(
    tint: Color,
    accentTint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = 1.4.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val pad = sw * 0.7f
        drawRoundRect(
            color = tint,
            topLeft = Offset(pad, pad + h * 0.06f),
            size = Size(w - pad * 2f, h - pad * 2f - h * 0.12f),
            cornerRadius = CornerRadius(2.6.dp.toPx(), 2.6.dp.toPx()),
            style = stroke,
        )
        // Subtle sun dot
        drawCircle(
            color = accentTint,
            radius = w * 0.085f,
            center = Offset(w * 0.69f, h * 0.34f),
        )
        // Crisp mountain ridge silhouette
        val ridge = Path().apply {
            moveTo(w * 0.16f, h * 0.74f)
            lineTo(w * 0.38f, h * 0.48f)
            lineTo(w * 0.56f, h * 0.66f)
            lineTo(w * 0.68f, h * 0.54f)
            lineTo(w * 0.84f, h * 0.74f)
        }
        drawPath(path = ridge, color = tint, style = stroke)
    }
}

@Composable
internal fun AttachmentDocumentFoldIcon(
    tint: Color,
    accentTint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = 1.35.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val left = w * 0.18f
        val right = w * 0.82f
        val top = h * 0.10f
        val bottom = h * 0.90f
        val fold = w * 0.24f

        val page = Path().apply {
            moveTo(left, top)
            lineTo(right - fold, top)
            lineTo(right, top + fold)
            lineTo(right, bottom)
            lineTo(left, bottom)
            close()
        }
        drawPath(path = page, color = tint, style = stroke)

        val corner = Path().apply {
            moveTo(right - fold, top)
            lineTo(right - fold, top + fold)
            lineTo(right, top + fold)
        }
        drawPath(path = corner, color = accentTint, style = stroke)

        drawLine(
            color = tint.copy(alpha = tint.alpha * 0.82f),
            start = Offset(w * 0.32f, h * 0.56f),
            end = Offset(w * 0.68f, h * 0.56f),
            strokeWidth = sw * 0.9f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint.copy(alpha = tint.alpha * 0.68f),
            start = Offset(w * 0.32f, h * 0.72f),
            end = Offset(w * 0.58f, h * 0.72f),
            strokeWidth = sw * 0.9f,
            cap = StrokeCap.Round,
        )
    }
}
