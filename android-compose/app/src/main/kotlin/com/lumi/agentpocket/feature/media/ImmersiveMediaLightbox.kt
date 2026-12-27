package com.lumi.agentpocket

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.Formatter
import java.util.concurrent.atomic.AtomicInteger
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.lumi.agentpocket.core.theme.PocketDialog
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import kotlin.math.abs

internal tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

internal object ActiveChildLightboxTracker {
    private val openCount = AtomicInteger(0)

    @Volatile
    private var lastDismissElapsedMs: Long = 0L

    fun onOpen() {
        openCount.incrementAndGet()
    }

    fun markDismissing() {
        lastDismissElapsedMs = SystemClock.elapsedRealtime()
    }

    fun onClose() {
        lastDismissElapsedMs = SystemClock.elapsedRealtime()
        openCount.updateAndGet { (it - 1).coerceAtLeast(0) }
    }

    fun isOpenOrRecentlyDismissed(windowMs: Long = 280L): Boolean {
        if (openCount.get() > 0) return true
        val elapsed = SystemClock.elapsedRealtime() - lastDismissElapsedMs
        return lastDismissElapsedMs > 0L && elapsed in 0L..windowMs
    }
}

internal object LightboxOrientationRegistry {
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    internal val isLandscapeState = mutableStateOf(false)
    val isLandscapeLocked: Boolean get() = coordinator.isLandscape
    internal val coordinator = LightboxOrientationCoordinator(
        postToMain = { block -> mainHandler.post(block) },
        onLandscapeStateChanged = { locked -> isLandscapeState.value = locked },
    )
}

/** Toggles landscape fullscreen on the host [Activity], surviving Compact <-> Expanded remounts (P-3M9). */
@Composable
internal fun rememberLightboxOrientationController(): Pair<Boolean, () -> Unit> {
    val context = LocalContext.current
    val activity = remember(context) { context.findHostActivity() }
    val isLandscape by LightboxOrientationRegistry.isLandscapeState

    DisposableEffect(activity) {
        if (activity != null) {
            LightboxOrientationRegistry.coordinator.attach(activity.requestedOrientation) { target ->
                activity.requestedOrientation = target
            }
        }
        onDispose {
            if (activity != null) {
                LightboxOrientationRegistry.coordinator.detach(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
            }
        }
    }
    val toggle = remember(activity) {
        {
            if (activity != null) {
                LightboxOrientationRegistry.coordinator.toggle(
                    landscapeConstant = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
                    unspecifiedConstant = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                )
            }
            Unit
        }
    }
    return isLandscape to toggle
}

@Composable
internal fun CinemaIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    loading: Boolean = false,
    sizeDp: Dp = 36.dp,
    iconSizeDp: Dp = 18.dp,
) {
    val bgAlpha = if (!enabled) 0.06f else if (active) 0.24f else 0.12f
    val borderAlpha = if (!enabled) 0.10f else if (active) 0.44f else 0.20f
    val iconTint = if (!enabled) Color.White.copy(alpha = 0.36f) else if (active) Color.White else Color.White.copy(alpha = 0.86f)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(sizeDp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = bgAlpha))
            .border(0.6.dp, Color.White.copy(alpha = borderAlpha), CircleShape)
            .semantics { this.contentDescription = contentDescription }
            .clickable(enabled = enabled && !loading, onClick = onClick),
    ) {
        if (loading) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 1.8.dp, modifier = Modifier.size(iconSizeDp - 2.dp))
        } else {
            Icon(icon, contentDescription = contentDescription, tint = iconTint, modifier = Modifier.size(iconSizeDp))
        }
    }
}

@Composable
internal fun CinemaFeedbackToastPill(message: String?, modifier: Modifier = Modifier) {
    AnimatedVisibility(visible = !message.isNullOrBlank(), enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        if (!message.isNullOrBlank()) {
            Text(
                text = message,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.72f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.24f), CircleShape).padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
internal fun CinemaTopOverlayBar(
    title: String,
    counterLabel: String?,
    subtitle: String?,
    loadingIndicator: Boolean,
    isLandscape: Boolean,
    onToggleLandscape: () -> Unit,
    onClose: () -> Unit,
    subtitleColor: Color = Color.White.copy(alpha = 0.72f),
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent)))
            .statusBarsPadding().displayCutoutPadding().padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (!counterLabel.isNullOrBlank()) {
                    Text(
                        text = counterLabel,
                        color = Color.White.copy(alpha = 0.90f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        modifier = Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.16f)).padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            if (!subtitle.isNullOrBlank() || loadingIndicator) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (loadingIndicator) CircularProgressIndicator(color = Color.White.copy(alpha = 0.80f), strokeWidth = 1.6.dp, modifier = Modifier.size(11.dp))
                    if (!subtitle.isNullOrBlank()) {
                        Text(subtitle, color = subtitleColor, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(fontFeatureSettings = "tnum"))
                    }
                }
            }
        }
        CinemaIconButton(
            icon = MediaLightboxIcons.RotateLandscape,
            contentDescription = stringResource(if (isLandscape) R.string.media_lightbox_rotate_portrait_cd else R.string.media_lightbox_rotate_landscape_cd),
            active = isLandscape,
            onClick = onToggleLandscape,
        )
        CinemaIconButton(Icons.Rounded.Close, stringResource(R.string.attachment_close_preview_cd), onClick = onClose)
    }
}

/**
 * Interactive cinema image stage: focal double-tap zoom (`1x <-> 2.5x`), focal pinch (`1x..6x`),
 * clamped pan, HorizontalPager-friendly horizontal handoff, and unzoomed vertical drag-to-dismiss.
 */
@Composable
internal fun ImmersiveImageStage(
    identityKey: String,
    bitmap: Bitmap?,
    contentDescription: String,
    loading: Boolean,
    emptyMessage: String?,
    transform: ImageViewportTransform,
    onTransformChange: (ImageViewportTransform) -> Unit,
    onToggleHud: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dismissThresholdPx = with(LocalDensity.current) { 128.dp.toPx() }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var animateSnap by remember(identityKey) { mutableStateOf(false) }
    val latestTransform by rememberUpdatedState(transform)
    val latestOnTransform by rememberUpdatedState(onTransformChange)
    val latestOnToggleHud by rememberUpdatedState(onToggleHud)
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    val visuals = transform.dismissVisuals()
    val targetScale = if (transform.dismissDragY > 0f) visuals.scale else transform.scale
    val targetOffsetX = if (transform.dismissDragY > 0f) 0f else transform.offsetX
    val targetOffsetY = if (transform.dismissDragY > 0f) visuals.translationY else transform.offsetY
    val snapSpec = spring<Float>(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy)
    val fastSpec = spring<Float>(stiffness = Spring.StiffnessHigh)
    val renderScale by animateFloatAsState(targetScale, if (animateSnap) snapSpec else fastSpec, label = "lightboxScale")
    val renderOffsetX by animateFloatAsState(targetOffsetX, if (animateSnap) snapSpec else fastSpec, label = "lightboxOffsetX")
    val renderOffsetY by animateFloatAsState(targetOffsetY, if (animateSnap) snapSpec else fastSpec, label = "lightboxOffsetY")

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { viewportSize = it }
            .pointerInput(identityKey, viewportSize) {
                detectTapGestures(
                    onTap = { latestOnToggleHud() },
                    onDoubleTap = { tap ->
                        animateSnap = true
                        latestOnTransform(latestTransform.toggleDoubleTapZoom(tap.x, tap.y, viewportSize.width, viewportSize.height))
                    },
                )
            }
            .pointerInput(identityKey, viewportSize, dismissThresholdPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                    var totalDx = 0f
                    var totalDy = 0f
                    var mode = 0 // 0 = undecided, 1 = zoom/pan, 2 = vertical dismiss
                    val slop = viewConfiguration.touchSlop
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            if (mode == 2) {
                                if (latestTransform.shouldDismissOnDragEnd(dismissThresholdPx, tracker.calculateVelocity().y)) {
                                    latestOnDismiss()
                                } else {
                                    animateSnap = true
                                    latestOnTransform(latestTransform.resetDismissDrag())
                                }
                            }
                            break
                        }
                        if (pressed.size >= 2) {
                            mode = 1
                            animateSnap = false
                            val c = event.calculateCentroid(useCurrent = true)
                            val pan = event.calculatePan()
                            latestOnTransform(latestTransform.applyPinchAndPan(event.calculateZoom(), pan.x, pan.y, viewportSize.width, viewportSize.height, c.x, c.y))
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                            continue
                        }
                        val change = pressed.first()
                        val pan = event.calculatePan()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        if (latestTransform.isZoomed) {
                            mode = 1
                            animateSnap = false
                            latestOnTransform(latestTransform.applyPinchAndPan(1f, pan.x, pan.y, viewportSize.width, viewportSize.height))
                            if (change.positionChanged()) change.consume()
                            continue
                        }
                        if (mode == 0) {
                            totalDx += pan.x
                            totalDy += pan.y
                            if (abs(totalDy) > slop && totalDy > 0f && abs(totalDy) > abs(totalDx) * 1.25f) {
                                mode = 2
                                animateSnap = false
                            } else if (abs(totalDx) > slop && abs(totalDx) >= abs(totalDy)) {
                                break
                            }
                        }
                        if (mode == 2) {
                            latestOnTransform(latestTransform.applyDismissDrag(pan.y))
                            if (change.positionChanged()) change.consume()
                        }
                    }
                }
            },
    ) {
        val sx = if (animateSnap) renderScale else targetScale
        val ox = if (animateSnap) renderOffsetX else targetOffsetX
        val oy = if (animateSnap) renderOffsetY else targetOffsetY
        when {
            bitmap != null -> Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = contentDescription,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = sx; scaleY = sx; translationX = ox; translationY = oy },
            )
            loading -> CircularProgressIndicator(color = Color.White, strokeWidth = 2.6.dp, modifier = Modifier.size(34.dp))
            else -> Text(emptyMessage ?: stringResource(R.string.attachment_image_cannot_preview), color = Color.White.copy(alpha = 0.80f), fontSize = 13.5.sp, modifier = Modifier.padding(24.dp))
        }
    }
}

private data class RichImagePageRuntime(
    val fullBitmap: Bitmap? = null,
    val loadedFile: File? = null,
    val loadingFull: Boolean = true,
    val failedFull: Boolean = false,
    val lossless: Boolean = false,
    val pngDetail: String? = null,
    val retryNonce: Int = 0,
)

private data class ExportPayload(val file: File, val displayName: String, val mimeType: String, val isVideo: Boolean)

/** Unified full-screen pure-black mixed-media gallery lightbox for AI-referenced images and clips. */
@Composable
internal fun ImmersiveRichMediaGalleryDialog(item: OpenedRichMediaImage, resources: ChatResources, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gallery = remember(item) { item.resolvedGallery }
    val pagerState = rememberPagerState(initialPage = item.resolvedInitialIndex, pageCount = { gallery.size })

    var hudVisible by remember(item) { mutableStateOf(true) }
    var hudInteractionNonce by remember(item) { mutableIntStateOf(0) }
    var backdropAlpha by remember(item) { mutableStateOf(IMAGE_DISMISS_BASE_BACKDROP_ALPHA) }
    var exportBusy by remember(item) { mutableStateOf(false) }
    var feedbackToast by remember(item) { mutableStateOf<String?>(null) }
    var pendingSaf by remember(item) { mutableStateOf<ExportPayload?>(null) }
    var activeExportJob by remember(item) { mutableStateOf<Job?>(null) }

    val imageTransforms = remember(item) { mutableStateMapOf<String, ImageViewportTransform>() }
    val imageRuntimes = remember(item) { mutableStateMapOf<String, RichImagePageRuntime>() }
    val videoHudStates = remember(item) { mutableStateMapOf<String, VideoPlayerHudState>() }
    val videoRetryNonces = remember(item) { mutableStateMapOf<String, Int>() }
    val videoEngines = remember(item) { mutableStateMapOf<String, MutableState<PocketVideoEngine?>>() }

    fun finishSafCopy(uri: Uri?) {
        val pending = pendingSaf
        pendingSaf = null
        if (uri == null || pending == null) return
        scope.launch {
            exportBusy = true
            val ok = MediaExportHelper.copyFileToUri(context, pending.file, uri)
            exportBusy = false
            feedbackToast = context.localizedString(if (ok) R.string.media_lightbox_saved_gallery else R.string.media_lightbox_save_failed)
        }
    }

    val safImageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/*"), ::finishSafCopy)
    val safVideoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4"), ::finishSafCopy)

    DisposableEffect(item) {
        onDispose {
            activeExportJob?.cancel()
            videoEngines.values.forEach { it.value?.close() }
        }
    }
    LaunchedEffect(feedbackToast, exportBusy) { if (feedbackToast != null && !exportBusy) { delay(2_400L); feedbackToast = null } }

    val currentIndex = pagerState.currentPage.coerceIn(0, gallery.lastIndex)
    val currentRef = gallery[currentIndex]
    val currentId = remember(item.sessionId, currentRef) { currentRef.stableIdentity(item.sessionId) }
    val currentIsVideo = currentRef.isPlayableClip
    val currentImageTransform = imageTransforms[currentId] ?: ImageViewportTransform(currentId)
    val currentImageRuntime = imageRuntimes[currentId] ?: RichImagePageRuntime()
    val currentVideoHud = videoHudStates[currentId] ?: VideoPlayerHudState(
        durationMs = currentRef.durationMs,
        looping = defaultLoopingForDuration(currentRef.durationMs),
        hudVisible = hudVisible,
    )

    LaunchedEffect(currentId, currentIsVideo, hudVisible, currentVideoHud.status, currentVideoHud.isScrubbing, hudInteractionNonce) {
        if (currentIsVideo && hudVisible && shouldAutoHideHud(currentVideoHud.status, currentVideoHud.isScrubbing)) {
            delay(VIDEO_HUD_AUTO_HIDE_DELAY_MS)
            hudVisible = false
        }
    }
    LaunchedEffect(currentId) { backdropAlpha = IMAGE_DISMISS_BASE_BACKDROP_ALPHA }

    suspend fun resolvePayload(ref: PocketModels.RichMediaRef, id: String, isVideo: Boolean, img: RichImagePageRuntime): ExportPayload? =
        if (isVideo) {
            val cached = resources.richMediaClipFile(item.messageId, ref)
            val clip = when (cached) {
                is RichMediaOutcome.Success -> cached.file
                null -> {
                    val reader = resources.openRichClip(item.sessionId, ref) ?: return null
                    feedbackToast = context.localizedString(R.string.media_lightbox_exporting_pct, 0)
                    MediaExportHelper.materializeClipToCacheFile(context, reader, id) { p ->
                        feedbackToast = context.localizedString(R.string.media_lightbox_exporting_pct, (p * 100f).toInt().coerceIn(0, 100))
                    }
                }
                else -> return null
            }
            ExportPayload(clip, ref.label.ifBlank { "clip" }, "video/mp4", isVideo = true)
        } else {
            val ready = img.loadedFile ?: run {
                val (_, out) = if (img.lossless) resources.richMediaLossless(item.messageId, ref) else resources.richMediaFull(item.messageId, ref)
                (out as? RichMediaOutcome.Success)?.file
            } ?: return null
            val (mime, _) = MediaExportHelper.inferImageMimeAndExtension(ready, img.lossless, ref.label)
            ExportPayload(ready, ref.label.ifBlank { "image" }, mime, isVideo = false)
        }

    fun runExport(shareMode: Boolean) {
        if (exportBusy) return
        hudInteractionNonce++
        val snapRef = currentRef
        val snapId = currentId
        val snapVideo = currentIsVideo
        val snapImg = currentImageRuntime
        activeExportJob?.cancel()
        activeExportJob = scope.launch {
            exportBusy = true
            val failRes = if (shareMode) R.string.media_lightbox_share_failed else R.string.media_lightbox_save_failed
            try {
                val payload = resolvePayload(snapRef, snapId, snapVideo, snapImg)
                if (payload == null) {
                    feedbackToast = context.localizedString(failRes)
                    return@launch
                }
                if (shareMode) {
                    feedbackToast = null
                    if (!MediaExportHelper.shareMediaFile(context, payload.file, payload.displayName, payload.mimeType)) {
                        feedbackToast = context.localizedString(failRes)
                    }
                } else {
                    when (val res = MediaExportHelper.saveMediaToDeviceGallery(context, payload.file, payload.displayName, payload.mimeType, payload.isVideo)) {
                        is MediaGallerySaveResult.Saved -> feedbackToast = context.localizedString(R.string.media_lightbox_saved_gallery)
                        is MediaGallerySaveResult.NeedsSafFallback -> {
                            pendingSaf = payload
                            if (payload.isVideo) safVideoLauncher.launch(res.displayName) else safImageLauncher.launch(res.displayName)
                        }
                        is MediaGallerySaveResult.Failed -> feedbackToast = res.message
                    }
                }
            } catch (_: Exception) {
                feedbackToast = context.localizedString(failRes)
            } finally {
                exportBusy = false
            }
        }
    }

    DisposableEffect(Unit) {
        ActiveChildLightboxTracker.onOpen()
        onDispose {
            ActiveChildLightboxTracker.onClose()
        }
    }

    val safeDismiss: () -> Unit = {
        ActiveChildLightboxTracker.markDismissing()
        onDismiss()
    }

    PocketDialog(onDismissRequest = safeDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        DialogBackPressInterceptor(enabled = true, onBack = safeDismiss)
        ProvideAppLanguageLocals {
            val (isLandscape, toggleLandscape) = rememberLightboxOrientationController()
            val title = currentRef.label.ifBlank { stringResource(if (currentIsVideo) R.string.rich_media_clip else R.string.attachment_image_preview_title) }
            val subtitle = if (currentIsVideo) buildVideoSpecSubtitle(currentVideoHud)
            else buildImageSpecSubtitle(currentImageRuntime, stringResource(R.string.attachment_loading_hd))

            Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = backdropAlpha))) {
                HorizontalPager(
                    state = pagerState,
                    userScrollEnabled = if (currentIsVideo) !currentVideoHud.isScrubbing else currentImageTransform.allowPagerSwipe,
                    beyondViewportPageCount = 1,
                    modifier = Modifier.fillMaxSize(),
                ) { pageIndex ->
                    val pageRef = gallery[pageIndex]
                    val pageId = remember(item.sessionId, pageRef) { pageRef.stableIdentity(item.sessionId) }
                    val isActivePage = pagerState.currentPage == pageIndex

                    if (pageRef.isPlayableClip) {
                        val engineState = remember(pageId) { videoEngines.getOrPut(pageId) { mutableStateOf(null) } }
                        var poster by remember(pageId) { mutableStateOf<Bitmap?>(resources.cachedRichMediaThumb(pageRef)) }
                        LaunchedEffect(pageId) {
                            if (poster == null && pageRef.supportsVariant(RichMediaVariant.POSTER)) {
                                resources.richMediaThumb(item.messageId, pageRef).first?.let { poster = it }
                            }
                        }
                        val baseHud = videoHudStates[pageId] ?: VideoPlayerHudState(
                            durationMs = pageRef.durationMs,
                            looping = defaultLoopingForDuration(pageRef.durationMs),
                        )
                        ImmersiveVideoStage(
                            source = remember(item.sessionId, item.messageId, pageRef, resources) {
                                LightboxVideoSource.RichClip(item.sessionId, pageRef, resources, item.messageId)
                            },
                            posterBitmap = poster,
                            isActivePage = isActivePage,
                            hudState = baseHud.copy(hudVisible = hudVisible, isLandscape = isLandscape),
                            onHudStateChange = { reducer ->
                                val prev = videoHudStates[pageId] ?: VideoPlayerHudState(durationMs = pageRef.durationMs, looping = defaultLoopingForDuration(pageRef.durationMs))
                                videoHudStates[pageId] = reducer(prev)
                            },
                            onToggleHud = { hudInteractionNonce++; hudVisible = !hudVisible },
                            onUserInteraction = { hudInteractionNonce++ },
                            onDismissDragVisuals = { v -> if (isActivePage) backdropAlpha = v.backdropAlpha },
                            onDismiss = onDismiss,
                            engineRef = engineState,
                            retryNonce = videoRetryNonces[pageId] ?: 0,
                            onRetry = {
                                hudInteractionNonce++
                                videoHudStates[pageId] = baseHud.copy(status = PlaybackStatus.Loading)
                                videoRetryNonces[pageId] = (videoRetryNonces[pageId] ?: 0) + 1
                            },
                        )
                    } else {
                        RichMediaImagePagerItem(
                            item = item,
                            ref = pageRef,
                            identityKey = pageId,
                            resources = resources,
                            isActivePage = isActivePage,
                            runtime = imageRuntimes[pageId] ?: RichImagePageRuntime(),
                            onRuntimeChange = { imageRuntimes[pageId] = it },
                            transform = imageTransforms[pageId] ?: ImageViewportTransform(pageId),
                            onTransformChange = { next ->
                                imageTransforms[pageId] = next
                                if (isActivePage) backdropAlpha = next.dismissVisuals().backdropAlpha
                            },
                            onToggleHud = { hudVisible = !hudVisible },
                            onDismiss = onDismiss,
                        )
                    }
                }

                AnimatedVisibility(hudVisible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
                    CinemaTopOverlayBar(
                        title = title,
                        counterLabel = if (gallery.size > 1) "${currentIndex + 1} / ${gallery.size}" else null,
                        subtitle = subtitle,
                        loadingIndicator = !currentIsVideo && currentImageRuntime.loadingFull,
                        isLandscape = isLandscape,
                        onToggleLandscape = { hudInteractionNonce++; toggleLandscape() },
                        onClose = onDismiss,
                    )
                }

                AnimatedVisibility(hudVisible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.84f))))
                            .navigationBarsPadding().displayCutoutPadding().padding(horizontal = 12.dp, vertical = 12.dp),
                    ) {
                        CinemaFeedbackToastPill(message = feedbackToast)
                        if (gallery.size > 1) {
                            GalleryThumbnailFilmstrip(gallery, currentIndex, item.messageId, resources) { idx ->
                                hudInteractionNonce++
                                scope.launch { pagerState.animateScrollToPage(idx) }
                            }
                        }
                        if (currentIsVideo) {
                            VideoBottomCinemaControls(
                                hudState = currentVideoHud,
                                engine = videoEngines[currentId]?.value,
                                exportBusy = exportBusy,
                                canExport = currentVideoHud.status != PlaybackStatus.Failed,
                                onInteraction = { hudInteractionNonce++ },
                                onHudChange = { videoHudStates[currentId] = it },
                                onSave = { runExport(shareMode = false) },
                                onShare = { runExport(shareMode = true) },
                            )
                        } else {
                            ImageBottomCinemaControls(
                                scale = currentImageTransform.scale,
                                supportsLossless = currentRef.supportsLossless(),
                                losslessActive = currentImageRuntime.lossless,
                                showRetry = currentImageRuntime.failedFull && !currentImageRuntime.loadingFull,
                                canExport = currentImageRuntime.loadedFile != null || !currentImageRuntime.failedFull,
                                exportBusy = exportBusy,
                                onResetZoom = { imageTransforms[currentId] = currentImageTransform.resetZoom() },
                                onToggleLossless = {
                                    imageRuntimes[currentId] = currentImageRuntime.copy(lossless = !currentImageRuntime.lossless, loadingFull = true, failedFull = false)
                                },
                                onRetry = {
                                    imageRuntimes[currentId] = currentImageRuntime.copy(retryNonce = currentImageRuntime.retryNonce + 1, loadingFull = true, failedFull = false)
                                },
                                onSave = { runExport(shareMode = false) },
                                onShare = { runExport(shareMode = true) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RichMediaImagePagerItem(
    item: OpenedRichMediaImage,
    ref: PocketModels.RichMediaRef,
    identityKey: String,
    resources: ChatResources,
    isActivePage: Boolean,
    runtime: RichImagePageRuntime,
    onRuntimeChange: (RichImagePageRuntime) -> Unit,
    transform: ImageViewportTransform,
    onTransformChange: (ImageViewportTransform) -> Unit,
    onToggleHud: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val thumbFallback = remember(identityKey) { resources.cachedRichMediaThumb(ref) }
    val variant = if (runtime.lossless) RichMediaVariant.LOSSLESS else RichMediaVariant.FULL
    val latestRuntime by rememberUpdatedState(runtime)
    val latestOnRuntimeChange by rememberUpdatedState(onRuntimeChange)

    DisposableEffect(identityKey, variant) {
        resources.pinRichMedia(ref, RichMediaVariant.THUMB)
        resources.pinRichMedia(ref, variant)
        onDispose { resources.unpinRichMedia(ref, variant); resources.unpinRichMedia(ref, RichMediaVariant.THUMB) }
    }
    LaunchedEffect(identityKey, runtime.retryNonce, runtime.lossless) {
        latestOnRuntimeChange(latestRuntime.copy(loadingFull = true, failedFull = false))
        val (loaded, result) = if (runtime.lossless) resources.richMediaLossless(item.messageId, ref) else resources.richMediaFull(item.messageId, ref)
        val file = (result as? RichMediaOutcome.Success)?.file
        val pngDetail = if (runtime.lossless && loaded != null && file != null) {
            context.localizedString(R.string.rich_media_png_detail, loaded.width, loaded.height, Formatter.formatShortFileSize(context, file.length()))
        } else null
        latestOnRuntimeChange(
            latestRuntime.copy(
                fullBitmap = loaded ?: latestRuntime.fullBitmap,
                loadedFile = file ?: latestRuntime.loadedFile,
                pngDetail = pngDetail,
                failedFull = loaded == null,
                loadingFull = false,
            )
        )
    }
    LaunchedEffect(identityKey) {
        val reconciled = transform.reconcileIdentity(identityKey)
        if (reconciled != transform) onTransformChange(reconciled)
    }

    val shownBitmap = runtime.fullBitmap ?: thumbFallback
    val title = ref.label.ifBlank { stringResource(R.string.attachment_image_preview_title) }
    ImmersiveImageStage(
        identityKey = identityKey,
        bitmap = shownBitmap,
        contentDescription = stringResource(R.string.attachment_image_preview_cd, title),
        loading = runtime.loadingFull && shownBitmap == null,
        emptyMessage = if (runtime.failedFull && shownBitmap == null) title else null,
        transform = if (isActivePage) transform else transform.resetDismissDrag(),
        onTransformChange = onTransformChange,
        onToggleHud = onToggleHud,
        onDismiss = onDismiss,
    )
}

@Composable
private fun ImageBottomCinemaControls(
    scale: Float,
    supportsLossless: Boolean,
    losslessActive: Boolean,
    showRetry: Boolean,
    canExport: Boolean,
    exportBusy: Boolean,
    onResetZoom: () -> Unit,
    onToggleLossless: () -> Unit,
    onRetry: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        if (scale > 1.05f) {
            val zoomText = String.format(Locale.US, "%.1f×", scale)
            val resetCd = stringResource(R.string.media_lightbox_reset_zoom_cd, zoomText)
            Text(
                text = zoomText,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.22f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.36f), CircleShape)
                    .semantics { contentDescription = resetCd }.clickable(onClick = onResetZoom)
                    .padding(horizontal = 11.dp, vertical = 7.dp),
            )
        }
        if (supportsLossless) {
            val losslessCd = stringResource(R.string.rich_media_lossless)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.clip(CircleShape)
                    .background(Color.White.copy(alpha = if (losslessActive) 0.26f else 0.14f))
                    .border(0.6.dp, Color.White.copy(alpha = if (losslessActive) 0.48f else 0.22f), CircleShape)
                    .semantics { contentDescription = losslessCd }.clickable(onClick = onToggleLossless)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            ) {
                Icon(MediaLightboxIcons.HdBadge, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.media_lightbox_png_short), color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (showRetry) CinemaIconButton(Icons.Rounded.Refresh, stringResource(R.string.rich_media_retry_hd_cd), onClick = onRetry)
        Spacer(Modifier.weight(1f))
        CinemaIconButton(MediaLightboxIcons.Download, stringResource(R.string.media_lightbox_save_gallery_cd), enabled = canExport && !exportBusy, loading = exportBusy, onClick = onSave)
        CinemaIconButton(Icons.Rounded.Share, stringResource(R.string.media_lightbox_share_cd), enabled = canExport && !exportBusy, onClick = onShare)
    }
}

@Composable
private fun GalleryThumbnailFilmstrip(
    gallery: List<PocketModels.RichMediaRef>,
    activeIndex: Int,
    messageId: String,
    resources: ChatResources,
    onSelectIndex: (Int) -> Unit,
) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = activeIndex.coerceAtLeast(0))
    LaunchedEffect(activeIndex) { runCatching { listState.animateScrollToItem(activeIndex) } }

    LazyRow(state = listState, horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 4.dp), modifier = Modifier.fillMaxWidth()) {
        itemsIndexed(gallery, key = { idx, ref -> "${ref.mediaId}|${ref.revision}|$idx" }) { index, ref ->
            val selected = index == activeIndex
            var thumb by remember(ref, resources) { mutableStateOf<Bitmap?>(resources.cachedRichMediaThumb(ref)) }
            LaunchedEffect(ref, resources) {
                if (thumb == null && (!ref.isPlayableClip || ref.supportsVariant(RichMediaVariant.POSTER))) {
                    resources.richMediaThumb(messageId, ref).first?.let { thumb = it }
                }
            }
            val itemCd = stringResource(R.string.media_lightbox_filmstrip_item_cd, index + 1, gallery.size)
            val shape = RoundedCornerShape(8.dp)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(44.dp).clip(shape).background(Color.White.copy(alpha = 0.12f))
                    .border(if (selected) 2.dp else 0.75.dp, if (selected) Color.White else Color.White.copy(alpha = 0.22f), shape)
                    .semantics { contentDescription = itemCd }.clickable { onSelectIndex(index) },
            ) {
                thumb?.let { bmp ->
                    Image(bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    if (!selected) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.34f)))
                }
                if (ref.isPlayableClip) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp).size(16.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.72f)),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
                    }
                }
            }
        }
    }
}

private fun buildImageSpecSubtitle(runtime: RichImagePageRuntime, loadingHdLabel: String): String? {
    if (runtime.lossless && !runtime.loadingFull && !runtime.failedFull && !runtime.pngDetail.isNullOrBlank()) return runtime.pngDetail
    if (runtime.loadingFull) return loadingHdLabel
    val bmp = runtime.fullBitmap ?: return null
    val dim = "${bmp.width}×${bmp.height}"
    return if (runtime.lossless) "$dim · PNG" else dim
}
