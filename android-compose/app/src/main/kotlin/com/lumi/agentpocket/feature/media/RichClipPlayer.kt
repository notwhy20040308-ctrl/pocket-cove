package com.lumi.agentpocket

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface as VideoSurface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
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
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lumi.agentpocket.core.theme.PocketDialog
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

internal sealed class LightboxVideoSource {
    data class RichClip(
        val sessionId: String,
        val ref: PocketModels.RichMediaRef,
        val resources: ChatResources,
        val messageId: String = "",
    ) : LightboxVideoSource()
    data class LocalFile(val file: File, val title: String, val mimeType: String = "video/mp4") : LightboxVideoSource()
}

/** Hardware [MediaPlayer] engine backed by [TextureView] for both streaming clips and local files. */
internal class PocketVideoEngine(
    private val clipReader: ClipRangeReader?,
    private val localFile: File?,
    private val onStatus: (PlaybackStatus) -> Unit,
    private val onDuration: (Long) -> Unit,
    private val onPosition: (Long) -> Unit,
    private val onVideoSize: (Int, Int) -> Unit,
    private val onFirstFrame: () -> Unit,
) : Closeable {
    private val thread = HandlerThread("PocketClipPlayer").apply { start() }
    private val worker = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private var player: MediaPlayer? = null
    private var activeSurface: VideoSurface? = null
    private var prepared = false
    private var currentSpeed = 1.0f
    private var currentMuted = false
    private var currentLooping = false

    private fun publish(action: () -> Unit) { main.post { if (!closed.get()) action() } }

    private inline fun runPrepared(crossinline block: (MediaPlayer) -> Unit) {
        worker.post { if (!closed.get() && prepared) player?.let { mp -> runCatching { block(mp) } } }
    }

    fun prepare(surface: VideoSurface, initialLooping: Boolean, initialMuted: Boolean, initialSpeed: Float) {
        worker.post {
            if (closed.get()) { runCatching { surface.release() }; return@post }
            activeSurface = surface
            currentLooping = initialLooping
            currentMuted = initialMuted
            currentSpeed = initialSpeed
            try {
                val mp = MediaPlayer().also { player = it }
                mp.setSurface(surface)
                mp.setOnPreparedListener { ready ->
                    if (closed.get()) return@setOnPreparedListener
                    prepared = true
                    val dur = ready.duration.toLong().coerceAtLeast(0L)
                    val vol = if (currentMuted) 0f else 1f
                    runCatching { ready.setVolume(vol, vol) }
                    runCatching { ready.isLooping = currentLooping }
                    runCatching { if (abs(currentSpeed - 1.0f) > 0.02f) ready.playbackParams = ready.playbackParams.setSpeed(currentSpeed) }
                    ready.start()
                    publish { onDuration(dur); onStatus(PlaybackStatus.Playing) }
                }
                mp.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) publish { onVideoSize(w, h) } }
                mp.setOnInfoListener { _, what, _ ->
                    when (what) {
                        MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> publish { onFirstFrame() }
                        MediaPlayer.MEDIA_INFO_BUFFERING_START -> publish { onStatus(PlaybackStatus.Buffering) }
                        MediaPlayer.MEDIA_INFO_BUFFERING_END -> publish {
                            onStatus(if (runCatching { mp.isPlaying }.getOrDefault(false)) PlaybackStatus.Playing else PlaybackStatus.Paused)
                        }
                    }
                    false
                }
                mp.setOnCompletionListener { completed ->
                    if (!closed.get() && !currentLooping) {
                        val dur = runCatching { completed.duration.toLong().coerceAtLeast(0L) }.getOrDefault(0L)
                        publish { if (dur > 0L) onPosition(dur); onStatus(PlaybackStatus.Ended) }
                    }
                }
                mp.setOnErrorListener { _, what, extra ->
                    android.util.Log.w("PocketVideoEngine", "MediaPlayer error what=$what extra=$extra local=${localFile != null}")
                    clipReader?.close()
                    publish { onStatus(PlaybackStatus.Failed) }
                    true
                }
                when {
                    localFile != null -> FileInputStream(localFile).use { fis -> mp.setDataSource(fis.fd) }
                    clipReader != null -> mp.setDataSource(object : MediaDataSource() {
                        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int) = clipReader.read(position, buffer, offset, size)
                        override fun getSize() = clipReader.size()
                        override fun close() = clipReader.close()
                    })
                    else -> throw IllegalStateException("No video source provided")
                }
                mp.prepareAsync()
            } catch (_: Exception) {
                clipReader?.close()
                publish { onStatus(PlaybackStatus.Failed) }
            }
        }
    }

    fun togglePlayPause() = runPrepared { mp ->
        try {
            if (mp.isPlaying) {
                mp.pause()
                val pos = runCatching { mp.currentPosition.toLong().coerceAtLeast(0L) }.getOrDefault(0L)
                publish { onPosition(pos); onStatus(PlaybackStatus.Paused) }
            } else {
                val dur = runCatching { mp.duration }.getOrDefault(0)
                if (dur > 0 && runCatching { mp.currentPosition }.getOrDefault(0) >= dur - 120) {
                    mp.seekTo(0L, MediaPlayer.SEEK_CLOSEST)
                    publish { onPosition(0L) }
                }
                mp.start()
                publish { onStatus(PlaybackStatus.Playing) }
            }
        } catch (_: IllegalStateException) {
            publish { onStatus(PlaybackStatus.Failed) }
        }
    }

    fun pause() = runPrepared { mp -> if (mp.isPlaying) { mp.pause(); publish { onStatus(PlaybackStatus.Paused) } } }

    fun seekTo(targetMs: Long) = runPrepared { mp ->
        val dur = runCatching { mp.duration.toLong() }.getOrDefault(0L)
        val clamped = if (dur > 0L) targetMs.coerceIn(0L, dur) else targetMs.coerceAtLeast(0L)
        mp.seekTo(clamped, MediaPlayer.SEEK_CLOSEST)
        publish { onPosition(clamped) }
    }

    fun setMuted(muted: Boolean) = worker.post {
        currentMuted = muted
        if (!closed.get()) runCatching { val v = if (muted) 0f else 1f; player?.setVolume(v, v) }
    }

    fun setLooping(looping: Boolean) = worker.post {
        currentLooping = looping
        if (!closed.get()) runCatching { player?.isLooping = looping }
    }

    fun setSpeed(speed: Float) = worker.post {
        currentSpeed = speed
        if (closed.get() || !prepared) return@post
        runCatching {
            val mp = player ?: return@post
            val wasPlaying = mp.isPlaying
            mp.playbackParams = mp.playbackParams.setSpeed(speed)
            if (!wasPlaying && mp.isPlaying) mp.pause()
        }
    }

    fun pollPosition() = runPrepared { mp ->
        if (mp.isPlaying) publish { onPosition(mp.currentPosition.toLong().coerceAtLeast(0L)) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        clipReader?.close()
        worker.post {
            runCatching { player?.setSurface(null) }
            runCatching { player?.release() }
            player = null
            runCatching { activeSurface?.release() }
            activeSurface = null
            thread.quitSafely()
        }
    }
}

private fun applyVideoMatrix(tv: TextureView?, viewW: Int, viewH: Int, vidW: Int, vidH: Int, mode: VideoFillMode) {
    if (tv == null || viewW <= 0 || viewH <= 0 || vidW <= 0 || vidH <= 0) return
    val (sx, sy) = computeVideoSurfaceScale(viewW, viewH, vidW, vidH, mode)
    tv.setTransform(Matrix().apply { setScale(sx, sy, viewW / 2f, viewH / 2f) })
}

@Composable
internal fun ImmersiveVideoStage(
    source: LightboxVideoSource,
    posterBitmap: Bitmap?,
    isActivePage: Boolean,
    hudState: VideoPlayerHudState,
    onHudStateChange: ((VideoPlayerHudState) -> VideoPlayerHudState) -> Unit,
    onToggleHud: () -> Unit,
    onUserInteraction: () -> Unit,
    onDismissDragVisuals: (DismissDragVisuals) -> Unit,
    onDismiss: () -> Unit,
    engineRef: MutableState<PocketVideoEngine?>,
    retryNonce: Int,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val dismissThresholdPx = with(LocalDensity.current) { 128.dp.toPx() }
    val latestHud by rememberUpdatedState(hudState)
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestOnToggleHud by rememberUpdatedState(onToggleHud)
    val latestOnInteraction by rememberUpdatedState(onUserInteraction)
    val latestOnHudChange by rememberUpdatedState(onHudStateChange)
    val latestOnDismissVisuals by rememberUpdatedState(onDismissDragVisuals)

    var firstFrameRendered by remember(source, retryNonce, isActivePage) { mutableStateOf(false) }
    var stageSize by remember { mutableStateOf(IntSize.Zero) }
    var videoSize by remember(source, retryNonce) { mutableStateOf(IntSize.Zero) }
    var textureViewRef by remember(source, retryNonce, isActivePage) { mutableStateOf<TextureView?>(null) }
    var activeSurfaceTexture by remember(source, retryNonce, isActivePage) { mutableStateOf<SurfaceTexture?>(null) }
    var surfaceSize by remember(source, retryNonce, isActivePage) { mutableStateOf(IntSize.Zero) }
    var resolvedClipFile by remember(source, retryNonce, isActivePage) { mutableStateOf((source as? LightboxVideoSource.LocalFile)?.file) }
    var useRangeFallback by remember(source, retryNonce, isActivePage) { mutableStateOf(false) }
    var dismissTransform by remember(source) { mutableStateOf(ImageViewportTransform("video-stage")) }
    var userSetLoop by remember(source) { mutableStateOf(false) }

    DisposableEffect(source, isActivePage) {
        val clip = (source as? LightboxVideoSource.RichClip)?.takeIf { isActivePage }
        clip?.resources?.pinRichMedia(clip.ref, RichMediaVariant.CLIP)
        onDispose { clip?.resources?.unpinRichMedia(clip.ref, RichMediaVariant.CLIP) }
    }
    LaunchedEffect(source, retryNonce, isActivePage) {
        if (!isActivePage || source !is LightboxVideoSource.RichClip) return@LaunchedEffect
        val hintedDur = source.ref.durationMs
        val initLoop = if (userSetLoop) latestHud.looping else defaultLoopingForDuration(hintedDur)
        latestOnHudChange { it.copy(status = PlaybackStatus.Loading, positionMs = 0L, durationMs = if (hintedDur > 0L) hintedDur else it.durationMs, looping = initLoop) }
        when (val outcome = source.resources.richMediaClipFile(source.messageId, source.ref)) {
            is RichMediaOutcome.Success -> resolvedClipFile = outcome.file
            null -> useRangeFallback = true
            else -> latestOnHudChange { it.copy(status = PlaybackStatus.Failed) }
        }
    }
    LaunchedEffect(activeSurfaceTexture, resolvedClipFile, useRangeFallback, retryNonce, isActivePage) {
        val st = activeSurfaceTexture ?: return@LaunchedEffect
        if (!isActivePage || (resolvedClipFile == null && !useRangeFallback)) return@LaunchedEffect
        val reader = if (useRangeFallback) (source as? LightboxVideoSource.RichClip)?.let { it.resources.openRichClip(it.sessionId, it.ref) } else null
        if (useRangeFallback && reader == null) { latestOnHudChange { it.copy(status = PlaybackStatus.Failed) }; return@LaunchedEffect }
        val hintedDur = (source as? LightboxVideoSource.RichClip)?.ref?.durationMs ?: 0L
        val initLoop = if (userSetLoop) latestHud.looping else defaultLoopingForDuration(hintedDur)
        latestOnHudChange { it.copy(status = PlaybackStatus.Loading, positionMs = 0L, durationMs = if (hintedDur > 0L) hintedDur else it.durationMs, looping = initLoop) }
        val engine = PocketVideoEngine(
            clipReader = reader,
            localFile = resolvedClipFile,
            onStatus = { next -> latestOnHudChange { it.copy(status = next) } },
            onDuration = { dur ->
                val loop = if (userSetLoop) latestHud.looping else defaultLoopingForDuration(dur)
                if (!userSetLoop && loop != initLoop) engineRef.value?.setLooping(loop)
                latestOnHudChange { it.copy(durationMs = dur, looping = loop) }
            },
            onPosition = { pos -> latestOnHudChange { if (it.isScrubbing) it else it.copy(positionMs = pos) } },
            onVideoSize = { vw, vh -> videoSize = IntSize(vw, vh); applyVideoMatrix(textureViewRef, surfaceSize.width, surfaceSize.height, vw, vh, latestHud.fillMode) },
            onFirstFrame = { firstFrameRendered = true },
        )
        engineRef.value?.close(); engineRef.value = engine
        engine.prepare(VideoSurface(st), initLoop, latestHud.muted, latestHud.playbackSpeed)
    }

    LaunchedEffect(textureViewRef, stageSize, videoSize, hudState.fillMode) {
        applyVideoMatrix(textureViewRef, stageSize.width, stageSize.height, videoSize.width, videoSize.height, hudState.fillMode)
    }
    LaunchedEffect(textureViewRef, isActivePage, hudState.status) {
        textureViewRef?.keepScreenOn = isActivePage && hudState.status == PlaybackStatus.Playing
    }
    LaunchedEffect(isActivePage, hudState.status, hudState.isScrubbing, engineRef.value) {
        if (!isActivePage || hudState.status != PlaybackStatus.Playing || hudState.isScrubbing) return@LaunchedEffect
        while (isActive) { engineRef.value?.pollPosition(); delay(200L) }
    }
    LaunchedEffect(hudState.seekFeedbackDeltaSec) {
        if (hudState.seekFeedbackDeltaSec != null) { delay(650L); latestOnHudChange { it.copy(seekFeedbackDeltaSec = null) } }
    }
    LaunchedEffect(hudState.looping) {
        if (hudState.durationMs > 0L && hudState.looping != defaultLoopingForDuration(hudState.durationMs)) userSetLoop = true
    }

    DisposableEffect(source, retryNonce, isActivePage, lifecycle) {
        if (!isActivePage) {
            engineRef.value?.close(); engineRef.value = null
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) engineRef.value?.pause() }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer); engineRef.value?.close(); engineRef.value = null }
        }
    }

    val visuals = dismissTransform.dismissVisuals()
    LaunchedEffect(visuals) { latestOnDismissVisuals(visuals) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { stageSize = it }
            .pointerInput(source, isActivePage, stageSize) {
                detectTapGestures(
                    onTap = { latestOnToggleHud() },
                    onDoubleTap = { tap ->
                        if (!isActivePage) return@detectTapGestures
                        latestOnInteraction()
                        val st = latestHud
                        when (resolveDoubleTapZone(tap.x, stageSize.width)) {
                            VideoDoubleTapZone.SeekBack -> {
                                val target = computeClampedSeekMs(st.displayedPositionMs, -VIDEO_SKIP_DELTA_MS, st.durationMs)
                                engineRef.value?.seekTo(target)
                                latestOnHudChange { it.copy(positionMs = target, seekFeedbackDeltaSec = -5) }
                            }
                            VideoDoubleTapZone.SeekForward -> {
                                val target = computeClampedSeekMs(st.displayedPositionMs, VIDEO_SKIP_DELTA_MS, st.durationMs)
                                engineRef.value?.seekTo(target)
                                latestOnHudChange { it.copy(positionMs = target, seekFeedbackDeltaSec = 5) }
                            }
                            VideoDoubleTapZone.TogglePlay -> engineRef.value?.togglePlayPause()
                        }
                    },
                )
            }
            .pointerInput(source, dismissThresholdPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                    var totalDx = 0f
                    var totalDy = 0f
                    var lockedDismiss = false
                    val slop = viewConfiguration.touchSlop
                    while (true) {
                        val event = awaitPointerEvent()
                        val active = event.changes.count { it.pressed }
                        if (active == 0) {
                            if (lockedDismiss) {
                                if (dismissTransform.shouldDismissOnDragEnd(dismissThresholdPx, tracker.calculateVelocity().y)) latestOnDismiss()
                                else dismissTransform = dismissTransform.resetDismissDrag()
                            }
                            break
                        }
                        if (active > 1) { if (lockedDismiss) dismissTransform = dismissTransform.resetDismissDrag(); break }
                        val change = event.changes.first()
                        val pan = event.calculatePan()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        if (!lockedDismiss) {
                            totalDx += pan.x; totalDy += pan.y
                            if (abs(totalDy) > slop && totalDy > 0f && abs(totalDy) > abs(totalDx) * 1.25f) lockedDismiss = true
                            else if (abs(totalDx) > slop && abs(totalDx) >= abs(totalDy)) break
                        }
                        if (lockedDismiss) {
                            dismissTransform = dismissTransform.applyDismissDrag(pan.y)
                            if (change.positionChanged()) change.consume()
                        }
                    }
                }
            },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize().graphicsLayer { translationY = visuals.translationY; scaleX = visuals.scale; scaleY = visuals.scale },
        ) {
            if (isActivePage && hudState.status != PlaybackStatus.Failed) {
                key(source, retryNonce) {
                    AndroidView(
                        factory = { viewContext ->
                            TextureView(viewContext).apply {
                                isOpaque = false
                                textureViewRef = this
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                        surfaceSize = IntSize(w, h)
                                        activeSurfaceTexture = st
                                    }

                                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                                        surfaceSize = IntSize(w, h)
                                        applyVideoMatrix(this@apply, w, h, videoSize.width, videoSize.height, latestHud.fillMode)
                                    }

                                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                        activeSurfaceTexture = null; engineRef.value?.close(); engineRef.value = null; return true
                                    }

                                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) { if (!firstFrameRendered) firstFrameRendered = true }
                                }
                            }
                        },
                        onRelease = { tv -> tv.keepScreenOn = false; engineRef.value?.close(); engineRef.value = null },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            if (posterBitmap != null && (!isActivePage || !firstFrameRendered || hudState.status == PlaybackStatus.Failed)) {
                Image(
                    bitmap = posterBitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = if (hudState.fillMode == VideoFillMode.Fill) ContentScale.Crop else ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        VideoStageCenterOverlay(isActivePage, hudState, { latestOnInteraction(); engineRef.value?.togglePlayPause() }, onRetry)

        val seekDelta = hudState.seekFeedbackDeltaSec
        AnimatedVisibility(
            visible = seekDelta != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(if ((seekDelta ?: 0) < 0) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 28.dp),
        ) {
            if (seekDelta != null) {
                Text(
                    text = stringResource(if (seekDelta < 0) R.string.media_lightbox_seek_back_badge else R.string.media_lightbox_seek_forward_badge),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    modifier = Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.64f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.24f), CircleShape).padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
    }
}

@Composable
private fun VideoStageCenterOverlay(isActivePage: Boolean, hudState: VideoPlayerHudState, onTogglePlay: () -> Unit, onRetry: () -> Unit) {
    when {
        !isActivePage -> Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(56.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.52f))
                .border(1.dp, Color.White.copy(alpha = 0.28f), CircleShape),
        ) {
            Icon(Icons.Rounded.PlayArrow, stringResource(R.string.media_lightbox_play_cd), tint = Color.White, modifier = Modifier.size(30.dp))
        }
        hudState.status == PlaybackStatus.Loading || hudState.status == PlaybackStatus.Buffering ->
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.6.dp, modifier = Modifier.size(34.dp))
        hudState.status == PlaybackStatus.Failed -> Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.72f))
                .border(0.8.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(16.dp)).padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            Text(stringResource(R.string.rich_media_clip_failed), color = Color.White.copy(alpha = 0.88f), fontSize = 13.5.sp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.18f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.28f), CircleShape).clickable(onClick = onRetry)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Rounded.Refresh, stringResource(R.string.common_retry), tint = Color.White, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.common_retry), color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        (hudState.status == PlaybackStatus.Paused || hudState.status == PlaybackStatus.Ended) && hudState.hudVisible -> Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(58.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.56f))
                .border(1.dp, Color.White.copy(alpha = 0.30f), CircleShape).clickable(onClick = onTogglePlay),
        ) {
            Icon(
                imageVector = if (hudState.status == PlaybackStatus.Ended) Icons.Rounded.Refresh else Icons.Rounded.PlayArrow,
                contentDescription = stringResource(R.string.media_lightbox_play_cd),
                tint = Color.White,
                modifier = Modifier.size(30.dp),
            )
        }
    }
}

/** High-contrast bespoke cinema timeline scrubber rendered on Canvas (0 raw M3 Slider). */
@Composable
internal fun CinemaTimelineScrubber(
    fraction: Float,
    enabled: Boolean,
    isScrubbing: Boolean,
    contentDescriptionText: String,
    onScrubFraction: (Float) -> Unit,
    onScrubFinished: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var widthPx by remember { mutableIntStateOf(0) }
    var lastFraction by remember { mutableStateOf(fraction) }
    val latestOnScrub by rememberUpdatedState(onScrubFraction)
    val latestOnFinished by rememberUpdatedState(onScrubFinished)
    val clamped = fraction.coerceIn(0f, 1f)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(34.dp)
            .onSizeChanged { widthPx = it.width }
            .semantics { contentDescription = contentDescriptionText; progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f) }
            .pointerInput(enabled, widthPx) {
                if (!enabled || widthPx <= 0) return@pointerInput
                detectTapGestures { offset ->
                    val next = (offset.x / widthPx.toFloat()).coerceIn(0f, 1f)
                    lastFraction = next; latestOnScrub(next); latestOnFinished(next)
                }
            }
            .pointerInput(enabled, widthPx) {
                if (!enabled || widthPx <= 0) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { o -> val n = (o.x / widthPx.toFloat()).coerceIn(0f, 1f); lastFraction = n; latestOnScrub(n) },
                    onHorizontalDrag = { c, _ -> c.consume(); val n = (c.position.x / widthPx.toFloat()).coerceIn(0f, 1f); lastFraction = n; latestOnScrub(n) },
                    onDragEnd = { latestOnFinished(lastFraction) },
                    onDragCancel = { latestOnFinished(lastFraction) },
                )
            },
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(20.dp)) {
            val cy = size.height / 2f
            val stroke = (if (isScrubbing) 4.5.dp else 3.dp).toPx()
            val radius = (if (isScrubbing) 7.dp else 5.dp).toPx()
            val startX = radius
            val endX = (size.width - radius).coerceAtLeast(startX)
            val activeX = startX + (endX - startX) * clamped
            drawLine(Color.White.copy(alpha = if (enabled) 0.24f else 0.14f), Offset(startX, cy), Offset(endX, cy), stroke, StrokeCap.Round)
            if (activeX > startX) drawLine(Color.White.copy(alpha = if (enabled) 0.96f else 0.45f), Offset(startX, cy), Offset(activeX, cy), stroke, StrokeCap.Round)
            if (enabled) drawCircle(Color.White, radius, Offset(activeX, cy))
        }
    }
}

@Composable
internal fun VideoBottomCinemaControls(
    hudState: VideoPlayerHudState,
    engine: PocketVideoEngine?,
    exportBusy: Boolean,
    canExport: Boolean,
    onInteraction: () -> Unit,
    onHudChange: (VideoPlayerHudState) -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrubberEnabled = hudState.durationMs > 0L && hudState.status != PlaybackStatus.Failed
    val speedLabel = formatPlaybackSpeed(hudState.playbackSpeed)
    val speedActive = abs(hudState.playbackSpeed - 1.0f) > 0.05f

    @Composable
    fun DockIcon(icon: ImageVector, cdRes: Int, active: Boolean = false, enabled: Boolean = true, loading: Boolean = false, iconSize: Int = 17, onClick: () -> Unit) =
        CinemaIconButton(icon, stringResource(cdRes), onClick = onClick, active = active, enabled = enabled, loading = loading, sizeDp = 34.dp, iconSizeDp = iconSize.dp)

    fun seekBy(deltaMs: Long) {
        onInteraction()
        val target = computeClampedSeekMs(hudState.displayedPositionMs, deltaMs, hudState.durationMs)
        engine?.seekTo(target)
        onHudChange(hudState.copy(positionMs = target, seekFeedbackDeltaSec = (deltaMs / 1_000L).toInt()))
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Text(formatMediaTimecode(hudState.displayedPositionMs), color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, style = TextStyle(fontFeatureSettings = "tnum"))
            CinemaTimelineScrubber(
                fraction = hudState.progressFraction,
                enabled = scrubberEnabled,
                isScrubbing = hudState.isScrubbing,
                contentDescriptionText = stringResource(R.string.media_lightbox_scrubber_cd),
                onScrubFraction = { f -> onInteraction(); onHudChange(hudState.copy(isScrubbing = true, scrubbingPositionMs = computeScrubTargetMs(f, hudState.durationMs))) },
                onScrubFinished = { f ->
                    onInteraction()
                    val target = computeScrubTargetMs(f, hudState.durationMs)
                    engine?.seekTo(target)
                    onHudChange(hudState.copy(isScrubbing = false, scrubbingPositionMs = null, positionMs = target))
                },
                modifier = Modifier.weight(1f),
            )
            Text(formatMediaTimecode(hudState.durationMs), color = Color.White.copy(alpha = 0.72f), fontSize = 11.5.sp, fontWeight = FontWeight.Medium, style = TextStyle(fontFeatureSettings = "tnum"))
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            DockIcon(
                icon = if (hudState.status == PlaybackStatus.Playing) MediaLightboxIcons.Pause else Icons.Rounded.PlayArrow,
                cdRes = if (hudState.status == PlaybackStatus.Playing) R.string.media_lightbox_pause_cd else R.string.media_lightbox_play_cd,
                active = true,
                iconSize = 19,
            ) { onInteraction(); engine?.togglePlayPause() }
            DockIcon(MediaLightboxIcons.Replay5, R.string.media_lightbox_skip_back_cd, iconSize = 18) { seekBy(-VIDEO_SKIP_DELTA_MS) }
            DockIcon(MediaLightboxIcons.Forward5, R.string.media_lightbox_skip_forward_cd, iconSize = 18) { seekBy(VIDEO_SKIP_DELTA_MS) }
            DockIcon(
                MediaLightboxIcons.Repeat,
                if (hudState.looping) R.string.media_lightbox_loop_on_cd else R.string.media_lightbox_loop_off_cd,
                active = hudState.looping,
            ) { onInteraction(); val next = !hudState.looping; engine?.setLooping(next); onHudChange(hudState.copy(looping = next)) }

            val speedCd = stringResource(R.string.media_lightbox_speed_cd, speedLabel)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.defaultMinSize(minWidth = 36.dp, minHeight = 34.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = if (speedActive) 0.24f else 0.10f))
                    .border(0.6.dp, Color.White.copy(alpha = if (speedActive) 0.44f else 0.18f), CircleShape)
                    .semantics { contentDescription = speedCd }
                    .clickable {
                        onInteraction()
                        val updated = hudState.cyclePlaybackSpeed()
                        engine?.setSpeed(updated.playbackSpeed)
                        onHudChange(updated)
                    }.padding(horizontal = 7.dp, vertical = 6.dp),
            ) {
                Text(speedLabel, color = if (speedActive) Color.White else Color.White.copy(alpha = 0.85f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, style = TextStyle(fontFeatureSettings = "tnum"))
            }

            DockIcon(
                if (hudState.muted) MediaLightboxIcons.VolumeOff else MediaLightboxIcons.VolumeUp,
                if (hudState.muted) R.string.media_lightbox_unmute_cd else R.string.media_lightbox_mute_cd,
                active = hudState.muted,
            ) { onInteraction(); val next = !hudState.muted; engine?.setMuted(next); onHudChange(hudState.copy(muted = next)) }
            DockIcon(
                if (hudState.fillMode == VideoFillMode.Fill) MediaLightboxIcons.CropFill else MediaLightboxIcons.FitScreen,
                if (hudState.fillMode == VideoFillMode.Fill) R.string.media_lightbox_fit_screen_cd else R.string.media_lightbox_fill_screen_cd,
                active = hudState.fillMode == VideoFillMode.Fill,
            ) { onInteraction(); onHudChange(hudState.toggleFillMode()) }
            DockIcon(MediaLightboxIcons.Download, R.string.media_lightbox_save_gallery_cd, enabled = canExport && !exportBusy, loading = exportBusy, onClick = onSave)
            DockIcon(Icons.Rounded.Share, R.string.media_lightbox_share_cd, enabled = canExport && !exportBusy, onClick = onShare)
        }
    }
}

/** Full-screen immersive video player dialog for local cached video attachments (`AttachmentPreview`). */
@Composable
internal fun ImmersiveVideoPlayerDialog(file: File, title: String, mimeType: String = "video/mp4", onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val source = remember(file, title, mimeType) { LightboxVideoSource.LocalFile(file, title, mimeType) }
    var hudState by remember(source) { mutableStateOf(VideoPlayerHudState()) }
    var hudInteractionNonce by remember(source) { mutableIntStateOf(0) }
    var retryNonce by remember(source) { mutableIntStateOf(0) }
    var backdropAlpha by remember(source) { mutableStateOf(IMAGE_DISMISS_BASE_BACKDROP_ALPHA) }
    var exportBusy by remember(source) { mutableStateOf(false) }
    var feedbackToast by remember(source) { mutableStateOf<String?>(null) }
    val engineRef = remember(source) { mutableStateOf<PocketVideoEngine?>(null) }

    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mimeType.ifBlank { "video/mp4" })) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            exportBusy = true
            val ok = MediaExportHelper.copyFileToUri(context, file, uri)
            exportBusy = false
            feedbackToast = context.localizedString(if (ok) R.string.media_lightbox_saved_gallery else R.string.media_lightbox_save_failed)
        }
    }

    LaunchedEffect(feedbackToast) { if (feedbackToast != null) { delay(2_400L); feedbackToast = null } }
    LaunchedEffect(hudState.hudVisible, hudState.status, hudState.isScrubbing, hudInteractionNonce) {
        if (hudState.hudVisible && shouldAutoHideHud(hudState.status, hudState.isScrubbing)) {
            delay(VIDEO_HUD_AUTO_HIDE_DELAY_MS)
            hudState = hudState.copy(hudVisible = false)
        }
    }

    PocketDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ProvideAppLanguageLocals {
            val (isLandscape, toggleLandscape) = rememberLightboxOrientationController()
            Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = backdropAlpha))) {
                ImmersiveVideoStage(
                    source = source,
                    posterBitmap = null,
                    isActivePage = true,
                    hudState = hudState.copy(isLandscape = isLandscape),
                    onHudStateChange = { reducer -> hudState = reducer(hudState) },
                    onToggleHud = { hudInteractionNonce++; hudState = hudState.copy(hudVisible = !hudState.hudVisible) },
                    onUserInteraction = { hudInteractionNonce++ },
                    onDismissDragVisuals = { visuals -> backdropAlpha = visuals.backdropAlpha },
                    onDismiss = onDismiss,
                    engineRef = engineRef,
                    retryNonce = retryNonce,
                    onRetry = { hudInteractionNonce++; hudState = hudState.copy(status = PlaybackStatus.Loading); retryNonce++ },
                )

                AnimatedVisibility(hudState.hudVisible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
                    CinemaTopOverlayBar(
                        title = title.ifBlank { stringResource(R.string.rich_media_clip) },
                        counterLabel = null,
                        subtitle = buildVideoSpecSubtitle(hudState),
                        loadingIndicator = false,
                        isLandscape = isLandscape,
                        onToggleLandscape = { hudInteractionNonce++; toggleLandscape() },
                        onClose = onDismiss,
                    )
                }

                AnimatedVisibility(hudState.hudVisible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.84f))))
                            .navigationBarsPadding().displayCutoutPadding().padding(horizontal = 12.dp, vertical = 12.dp),
                    ) {
                        CinemaFeedbackToastPill(message = feedbackToast)
                        VideoBottomCinemaControls(
                            hudState = hudState,
                            engine = engineRef.value,
                            exportBusy = exportBusy,
                            canExport = file.isFile,
                            onInteraction = { hudInteractionNonce++ },
                            onHudChange = { hudState = it },
                            onSave = {
                                hudInteractionNonce++
                                if (exportBusy) return@VideoBottomCinemaControls
                                scope.launch {
                                    exportBusy = true
                                    val result = MediaExportHelper.saveMediaToDeviceGallery(context, file, title, mimeType, isVideo = true)
                                    exportBusy = false
                                    when (result) {
                                        is MediaGallerySaveResult.Saved -> feedbackToast = context.localizedString(R.string.media_lightbox_saved_gallery)
                                        is MediaGallerySaveResult.NeedsSafFallback -> safLauncher.launch(result.displayName)
                                        is MediaGallerySaveResult.Failed -> feedbackToast = result.message
                                    }
                                }
                            },
                            onShare = {
                                hudInteractionNonce++
                                if (exportBusy) return@VideoBottomCinemaControls
                                scope.launch {
                                    exportBusy = true
                                    val ok = MediaExportHelper.shareMediaFile(context, file, title, mimeType)
                                    exportBusy = false
                                    if (!ok) feedbackToast = context.localizedString(R.string.media_lightbox_share_failed)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun RichClipDialog(item: OpenedRichMediaImage, resources: ChatResources, onDismiss: () -> Unit) {
    ImmersiveRichMediaGalleryDialog(item = item, resources = resources, onDismiss = onDismiss)
}
