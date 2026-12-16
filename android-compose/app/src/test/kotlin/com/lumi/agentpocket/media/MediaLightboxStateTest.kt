package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MediaLightboxStateTest {

    @Test
    fun doubleTapZoomAnchorsToFocalPointClampsBoundsAndResetsOnSecondTap() {
        val viewportW = 1000
        val viewportH = 2000
        val initial = ImageViewportTransform("session:a|media00000000000001|rev1")

        // Double-tap upper-left quadrant (200, 400): viewport shifts toward upper-left so tapped pixel stays anchored
        val zoomedUpperLeft = initial.toggleDoubleTapZoom(
            tapX = 200f,
            tapY = 400f,
            viewportW = viewportW,
            viewportH = viewportH,
        )
        assertEquals(IMAGE_DOUBLE_TAP_SCALE, zoomedUpperLeft.scale, 0.001f)
        assertTrue("Expected positive offsetX shifting upper-left into view", zoomedUpperLeft.offsetX > 0f)
        assertTrue("Expected positive offsetY shifting upper-left into view", zoomedUpperLeft.offsetY > 0f)
        // Verify exact focal-point invariance: center + (tap - center) * scale + offset == tap
        val screenX = viewportW / 2f + (200f - viewportW / 2f) * zoomedUpperLeft.scale + zoomedUpperLeft.offsetX
        val screenY = viewportH / 2f + (400f - viewportH / 2f) * zoomedUpperLeft.scale + zoomedUpperLeft.offsetY
        assertEquals(200f, screenX, 0.5f)
        assertEquals(400f, screenY, 0.5f)

        // Double-tap extreme corner (0, 0) clamps tightly to viewport edges (no blank black gap)
        val zoomedCorner = initial.toggleDoubleTapZoom(
            tapX = 0f,
            tapY = 0f,
            viewportW = viewportW,
            viewportH = viewportH,
        )
        val maxX = (viewportW * (IMAGE_DOUBLE_TAP_SCALE - 1f)) / 2f
        val maxY = (viewportH * (IMAGE_DOUBLE_TAP_SCALE - 1f)) / 2f
        assertEquals(maxX, zoomedCorner.offsetX, 0.001f)
        assertEquals(maxY, zoomedCorner.offsetY, 0.001f)

        // Double-tap lower-right quadrant shifts negative offsets
        val zoomedLowerRight = initial.toggleDoubleTapZoom(
            tapX = 850f,
            tapY = 1750f,
            viewportW = viewportW,
            viewportH = viewportH,
        )
        assertTrue(zoomedLowerRight.offsetX < 0f)
        assertTrue(zoomedLowerRight.offsetY < 0f)

        // Second double-tap cleanly resets zoom & offset back to 1x
        val reset = zoomedUpperLeft.toggleDoubleTapZoom(
            tapX = 500f,
            tapY = 1000f,
            viewportW = viewportW,
            viewportH = viewportH,
        )
        assertEquals(1f, reset.scale, 0.001f)
        assertEquals(0f, reset.offsetX, 0.001f)
        assertEquals(0f, reset.offsetY, 0.001f)
        assertEquals(0f, reset.dismissDragY, 0.001f)
    }

    @Test
    fun pinchZoomClampsRangePreservesSameIdentityAndGuardsPagerSwipe() {
        val idA = "session:a|media00000000000001|rev1"
        val idB = "session:a|media00000000000002|rev2"
        val start = ImageViewportTransform(idA)

        // Zooming beyond 6x clamps at 6f; pan clamps within bounds
        val maxZoomed = start.applyPinchAndPan(
            zoomChange = 9.5f,
            panX = 10_000f,
            panY = -10_000f,
            viewportW = 1080,
            viewportH = 2400,
        )
        assertEquals(IMAGE_ZOOM_MAX, maxZoomed.scale, 0.001f)
        assertEquals((1080f * 5f) / 2f, maxZoomed.offsetX, 0.001f)
        assertEquals(-(2400f * 5f) / 2f, maxZoomed.offsetY, 0.001f)
        assertFalse(maxZoomed.allowPagerSwipe)

        // Same identity (thumb -> full / lossless upgrade) NEVER resets zoom or pan
        val afterFullUpgrade = maxZoomed.reconcileIdentity(idA)
        assertEquals(maxZoomed, afterFullUpgrade)

        // Switching to a different image resets cleanly
        val nextItem = maxZoomed.reconcileIdentity(idB)
        assertEquals(1f, nextItem.scale, 0.001f)
        assertEquals(0f, nextItem.offsetX, 0.001f)
        assertEquals(0f, nextItem.offsetY, 0.001f)
        assertTrue(nextItem.allowPagerSwipe)

        // Zooming down below 1x clamps at 1f and zeroes offsets
        val clampedMin = maxZoomed.applyPinchAndPan(
            zoomChange = 0.05f,
            panX = 50f,
            panY = 50f,
            viewportW = 1080,
            viewportH = 2400,
        )
        assertEquals(IMAGE_ZOOM_MIN, clampedMin.scale, 0.001f)
        assertEquals(0f, clampedMin.offsetX, 0.001f)
        assertEquals(0f, clampedMin.offsetY, 0.001f)

        // Pager swipe boundary
        assertTrue(shouldAllowPagerSwipe(1.0f))
        assertTrue(shouldAllowPagerSwipe(1.02f))
        assertFalse(shouldAllowPagerSwipe(1.03f))
        assertFalse(shouldAllowPagerSwipe(1.0f, dismissDragY = 24f))
    }

    @Test
    fun verticalDismissDragWorksOnlyWhenUnzoomedAndHonorsDistanceOrFling() {
        val base = ImageViewportTransform("session:a|img|rev1")

        // Blocked while zoomed
        val zoomed = base.toggleDoubleTapZoom(500f, 1000f, 1000, 2000)
        val attemptedDragWhileZoomed = zoomed.applyDismissDrag(220f)
        assertEquals(0f, attemptedDragWhileZoomed.dismissDragY, 0.001f)
        assertFalse(attemptedDragWhileZoomed.shouldDismissOnDragEnd(thresholdPx = 100f, velocityY = 3_000f))

        // Upward drag clamps cleanly at 0f
        val upward = base.applyDismissDrag(-80f)
        assertEquals(0f, upward.dismissDragY, 0.001f)
        assertEquals(1f, upward.dismissVisuals().scale, 0.001f)
        assertEquals(IMAGE_DISMISS_BASE_BACKDROP_ALPHA, upward.dismissVisuals().backdropAlpha, 0.001f)

        // Halfway downward drag shrinks scale and fades backdrop proportionally
        val half = base.applyDismissDrag(IMAGE_DISMISS_MAX_DRAG_PX / 2f)
        val halfVisuals = half.dismissVisuals(IMAGE_DISMISS_MAX_DRAG_PX)
        assertEquals(0.5f, halfVisuals.progress, 0.001f)
        assertEquals(0.89f, halfVisuals.scale, 0.001f)
        assertEquals(0.605f, halfVisuals.backdropAlpha, 0.001f)
        assertFalse(half.allowPagerSwipe)

        // Full drag reaches minimum scale & minimum backdrop alpha
        val full = base.applyDismissDrag(IMAGE_DISMISS_MAX_DRAG_PX * 2f)
        val fullVisuals = full.dismissVisuals(IMAGE_DISMISS_MAX_DRAG_PX)
        assertEquals(IMAGE_DISMISS_MIN_SCALE, fullVisuals.scale, 0.001f)
        assertEquals(IMAGE_DISMISS_MIN_BACKDROP_ALPHA, fullVisuals.backdropAlpha, 0.001f)

        // Threshold triggers dismiss on distance OR fast downward fling velocity
        val smallDrag = base.applyDismissDrag(48f)
        assertFalse(smallDrag.shouldDismissOnDragEnd(thresholdPx = 150f, velocityY = 300f))
        assertTrue(smallDrag.shouldDismissOnDragEnd(thresholdPx = 150f, velocityY = 1_500f))
        val deepDrag = base.applyDismissDrag(160f)
        assertTrue(deepDrag.shouldDismissOnDragEnd(thresholdPx = 150f, velocityY = 0f))
    }

    @Test
    fun videoHudTimecodeLoopSpeedSeekDoubleTapAndAutoHidePolicies() {
        // Timecode formatting edge cases
        assertEquals("0:00", formatMediaTimecode(-1_000L))
        assertEquals("0:00", formatMediaTimecode(0L))
        assertEquals("0:07", formatMediaTimecode(7_000L))
        assertEquals("1:05", formatMediaTimecode(65_000L))
        assertEquals("1:01:01", formatMediaTimecode(3_661_000L))

        // Short clips (1..15s) auto-loop by default; longer clips do not
        assertFalse(defaultLoopingForDuration(0L))
        assertTrue(defaultLoopingForDuration(1L))
        assertTrue(defaultLoopingForDuration(7_400L))
        assertTrue(defaultLoopingForDuration(15_000L))
        assertFalse(defaultLoopingForDuration(15_001L))
        assertFalse(defaultLoopingForDuration(90_000L))

        // Speed cycling: 0.5 -> 1.0 -> 1.5 -> 2.0 -> 0.5
        var hud = VideoPlayerHudState(playbackSpeed = 0.5f)
        assertEquals("0.5×", formatPlaybackSpeed(hud.playbackSpeed))
        hud = hud.cyclePlaybackSpeed()
        assertEquals(1.0f, hud.playbackSpeed, 0.001f)
        assertEquals("1×", formatPlaybackSpeed(hud.playbackSpeed))
        hud = hud.cyclePlaybackSpeed()
        assertEquals(1.5f, hud.playbackSpeed, 0.001f)
        assertEquals("1.5×", formatPlaybackSpeed(hud.playbackSpeed))
        hud = hud.cyclePlaybackSpeed()
        assertEquals(2.0f, hud.playbackSpeed, 0.001f)
        assertEquals("2×", formatPlaybackSpeed(hud.playbackSpeed))
        hud = hud.cyclePlaybackSpeed()
        assertEquals(0.5f, hud.playbackSpeed, 0.001f)

        // Seek and scrub clamping
        assertEquals(0L, computeClampedSeekMs(2_000L, -5_000L, 12_000L))
        assertEquals(7_000L, computeClampedSeekMs(2_000L, 5_000L, 12_000L))
        assertEquals(12_000L, computeClampedSeekMs(10_000L, 5_000L, 12_000L))
        assertEquals(0L, computeScrubTargetMs(-0.2f, 10_000L))
        assertEquals(5_000L, computeScrubTargetMs(0.5f, 10_000L))
        assertEquals(10_000L, computeScrubTargetMs(1.4f, 10_000L))
        assertEquals(0L, computeScrubTargetMs(Float.NaN, 10_000L))
        assertEquals(0L, computeScrubTargetMs(0.5f, 0L))

        // Double-tap zone classification: left 30% / middle 40% / right 30%
        assertEquals(VideoDoubleTapZone.SeekBack, resolveDoubleTapZone(0f, 1000))
        assertEquals(VideoDoubleTapZone.SeekBack, resolveDoubleTapZone(299f, 1000))
        assertEquals(VideoDoubleTapZone.TogglePlay, resolveDoubleTapZone(300f, 1000))
        assertEquals(VideoDoubleTapZone.TogglePlay, resolveDoubleTapZone(500f, 1000))
        assertEquals(VideoDoubleTapZone.TogglePlay, resolveDoubleTapZone(700f, 1000))
        assertEquals(VideoDoubleTapZone.SeekForward, resolveDoubleTapZone(701f, 1000))
        assertEquals(VideoDoubleTapZone.SeekForward, resolveDoubleTapZone(1000f, 1000))
        assertEquals(VideoDoubleTapZone.TogglePlay, resolveDoubleTapZone(100f, 0))

        // Auto-hide HUD strictly when Playing and not scrubbing
        assertTrue(shouldAutoHideHud(PlaybackStatus.Playing, isScrubbing = false))
        assertFalse(shouldAutoHideHud(PlaybackStatus.Playing, isScrubbing = true))
        assertFalse(shouldAutoHideHud(PlaybackStatus.Paused, isScrubbing = false))
        assertFalse(shouldAutoHideHud(PlaybackStatus.Loading, isScrubbing = false))
        assertFalse(shouldAutoHideHud(PlaybackStatus.Buffering, isScrubbing = false))
        assertFalse(shouldAutoHideHud(PlaybackStatus.Ended, isScrubbing = false))
        assertFalse(shouldAutoHideHud(PlaybackStatus.Failed, isScrubbing = false))

        // TextureView Fit vs Fill surface scaling
        val (fitSx, fitSy) = computeVideoSurfaceScale(1080, 2160, 1920, 1080, VideoFillMode.Fit)
        assertEquals(1f, fitSx, 0.001f)
        assertTrue("Wide video on portrait screen must letterbox vertically in Fit mode", fitSy < 0.35f)
        val (fillSx, fillSy) = computeVideoSurfaceScale(1080, 2160, 1920, 1080, VideoFillMode.Fill)
        assertEquals(1f, fillSy, 0.001f)
        assertTrue("Wide video on portrait screen must expand horizontally in Fill mode", fillSx > 3f)
    }

    @Test
    fun openedRichMediaImageNormalizesGalleryAndClampsInitialIndex() {
        val refA = PocketModels.RichMediaRef(
            0, 4, "image", "render_01.png",
            "0123456789abcdef", "rev1", "", 0L, null, "", true,
        )
        val refB = PocketModels.RichMediaRef(
            5, 9, "image", "render_02.png",
            "fedcba9876543210", "rev2", "", 0L, null, "", true,
        )

        // Default single-item construction preserves backward compatibility
        val single = OpenedRichMediaImage("codex:s1", "m1", refA)
        assertEquals(listOf(refA), single.resolvedGallery)
        assertEquals(0, single.resolvedInitialIndex)

        // Empty gallery falls back cleanly to listOf(ref) at index 0
        val emptyFallback = OpenedRichMediaImage("codex:s1", "m1", refA, gallery = emptyList(), initialIndex = 4)
        assertEquals(listOf(refA), emptyFallback.resolvedGallery)
        assertEquals(0, emptyFallback.resolvedInitialIndex)

        // Out-of-range indices clamp cleanly into 0..lastIndex
        val negativeIndex = OpenedRichMediaImage("codex:s1", "m1", refA, gallery = listOf(refA, refB), initialIndex = -5)
        assertEquals(0, negativeIndex.resolvedInitialIndex)

        val overflowIndex = OpenedRichMediaImage("codex:s1", "m1", refB, gallery = listOf(refA, refB), initialIndex = 99)
        assertEquals(1, overflowIndex.resolvedInitialIndex)
    }

    @Test
    fun videoAttachmentDetectionAndExportSanitizationAndMagicByteInference() {
        assertTrue(isVideoAttachment("video/mp4", "blob"))
        assertTrue(isVideoAttachment("application/octet-stream", "turntable.MP4"))
        assertTrue(isVideoAttachment("application/octet-stream", "demo.webm"))
        assertTrue(isVideoAttachment("application/octet-stream", "preview.mov"))
        assertTrue(isVideoAttachment("application/octet-stream", "clip.mkv"))
        assertFalse(isVideoAttachment("image/png", "render.png"))
        assertFalse(isVideoAttachment("application/pdf", "spec.pdf"))

        assertEquals(
            "render_final.png",
            MediaExportHelper.sanitizeMediaFileName("../dir/render_final.webp", "image", "png"),
        )
        assertEquals(
            "clip.mp4",
            MediaExportHelper.sanitizeMediaFileName("   ", "clip", "mp4"),
        )

        val pngFile = File.createTempFile("lightbox-test-", ".bin")
        val webpFile = File.createTempFile("lightbox-test-", ".bin")
        try {
            pngFile.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            assertEquals("image/png" to "png", MediaExportHelper.inferImageMimeAndExtension(pngFile, false, "photo"))

            webpFile.writeBytes("RIFF1234WEBP".toByteArray(Charsets.US_ASCII))
            assertEquals("image/webp" to "webp", MediaExportHelper.inferImageMimeAndExtension(webpFile, false, "photo.png"))
        } finally {
            pngFile.delete()
            webpFile.delete()
        }
    }

    @Test
    fun orientationCoordinatorSurvivesCompactToExpandedRemountAndRestoresOnDismiss() {
        val posted = ArrayDeque<() -> Unit>()
        val applied = mutableListOf<Int>()
        val observedStates = mutableListOf<Boolean>()
        val coordinator = LightboxOrientationCoordinator(
            postToMain = { posted.addLast(it) },
            onLandscapeStateChanged = { observedStates.add(it) },
        )

        val unspecified = -1
        val sensorLandscape = 6
        // 1. Lightbox opens in phone Compact branch
        coordinator.attach(currentRequestedOrientation = unspecified) { applied.add(it) }
        assertFalse(coordinator.isLandscape)

        // 2. User taps rotate -> locks to sensorLandscape
        assertTrue(coordinator.toggle(sensorLandscape, unspecified))
        assertTrue(coordinator.isLandscape)
        assertEquals(listOf(sensorLandscape), applied)

        // 3. Phone rotates to ~900dp -> Compact branch disposes & Expanded branch mounts in same frame
        coordinator.detach(unspecified)
        coordinator.attach(currentRequestedOrientation = sensorLandscape) { applied.add(it) }
        // Flush deferred restore runnable -> MUST NOT snap back to portrait because activeSessions == 1
        while (posted.isNotEmpty()) posted.removeFirst().invoke()
        assertTrue("Landscape lock must survive Compact->Expanded layout branch switch", coordinator.isLandscape)
        assertEquals(listOf(sensorLandscape), applied)

        // 4. User actually dismisses lightbox -> deferred restore resets to original unspecified orientation
        coordinator.detach(unspecified)
        assertEquals(1, posted.size)
        posted.removeFirst().invoke()
        assertFalse(coordinator.isLandscape)
        assertEquals(listOf(sensorLandscape, unspecified), applied)
        assertFalse(observedStates.last())
    }
}
