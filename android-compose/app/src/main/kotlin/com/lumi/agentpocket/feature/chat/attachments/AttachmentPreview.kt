package com.lumi.agentpocket

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Xml
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.lumi.agentpocket.core.theme.PocketDialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipFile
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal data class SharedAttachment(val name: String, val url: String, val mediaType: String)

internal const val IMAGE_LIGHTBOX_MAX_DIM_PX = 1600

/**
 * Pure zoom/pan state logic keyed by stable media identity so high-resolution bitmap swaps
 * never reset the user's current pinch-zoom scale or focal pan offset.
 */
internal data class LightboxGestureSnapshot(
    val identityKey: String,
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f
) {
    fun applyTransform(zoomChange: Float, panX: Float, panY: Float, viewportW: Int, viewportH: Int): LightboxGestureSnapshot {
        val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
        if (nextScale <= 1.01f) {
            return copy(scale = nextScale, offsetX = 0f, offsetY = 0f)
        }
        val maxX = (viewportW * (nextScale - 1f)) / 2f
        val maxY = (viewportH * (nextScale - 1f)) / 2f
        return copy(
            scale = nextScale,
            offsetX = (offsetX + panX).coerceIn(-maxX, maxX),
            offsetY = (offsetY + panY).coerceIn(-maxY, maxY)
        )
    }

    fun reconcileIdentity(nextIdentityKey: String): LightboxGestureSnapshot =
        if (nextIdentityKey == identityKey) this else LightboxGestureSnapshot(identityKey = nextIdentityKey)
}

/**
 * Full-screen immersive image preview dialog for pending/uploaded composer attachments.
 * Shows [ComposerAttachment.previewThumb] immediately as a zero-latency placeholder while
 * asynchronously decoding a crisp high-resolution sampled bitmap (up to 1600px) on Dispatchers.IO.
 * Uses pure dark scrim surfaces (zero Liquid Glass / GlassProbe calls) so it is safe on all skins.
 */
@Composable
internal fun ComposerImagePreviewDialog(
    attachment: ComposerAttachment,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val skinTokens = LocalUiSkinTokens.current
    val hostId = LocalToolChatResources.current?.attachmentHostId
    val loadResult by key(hostId, attachment.localId, attachment.sourceUri, attachment.serverId) {
        produceState<Pair<Boolean, Bitmap?>>((!attachment.hasHighResSource) to null) {
            if (attachment.hasHighResSource) {
                val decoded = withContext(Dispatchers.IO) {
                    loadHighResComposerBitmap(ctx, hostId, attachment, IMAGE_LIGHTBOX_MAX_DIM_PX)
                }
                value = true to decoded
            }
        }
    }
    val (decodedDone, highResBitmap) = loadResult
    val displayedBitmap = highResBitmap ?: attachment.previewThumb
    val statusText = ComposerAttachmentPreviewPolicy.localizedStatusBadgeText(
        state = attachment.state,
        uploadProgress = attachment.uploadProgress,
        error = attachment.error
    )
    val statusColor = when (attachment.state) {
        "error" -> skinTokens.colors.danger
        "ready" -> skinTokens.colors.live
        else -> Color.White.copy(alpha = 0.85f)
    }

    FullScreenImageLightboxDialog(
        title = attachment.name,
        bitmap = displayedBitmap,
        loading = !decodedDone && highResBitmap == null,
        gestureKey = attachment.localId,
        statusBadge = statusText,
        statusBadgeColor = statusColor,
        emptyMessage = if (decodedDone) stringResource(R.string.attachment_preview_load_failed) else null,
        onDismiss = onDismiss
    )
}

internal fun loadHighResComposerBitmap(
    context: Context,
    hostId: String?,
    attachment: ComposerAttachment,
    maxDimPx: Int = IMAGE_LIGHTBOX_MAX_DIM_PX
): Bitmap? {
    if (attachment.sourceUri.isNotBlank()) {
        decodeSampledBitmapFromUri(context, Uri.parse(attachment.sourceUri), maxDimPx)?.let { return it }
    }
    if (attachment.serverId.isNotBlank()) {
        PocketAttachmentClient.getCachedAttachment(context.cacheDir, hostId, attachment.serverId)?.let { cachedFile ->
            decodeSampledBitmapFromFile(cachedFile, maxDimPx)?.let { return it }
        }
    }
    return null
}

private fun decodeSampledBitmapFromUri(context: Context, uri: Uri, maxDimPx: Int): Bitmap? = runCatching {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { input ->
        BitmapFactory.decodeStream(input, null, bounds)
    } ?: return@runCatching null
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (maxDimPx > 0 && (bounds.outWidth / sample > maxDimPx || bounds.outHeight / sample > maxDimPx)) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    resolver.openInputStream(uri)?.use { input ->
        BitmapFactory.decodeStream(input, null, opts)
    }
}.getOrNull()

private fun decodeSampledBitmapFromFile(file: File, maxDimPx: Int): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (maxDimPx > 0 && (bounds.outWidth / sample > maxDimPx || bounds.outHeight / sample > maxDimPx)) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeFile(file.absolutePath, opts)
}.getOrNull()

@Composable
internal fun FullScreenImageLightboxDialog(
    title: String,
    bitmap: Bitmap?,
    loading: Boolean,
    gestureKey: Any = title,
    statusBadge: String? = null,
    statusBadgeColor: Color = Color.White.copy(alpha = 0.85f),
    emptyMessage: String? = null,
    onDismiss: () -> Unit,
    bottomActions: (@Composable RowScope.() -> Unit)? = null
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    var scale by remember(gestureKey) { mutableFloatStateOf(1f) }
    var offset by remember(gestureKey) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
        scale = nextScale
        if (nextScale <= 1.01f) {
            offset = Offset.Zero
        } else {
            val maxX = (viewportSize.width * (nextScale - 1f)) / 2f
            val maxY = (viewportSize.height * (nextScale - 1f)) / 2f
            offset = Offset(
                x = (offset.x + panChange.x).coerceIn(-maxX, maxX),
                y = (offset.y + panChange.y).coerceIn(-maxY, maxY)
            )
        }
    }

    PocketDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        ProvideAppLanguageLocals {
        val imagePreviewCd = stringResource(R.string.attachment_image_preview_cd, title)
        val cannotPreviewText = stringResource(R.string.attachment_image_cannot_preview)
        val fallbackTitleText = stringResource(R.string.attachment_image_preview_title)
        val loadingHdText = stringResource(R.string.attachment_loading_hd)
        val closePreviewDesc = stringResource(R.string.attachment_close_preview_cd)
        val zoomedHintText = stringResource(R.string.attachment_gesture_zoomed_hint)
        val idleHintText = stringResource(R.string.attachment_gesture_idle_hint)
        // Full-screen photo viewer intentionally uses a neutral dark scrim (Color.Black) and
        // white foreground chrome over the image canvas regardless of active skin so photos stay unskewed.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .onSizeChanged { viewportSize = it }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            if (scale > 1.02f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                onDismiss()
                            }
                        },
                        onDoubleTap = {
                            if (scale > 1.2f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                            }
                        }
                    )
                }
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .transformable(state = transformState)
            ) {
                when {
                    bitmap != null -> Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = imagePreviewCd,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            }
                    )
                    loading -> CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.4.dp,
                        modifier = Modifier.size(32.dp)
                    )
                    else -> Text(
                        text = emptyMessage ?: cannotPreviewText,
                        color = Color.White.copy(alpha = 0.80f),
                        fontSize = 13.5.sp,
                        modifier = Modifier.padding(24.dp)
                    )
                }
            }

            // Top translucent overlay bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = title.ifBlank { fallbackTitleText },
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!statusBadge.isNullOrBlank()) {
                            Text(
                                text = statusBadge,
                                color = statusBadgeColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (loading && bitmap != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = Color.White.copy(alpha = 0.8f),
                                    strokeWidth = 1.6.dp,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    text = loadingHdText,
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 10.5.sp
                                )
                            }
                        } else if (bitmap != null && scale > 1.05f) {
                            Text(
                                text = String.format(java.util.Locale.US, "%.1f×", scale),
                                color = Color.White.copy(alpha = 0.78f),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = with(surfaceProvider) {
                        Modifier
                            .size(36.dp)
                            .tintedBadgeSurface(
                                tokens = skinTokens,
                                tone = Color.White,
                                selected = false,
                                shape = CircleShape,
                            )
                            .semantics { contentDescription = closePreviewDesc }
                            .clickable(onClick = onDismiss)
                    }
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = closePreviewDesc, tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }

            // Bottom translucent hint & optional action bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))
                        )
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Text(
                    text = if (scale > 1.05f) zoomedHintText else idleHintText,
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (bottomActions != null) {
                    bottomActions()
                }
            }
        }
        }
    }
}

@Composable
internal fun AttachmentPreview(
    attachment: SharedAttachment,
    hostId: String?,
    loadFile: (String) -> File,
    onClose: () -> Unit,
) = key(hostId, attachment) {
    HostAttachmentPreview(attachment, hostId, loadFile, onClose)
}

@Composable
private fun HostAttachmentPreview(
    attachment: SharedAttachment,
    hostId: String?,
    loadFile: (String) -> File,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val scope = rememberCoroutineScope()
    var file by remember { mutableStateOf<File?>(PocketAttachmentClient.getCachedAttachment(ctx.cacheDir, hostId, attachment.url)) }
    var status by remember { mutableStateOf("") }
    var savedOk by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(file == null) }
    var saving by remember { mutableStateOf(false) }
    val mime = attachment.mediaType.ifBlank { "application/octet-stream" }
    val lowerName = attachment.name.lowercase()
    val isImage = mime.startsWith("image/") ||
        lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") ||
        lowerName.endsWith(".png") || lowerName.endsWith(".webp") ||
        lowerName.endsWith(".gif") || lowerName.endsWith(".bmp") || lowerName.endsWith(".heic")
    val fallbackThumb = remember {
        PocketAttachmentClient.getCachedBitmap(hostId, attachment.url + "?thumb=1", 640)
            ?: PocketAttachmentClient.getCachedBitmap(hostId, attachment.url, 640)
    }

    LaunchedEffect(retry) {
        val local = PocketAttachmentClient.getCachedAttachment(ctx.cacheDir, hostId, attachment.url)
        if (local != null) {
            file = local
            status = ""
            savedOk = false
            loading = false
            return@LaunchedEffect
        }
        loading = true
        status = ""
        savedOk = false
        val result = withContext(Dispatchers.IO) { runCatching { loadFile(attachment.url) } }
        file = result.getOrNull()
        status = result.exceptionOrNull()?.localizedMessage.orEmpty()
        loading = false
    }
    val ready = file

    val destination = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        val source = file
        if (uri != null && source != null) scope.launch {
            saving = true
            try {
                withContext(Dispatchers.IO) {
                    val output = ctx.contentResolver.openOutputStream(uri) ?: error(ctx.localizedString(R.string.attachment_save_open_error))
                    output.use { out -> source.inputStream().use { it.copyTo(out) } }
                }
                savedOk = true
                status = ctx.localizedString(R.string.attachment_saved)
            } catch (error: Exception) {
                savedOk = false
                status = error.localizedMessage ?: ctx.localizedString(R.string.attachment_save_failed)
            } finally { saving = false }
        }
    }

    if (isImage) {
        val decodeResult by produceState<Pair<Boolean, Bitmap?>>(false to null, ready) {
            if (ready == null) {
                value = false to null
                return@produceState
            }
            value = withContext(Dispatchers.IO) {
                true to decodeSampledBitmapFromFile(ready, 2048)
            }
        }
        val (decoded, fullBitmap) = decodeResult
        val shownBitmap = fullBitmap ?: fallbackThumb
        val isLoadingImage = loading || (ready != null && !decoded)
        FullScreenImageLightboxDialog(
            title = attachment.name,
            bitmap = shownBitmap,
            loading = isLoadingImage,
            gestureKey = attachment.url,
            statusBadge = status.ifBlank { null },
            statusBadgeColor = if (savedOk) skinTokens.colors.live else Color.White.copy(alpha = 0.82f),
            emptyMessage = when {
                ready == null -> stringResource(R.string.attachment_original_load_failed)
                decoded && fullBitmap == null -> stringResource(R.string.attachment_decode_failed)
                else -> null
            },
            onDismiss = { if (!saving) onClose() },
            bottomActions = {
                if (!loading && ready == null) {
                    Box(
                        modifier = with(surfaceProvider) {
                            Modifier
                                .tintedBadgeSurface(
                                    tokens = skinTokens,
                                    tone = Color.White,
                                    selected = false,
                                    shape = skinTokens.shapes.chip,
                                )
                                .clickable { retry++ }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        }
                    ) {
                        Text(stringResource(R.string.attachment_reload_original), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (ready != null) {
                    Box(
                        modifier = with(surfaceProvider) {
                            Modifier
                                .tintedBadgeSurface(
                                    tokens = skinTokens,
                                    tone = Color.White,
                                    selected = !saving,
                                    shape = skinTokens.shapes.chip,
                                )
                                .clickable(enabled = !saving) { destination.launch(attachment.name) }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        }
                    ) {
                        Text(
                            text = stringResource(if (saving) R.string.attachment_saving_ellipsis else R.string.attachment_save_file),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        )
        return
    }
    val thumbPreviewDesc = stringResource(R.string.attachment_thumb_preview_cd, attachment.name)
    val videoPreviewDesc = stringResource(R.string.attachment_video_preview_cd, attachment.name)
    LocalizedAlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        title = { Text(attachment.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    loading -> Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = skinTokens.colors.accent)
                    }
                    ready == null -> {
                        if (isImage && fallbackThumb != null) {
                            Image(
                                bitmap = fallbackThumb.asImageBitmap(),
                                contentDescription = thumbPreviewDesc,
                                modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                                contentScale = ContentScale.Fit
                            )
                        }
                        TextButton(onClick = { retry++ }) { Text(stringResource(R.string.attachment_reload_original)) }
                    }
                    mime.startsWith("video/") -> AndroidView(
                        factory = { viewContext ->
                            val video = VideoView(viewContext)
                            video.contentDescription = videoPreviewDesc
                            video.setMediaController(MediaController(viewContext).apply { setAnchorView(video) })
                            video.setVideoPath(ready.absolutePath)
                            video.setOnPreparedListener { video.start() }
                            video
                        },
                        modifier = Modifier.fillMaxWidth().height(210.dp),
                        onRelease = { it.stopPlayback() }
                    )
                    mime == "application/pdf" -> PdfAttachment(ready, attachment.name)
                    mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> {
                        val excerpt by produceState("", ready) {
                            value = withContext(Dispatchers.IO) { runCatching { extractDocumentText(ready) }.getOrDefault("") }
                        }
                        if (excerpt.isNotBlank()) Text(excerpt, Modifier.heightIn(max = 250.dp).verticalScroll(rememberScrollState()))
                    }
                }
                if (ready != null && !isImage && !mime.startsWith("video/")) {
                    TextButton(onClick = {
                        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".attachments", ready)
                        val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        runCatching { ctx.startActivity(open) }.onFailure {
                            savedOk = false
                            status = ctx.localizedString(R.string.attachment_open_other_app_fallback)
                        }
                    }) { Text(stringResource(R.string.attachment_open_with_other)) }
                }
                if (status.isNotBlank()) Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (savedOk) skinTokens.colors.live else skinTokens.colors.inkSecondary,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = ready != null && !saving, onClick = { destination.launch(attachment.name) }) {
                Text(stringResource(if (saving) R.string.attachment_saving else R.string.attachment_save_file))
            }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onClose) { Text(stringResource(R.string.common_close)) } }
    )
}

@Composable
private fun PdfAttachment(file: File, name: String) {
    var page by remember(file) { mutableIntStateOf(0) }
    val rendered by produceState<Pair<Bitmap, Int>?>(null, file, page) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                    PdfRenderer(descriptor).use { renderer ->
                        renderer.openPage(page).use { pdfPage ->
                            val scale = 900f / maxOf(pdfPage.width, pdfPage.height, 1)
                            val bitmap = Bitmap.createBitmap((pdfPage.width * scale).toInt().coerceAtLeast(1), (pdfPage.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                            bitmap.eraseColor(android.graphics.Color.WHITE)
                            pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            bitmap to renderer.pageCount
                        }
                    }
                }
            }.getOrNull()
        }
    }
    rendered?.let { (bitmap, total) ->
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.attachment_pdf_page_cd, page + 1, name),
            modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
            contentScale = ContentScale.Fit
        )
        if (total > 1) Row {
            TextButton(enabled = page > 0, onClick = { page-- }) { Text(stringResource(R.string.attachment_pdf_prev_page)) }
            TextButton(enabled = page + 1 < total, onClick = { page++ }) { Text(stringResource(R.string.attachment_pdf_next_page)) }
        }
    }
}

private fun extractDocumentText(file: File): String = ZipFile(file).use { archive ->
    val document = archive.getEntry("word/document.xml") ?: return@use ""
    val maxXml = 2 * 1024 * 1024
    if (document.size !in 1..maxXml.toLong()) return@use ""
    archive.getInputStream(document).use { input ->
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer)
            if (size == -1) break
            if (bytes.size() + size > maxXml) return@use ""
            bytes.write(buffer, 0, size)
        }
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(bytes.toByteArray().inputStream(), null)
        buildString {
            while (parser.eventType != XmlPullParser.END_DOCUMENT && length < 6000) {
                val tag = parser.name?.substringAfterLast(':')
                if (parser.eventType == XmlPullParser.START_TAG && tag == "t") append(parser.nextText().take(6000 - length))
                if (parser.eventType == XmlPullParser.END_TAG && tag == "p") append('\n')
                parser.next()
            }
        }.trim()
    }
}
