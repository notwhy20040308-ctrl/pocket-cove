package com.lumi.agentpocket

import java.util.Locale

internal const val IMAGE_ZOOM_MIN: Float = 1f
internal const val IMAGE_ZOOM_MAX: Float = 6f
internal const val IMAGE_DOUBLE_TAP_SCALE: Float = 2.5f
internal const val IMAGE_UNZOOMED_EPSILON: Float = 1.02f
internal const val IMAGE_DISMISS_MAX_DRAG_PX: Float = 360f
internal const val IMAGE_DISMISS_MIN_SCALE: Float = 0.78f
internal const val IMAGE_DISMISS_BASE_BACKDROP_ALPHA: Float = 0.96f
internal const val IMAGE_DISMISS_MIN_BACKDROP_ALPHA: Float = 0.25f
internal const val IMAGE_DISMISS_DEFAULT_VELOCITY_PX_PER_SEC: Float = 1_200f

internal const val SHORT_CLIP_AUTO_LOOP_MAX_MS: Long = 15_000L
internal const val VIDEO_SKIP_DELTA_MS: Long = 5_000L
internal const val VIDEO_HUD_AUTO_HIDE_DELAY_MS: Long = 3_000L
internal val VIDEO_PLAYBACK_SPEEDS: List<Float> = listOf(0.5f, 1.0f, 1.5f, 2.0f)

internal data class DismissDragVisuals(
    val translationY: Float,
    val scale: Float,
    val backdropAlpha: Float,
    val progress: Float,
)

/**
 * Pure JVM-testable viewport transform & vertical-dismiss state machine for full-screen images.
 *
 * - Supports focal-point double-tap toggle (`1f <-> 2.5f`), focal pinch-to-zoom (`1f..6f`),
 *   clamped pan, and identity reconciliation that preserves zoom/pan across thumb -> full swaps.
 * - Supports downward drag-to-dismiss strictly while unzoomed (`scale <= 1.02f`).
 */
internal data class ImageViewportTransform(
    val identityKey: String,
    val scale: Float = IMAGE_ZOOM_MIN,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val dismissDragY: Float = 0f,
) {
    val isZoomed: Boolean
        get() = scale > IMAGE_UNZOOMED_EPSILON

    val allowPagerSwipe: Boolean
        get() = shouldAllowPagerSwipe(scale = scale, dismissDragY = dismissDragY)

    fun resetZoom(): ImageViewportTransform = copy(
        scale = IMAGE_ZOOM_MIN,
        offsetX = 0f,
        offsetY = 0f,
        dismissDragY = 0f,
    )

    fun reconcileIdentity(nextIdentityKey: String): ImageViewportTransform =
        if (nextIdentityKey == identityKey) this else ImageViewportTransform(identityKey = nextIdentityKey)

    fun toggleDoubleTapZoom(
        tapX: Float,
        tapY: Float,
        viewportW: Int,
        viewportH: Int,
        targetScale: Float = IMAGE_DOUBLE_TAP_SCALE,
    ): ImageViewportTransform {
        if (scale > 1.15f) {
            return resetZoom()
        }
        val nextScale = targetScale.coerceIn(IMAGE_ZOOM_MIN, IMAGE_ZOOM_MAX)
        if (viewportW <= 0 || viewportH <= 0 || nextScale <= 1.01f) {
            return copy(scale = nextScale, offsetX = 0f, offsetY = 0f, dismissDragY = 0f)
        }
        val centerX = viewportW / 2f
        val centerY = viewportH / 2f
        val clampedTapX = tapX.coerceIn(0f, viewportW.toFloat())
        val clampedTapY = tapY.coerceIn(0f, viewportH.toFloat())
        // Anchor tapped pixel under the finger: screen(p) = center + (p - center) * s + offset == p
        val rawOffsetX = -(clampedTapX - centerX) * (nextScale - 1f)
        val rawOffsetY = -(clampedTapY - centerY) * (nextScale - 1f)
        return clampOffsets(nextScale, rawOffsetX, rawOffsetY, viewportW, viewportH)
    }

    fun applyPinchAndPan(
        zoomChange: Float,
        panX: Float,
        panY: Float,
        viewportW: Int,
        viewportH: Int,
        centroidX: Float = viewportW / 2f,
        centroidY: Float = viewportH / 2f,
    ): ImageViewportTransform {
        val safeZoom = if (zoomChange.isFinite() && zoomChange > 0f) zoomChange else 1f
        val nextScale = (scale * safeZoom).coerceIn(IMAGE_ZOOM_MIN, IMAGE_ZOOM_MAX)
        if (nextScale <= 1.01f) {
            return copy(scale = nextScale, offsetX = 0f, offsetY = 0f, dismissDragY = 0f)
        }
        if (viewportW <= 0 || viewportH <= 0) {
            return copy(scale = nextScale, offsetX = 0f, offsetY = 0f, dismissDragY = 0f)
        }
        val ratio = nextScale / scale.coerceAtLeast(IMAGE_ZOOM_MIN)
        val centerX = viewportW / 2f
        val centerY = viewportH / 2f
        val rawOffsetX = (centroidX - centerX) * (1f - ratio) + offsetX * ratio + panX
        val rawOffsetY = (centroidY - centerY) * (1f - ratio) + offsetY * ratio + panY
        return clampOffsets(nextScale, rawOffsetX, rawOffsetY, viewportW, viewportH)
    }

    fun applyDismissDrag(deltaY: Float): ImageViewportTransform {
        if (scale > IMAGE_UNZOOMED_EPSILON) return this
        val nextDrag = (dismissDragY + deltaY).coerceAtLeast(0f)
        return copy(dismissDragY = nextDrag)
    }

    fun resetDismissDrag(): ImageViewportTransform =
        if (dismissDragY == 0f) this else copy(dismissDragY = 0f)

    fun dismissVisuals(maxDragPx: Float = IMAGE_DISMISS_MAX_DRAG_PX): DismissDragVisuals {
        if (scale > IMAGE_UNZOOMED_EPSILON || dismissDragY <= 0f) {
            return DismissDragVisuals(
                translationY = 0f,
                scale = 1f,
                backdropAlpha = IMAGE_DISMISS_BASE_BACKDROP_ALPHA,
                progress = 0f,
            )
        }
        val progress = (dismissDragY / maxDragPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val shrinkScale = 1f - (1f - IMAGE_DISMISS_MIN_SCALE) * progress
        val alpha = IMAGE_DISMISS_BASE_BACKDROP_ALPHA -
            (IMAGE_DISMISS_BASE_BACKDROP_ALPHA - IMAGE_DISMISS_MIN_BACKDROP_ALPHA) * progress
        return DismissDragVisuals(
            translationY = dismissDragY,
            scale = shrinkScale,
            backdropAlpha = alpha,
            progress = progress,
        )
    }

    fun shouldDismissOnDragEnd(
        thresholdPx: Float,
        velocityY: Float = 0f,
        velocityThresholdPxPerSec: Float = IMAGE_DISMISS_DEFAULT_VELOCITY_PX_PER_SEC,
    ): Boolean {
        if (scale > IMAGE_UNZOOMED_EPSILON || dismissDragY <= 0f) return false
        return dismissDragY >= thresholdPx.coerceAtLeast(1f) || velocityY >= velocityThresholdPxPerSec
    }

    private fun clampOffsets(
        nextScale: Float,
        rawX: Float,
        rawY: Float,
        viewportW: Int,
        viewportH: Int,
    ): ImageViewportTransform {
        val maxX = ((viewportW * (nextScale - 1f)) / 2f).coerceAtLeast(0f)
        val maxY = ((viewportH * (nextScale - 1f)) / 2f).coerceAtLeast(0f)
        return copy(
            scale = nextScale,
            offsetX = rawX.coerceIn(-maxX, maxX),
            offsetY = rawY.coerceIn(-maxY, maxY),
            dismissDragY = 0f,
        )
    }
}

internal fun shouldAllowPagerSwipe(scale: Float, dismissDragY: Float = 0f): Boolean =
    scale <= IMAGE_UNZOOMED_EPSILON && dismissDragY <= 0.5f

internal enum class PlaybackStatus {
    Loading,
    Playing,
    Buffering,
    Paused,
    Ended,
    Failed,
}

internal enum class VideoFillMode {
    Fit,
    Fill,
}

internal enum class VideoDoubleTapZone {
    SeekBack,
    TogglePlay,
    SeekForward,
}

internal data class VideoPlayerHudState(
    val status: PlaybackStatus = PlaybackStatus.Loading,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val scrubbingPositionMs: Long? = null,
    val isScrubbing: Boolean = false,
    val muted: Boolean = false,
    val looping: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val fillMode: VideoFillMode = VideoFillMode.Fit,
    val isLandscape: Boolean = false,
    val hudVisible: Boolean = true,
    val seekFeedbackDeltaSec: Int? = null,
) {
    val displayedPositionMs: Long
        get() {
            val raw = (scrubbingPositionMs ?: positionMs).coerceAtLeast(0L)
            return if (durationMs > 0L) raw.coerceAtMost(durationMs) else raw
        }

    val progressFraction: Float
        get() = if (durationMs <= 0L) {
            0f
        } else {
            (displayedPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        }

    fun cyclePlaybackSpeed(): VideoPlayerHudState =
        copy(playbackSpeed = nextPlaybackSpeed(playbackSpeed))

    fun toggleFillMode(): VideoPlayerHudState =
        copy(fillMode = if (fillMode == VideoFillMode.Fit) VideoFillMode.Fill else VideoFillMode.Fit)
}

internal fun defaultLoopingForDuration(durationMs: Long): Boolean =
    durationMs in 1L..SHORT_CLIP_AUTO_LOOP_MAX_MS

internal fun nextPlaybackSpeed(current: Float): Float {
    var nearestIdx = 0
    var bestDelta = Float.MAX_VALUE
    for (i in VIDEO_PLAYBACK_SPEEDS.indices) {
        val delta = kotlin.math.abs(VIDEO_PLAYBACK_SPEEDS[i] - current)
        if (delta < bestDelta) {
            bestDelta = delta
            nearestIdx = i
        }
    }
    return VIDEO_PLAYBACK_SPEEDS[(nearestIdx + 1) % VIDEO_PLAYBACK_SPEEDS.size]
}

internal fun formatPlaybackSpeed(speed: Float): String = when {
    kotlin.math.abs(speed - 0.5f) < 0.05f -> "0.5×"
    kotlin.math.abs(speed - 1.0f) < 0.05f -> "1×"
    kotlin.math.abs(speed - 1.5f) < 0.05f -> "1.5×"
    kotlin.math.abs(speed - 2.0f) < 0.05f -> "2×"
    else -> String.format(Locale.US, "%.1f×", speed)
}

internal fun formatMediaTimecode(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0L) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

internal fun computeClampedSeekMs(currentMs: Long, deltaMs: Long, durationMs: Long): Long {
    val raw = currentMs + deltaMs
    return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw.coerceAtLeast(0L)
}

internal fun computeScrubTargetMs(fraction: Float, durationMs: Long): Long {
    if (durationMs <= 0L) return 0L
    val clamped = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    return (clamped * durationMs.toFloat()).toLong().coerceIn(0L, durationMs)
}

internal fun shouldAutoHideHud(status: PlaybackStatus, isScrubbing: Boolean): Boolean =
    status == PlaybackStatus.Playing && !isScrubbing

internal fun resolveDoubleTapZone(tapX: Float, widthPx: Int): VideoDoubleTapZone {
    if (widthPx <= 0) return VideoDoubleTapZone.TogglePlay
    val ratio = (tapX / widthPx.toFloat()).coerceIn(0f, 1f)
    return when {
        ratio < 0.30f -> VideoDoubleTapZone.SeekBack
        ratio > 0.70f -> VideoDoubleTapZone.SeekForward
        else -> VideoDoubleTapZone.TogglePlay
    }
}

/**
 * Computes `(scaleX, scaleY)` for a [android.view.TextureView] filling `(viewW, viewH)` so a video
 * with natural dimensions `(videoW, videoH)` displays cleanly in [VideoFillMode.Fit] or [VideoFillMode.Fill].
 */
internal fun computeVideoSurfaceScale(
    viewW: Int,
    viewH: Int,
    videoW: Int,
    videoH: Int,
    fillMode: VideoFillMode,
): Pair<Float, Float> {
    if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0) return 1f to 1f
    val viewAspect = viewW.toFloat() / viewH.toFloat()
    val videoAspect = videoW.toFloat() / videoH.toFloat()
    return when (fillMode) {
        VideoFillMode.Fit -> if (videoAspect > viewAspect) {
            1f to (viewAspect / videoAspect)
        } else {
            (videoAspect / viewAspect) to 1f
        }
        VideoFillMode.Fill -> if (videoAspect > viewAspect) {
            (videoAspect / viewAspect) to 1f
        } else {
            1f to (viewAspect / videoAspect)
        }
    }
}

internal fun normalizeLightboxGallery(
    ref: PocketModels.RichMediaRef,
    gallery: List<PocketModels.RichMediaRef>,
    initialIndex: Int,
): Pair<List<PocketModels.RichMediaRef>, Int> {
    if (gallery.isEmpty()) return listOf(ref) to 0
    return gallery to initialIndex.coerceIn(0, gallery.lastIndex)
}

internal fun buildVideoSpecSubtitle(hudState: VideoPlayerHudState): String? {
    val parts = mutableListOf<String>()
    if (hudState.durationMs > 0L) parts.add(formatMediaTimecode(hudState.durationMs))
    if (kotlin.math.abs(hudState.playbackSpeed - 1.0f) > 0.05f) parts.add(formatPlaybackSpeed(hudState.playbackSpeed))
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

internal fun isVideoAttachment(mimeType: String, fileName: String): Boolean {
    if (mimeType.startsWith("video/", ignoreCase = true)) return true
    val lower = fileName.lowercase(Locale.ROOT)
    return lower.endsWith(".mp4") ||
        lower.endsWith(".webm") ||
        lower.endsWith(".mov") ||
        lower.endsWith(".mkv") ||
        lower.endsWith(".m4v")
}

internal fun isAudioAttachment(mimeType: String, fileName: String): Boolean {
    if (mimeType.startsWith("audio/", ignoreCase = true)) return true
    val lower = fileName.lowercase(Locale.ROOT)
    return lower.endsWith(".mp3") ||
        lower.endsWith(".wav") ||
        lower.endsWith(".m4a") ||
        lower.endsWith(".ogg") ||
        lower.endsWith(".flac") ||
        lower.endsWith(".aac")
}

/**
 * Ref-counted orientation lock coordinator for full-screen media lightboxes (P-3M9).
 *
 * Rotating a phone from portrait (~400dp) to landscape (~900dp) crosses the Compact <-> Expanded
 * shell breakpoint, disposing the phone sheet branch and mounting the wide branch in the same
 * frame. Deferring restore until the next looper tick (when [activeSessions] is still 0) keeps
 * landscape locked across layout branch switches while guaranteeing clean restoration on dismiss.
 */
internal class LightboxOrientationCoordinator(
    private val postToMain: (() -> Unit) -> Unit,
    private val onLandscapeStateChanged: (Boolean) -> Unit = {},
) {
    private var activeSessions = 0
    private var capturedOriginal: Int? = null
    private var landscapeLocked = false
    private var applyOrientation: ((Int) -> Unit)? = null

    val isLandscape: Boolean
        get() = landscapeLocked

    fun attach(currentRequestedOrientation: Int, apply: (Int) -> Unit) {
        if (activeSessions == 0 && capturedOriginal == null) {
            capturedOriginal = currentRequestedOrientation
        }
        activeSessions++
        applyOrientation = apply
        onLandscapeStateChanged(landscapeLocked)
    }

    fun toggle(landscapeConstant: Int, unspecifiedConstant: Int): Boolean {
        val next = !landscapeLocked
        landscapeLocked = next
        onLandscapeStateChanged(next)
        val target = if (next) landscapeConstant else (capturedOriginal ?: unspecifiedConstant)
        applyOrientation?.invoke(target)
        return next
    }

    fun detach(unspecifiedConstant: Int) {
        activeSessions = (activeSessions - 1).coerceAtLeast(0)
        if (activeSessions == 0) {
            postToMain {
                if (activeSessions == 0) {
                    val restoreTarget = capturedOriginal ?: unspecifiedConstant
                    val shouldRestore = landscapeLocked
                    landscapeLocked = false
                    capturedOriginal = null
                    onLandscapeStateChanged(false)
                    if (shouldRestore) {
                        applyOrientation?.invoke(restoreTarget)
                    }
                    applyOrientation = null
                }
            }
        }
    }
}
