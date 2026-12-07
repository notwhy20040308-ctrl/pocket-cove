package com.lumi.agentpocket.core.designsystem.glass.v2

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.media.Image
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGL15
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Message
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal data class CaptureFrameStamp(
    val ownerId: Int = 0,
    val generation: Long = 0L,
    val bufWidth: Int = 0,
    val bufHeight: Int = 0,
)

internal data class AtlasRenderCommand(
    val revision: Long,
    val baseBitmap: Bitmap?,
    val baseRevision: Int,
    val fallbackBgArgb: Int,
    val viewportWidthPx: Float,
    val viewportHeightPx: Float,
    val density: Float,
    val night: Boolean,
    val islands: List<GlassRegisteredIsland>,
    val proxyRects: List<ProxyDrawRect>,
    val packedLayout: PackedAtlasLayout,
    val hasLiveOesFrame: Boolean = false,
    val captureLeftPx: Float = 0f,
    val captureTopPx: Float = 0f,
    val captureWidthPx: Float = 0f,
    val captureHeightPx: Float = 0f,
    val captureBufWidth: Int = 0,
    val captureBufHeight: Int = 0,
    val palette: String = "mint",
    val captureOwnerId: Int = 0,
    val captureGeneration: Long = 0L,
    val captureSurfaceGeneration: Int = 0,
)

internal data class ModalBakeCommand(
    val revision: Long,
    val snapshotBitmap: Bitmap,
    val night: Boolean,
    val washArgb: Int,
)

internal data class AtlasFrameSnapshot(
    val revision: Long,
    val bitmap: ImageBitmap,
    val layout: PackedAtlasLayout,
    val night: Boolean = false,
    val palette: String = "",
    val baseRevision: Int = 0,
    val captureOwnerId: Int = 0,
    val captureGeneration: Long = 0L,
)

internal data class ModalBackdropSnapshot(
    val revision: Long,
    val night: Boolean,
    val bitmap: ImageBitmap,
)

/**
 * Single dedicated OpenGL ES 3.0 worker scheduling coalesced 120Hz Atlas and one-shot Modal
 * backdrop renders off the UI/RenderThread critical path.
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class GlassGlThreadEngine(
    private val mainHandler: Handler,
    private val onAtlasReady: (AtlasFrameSnapshot) -> Unit,
    private val onModalReady: (ModalBackdropSnapshot) -> Unit,
    private val onEngineHealthChanged: (healthy: Boolean) -> Unit,
    private val onCaptureSurfaceReady: (GlassCaptureSurfaceHandle?) -> Unit = {},
    private val onAtlasRenderSettled: (revision: Long) -> Unit = {},
) {
    private val thread = HandlerThread("GlassGLThread").apply { start() }
    private val glHandler = GlHandler(thread.looper)
    private val res = GlassGlEglResources()
    private val drawer = GlassGlDrawHelper(res)
    private val stMatrix = FloatArray(16)

    private val pendingAtlasCmd = AtomicReference<AtlasRenderCommand?>(null)
    private val pendingModalCmd = AtomicReference<ModalBakeCommand?>(null)
    private val pendingCaptureSize = AtomicReference<Pair<Int, Int>?>(null)
    private val latestCaptureStamp = AtomicReference(CaptureFrameStamp())
    private val pendingAtlasDelivery = AtomicReference<AtlasFrameSnapshot?>(null)
    private val atlasDeliveryQueued = AtomicBoolean(false)

    private val atlasDeliveryRunnable: Runnable = object : Runnable {
        override fun run() {
            atlasDeliveryQueued.set(false)
            val snap = pendingAtlasDelivery.getAndSet(null) ?: return
            if (!released) {
                onAtlasReady(snap)
            } else {
                onAtlasRenderSettled(snap.revision)
            }
            if (pendingAtlasDelivery.get() != null && !released && atlasDeliveryQueued.compareAndSet(false, true)) {
                mainHandler.post(this)
            }
        }
    }

    @Volatile
    private var released = false

    @Volatile
    private var degraded = false

    fun updateCaptureStamp(ownerId: Int, generation: Long, bufWidth: Int, bufHeight: Int) {
        latestCaptureStamp.set(
            CaptureFrameStamp(
                ownerId = ownerId,
                generation = generation,
                bufWidth = bufWidth,
                bufHeight = bufHeight,
            ),
        )
    }

    fun prepareCaptureSurface(width: Int, height: Int) {
        if (released || degraded || width < 4 || height < 4) return
        pendingCaptureSize.set(width to height)
        glHandler.removeMessages(MSG_PREPARE_CAPTURE)
        glHandler.sendEmptyMessage(MSG_PREPARE_CAPTURE)
    }

    fun submitAtlasFrame(command: AtlasRenderCommand): Boolean {
        if (released || degraded) return false
        pendingAtlasCmd.set(command)
        glHandler.removeMessages(MSG_RENDER_ATLAS)
        glHandler.sendEmptyMessage(MSG_RENDER_ATLAS)
        return true
    }

    fun submitModalBake(command: ModalBakeCommand) {
        if (released || degraded) {
            runCatching { if (!command.snapshotBitmap.isRecycled) command.snapshotBitmap.recycle() }
            return
        }
        val prev = pendingModalCmd.getAndSet(command)
        if (prev != null && prev.snapshotBitmap !== command.snapshotBitmap) {
            runCatching { if (!prev.snapshotBitmap.isRecycled) prev.snapshotBitmap.recycle() }
        }
        glHandler.removeMessages(MSG_RENDER_MODAL)
        glHandler.sendEmptyMessage(MSG_RENDER_MODAL)
    }

    fun trimOnStop() {
        if (released) return
        pendingAtlasCmd.getAndSet(null)?.let { onAtlasRenderSettled(it.revision) }
        pendingAtlasDelivery.getAndSet(null)?.let { onAtlasRenderSettled(it.revision) }
        atlasDeliveryQueued.set(false)
        mainHandler.removeCallbacks(atlasDeliveryRunnable)
        pendingModalCmd.getAndSet(null)?.let {
            runCatching { if (!it.snapshotBitmap.isRecycled) it.snapshotBitmap.recycle() }
        }
        glHandler.removeMessages(MSG_RENDER_ATLAS)
        glHandler.removeMessages(MSG_RENDER_MODAL)
        glHandler.sendEmptyMessage(MSG_TRIM_STOP)
    }

    fun release() {
        if (released) return
        released = true
        pendingAtlasCmd.getAndSet(null)?.let { onAtlasRenderSettled(it.revision) }
        pendingAtlasDelivery.getAndSet(null)?.let { onAtlasRenderSettled(it.revision) }
        atlasDeliveryQueued.set(false)
        mainHandler.removeCallbacks(atlasDeliveryRunnable)
        pendingModalCmd.getAndSet(null)?.let {
            runCatching { if (!it.snapshotBitmap.isRecycled) it.snapshotBitmap.recycle() }
        }
        glHandler.removeCallbacksAndMessages(null)
        glHandler.sendEmptyMessage(MSG_RELEASE)
    }

    private fun postCoalescedAtlasReady(snapshot: AtlasFrameSnapshot) {
        val superseded = pendingAtlasDelivery.getAndSet(snapshot)
        if (superseded != null) {
            onAtlasRenderSettled(superseded.revision)
        }
        // Normal-priority post so GL atlas delivery never preempts Choreographer VSYNC or touch input.
        if (atlasDeliveryQueued.compareAndSet(false, true)) {
            mainHandler.post(atlasDeliveryRunnable)
        }
    }

    private inner class GlHandler(looper: Looper) : Handler(looper) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_RENDER_ATLAS -> {
                    val cmd = pendingAtlasCmd.getAndSet(null) ?: return
                    if (!released && !degraded) {
                        handleRenderAtlas(cmd)
                    } else {
                        onAtlasRenderSettled(cmd.revision)
                    }
                }

                MSG_RENDER_MODAL -> {
                    val cmd = pendingModalCmd.getAndSet(null) ?: return
                    if (!released && !degraded) handleRenderModal(cmd)
                }

                MSG_TRIM_STOP -> {
                    res.tearDown()
                    mainHandler.post { onCaptureSurfaceReady(null) }
                }

                MSG_PREPARE_CAPTURE -> {
                    val req = pendingCaptureSize.getAndSet(null) ?: return
                    if (!released && !degraded) handlePrepareCapture(req.first, req.second)
                }

                MSG_RELEASE -> {
                    res.tearDown()
                    mainHandler.post { onCaptureSurfaceReady(null) }
                    thread.quitSafely()
                }
            }
        }
    }

    private fun handlePrepareCapture(width: Int, height: Int) {
        if (!res.ensureInitialized(::markDegraded)) return
        val handle = res.ensureCaptureSurface(width, height, ::markDegraded)
        mainHandler.post {
            if (!released && !degraded) {
                onCaptureSurfaceReady(handle)
            }
        }
    }

    private fun handleRenderAtlas(cmd: AtlasRenderCommand) {
        var postedToMain = false
        try {
            if (isAtlasCommandStale(cmd, latestCaptureStamp.get())) return
            if (!res.ensureInitialized(::markDegraded)) return
            val layout = cmd.packedLayout
            if (layout.slots.isEmpty()) return

            val useLiveOes = cmd.hasLiveOesFrame &&
                cmd.captureBufWidth >= 4 &&
                cmd.captureBufHeight >= 4 &&
                res.oesCopyProgram != 0 &&
                res.updateCaptureTexture(
                    stMatrixOut = stMatrix,
                    expectedSurfaceGeneration = cmd.captureSurfaceGeneration,
                    expectedBufWidth = cmd.captureBufWidth,
                    expectedBufHeight = cmd.captureBufHeight,
                )

            val (targetW, targetH) = if (useLiveOes) {
                cmd.captureBufWidth to cmd.captureBufHeight
            } else {
                GlassSceneProxyMath.proxyResolution(cmd.viewportWidthPx, cmd.viewportHeightPx)
            }
            if (!res.ensurePyramidFbos(targetW, targetH, ::markDegraded)) return

            if (!res.bindFbo(0, ::markDegraded)) return
            GLES30.glDisable(GLES30.GL_BLEND)
            if (useLiveOes) {
                drawer.drawOesCopy(oesTexId = res.oesTexId, stMatrix = stMatrix)
            } else {
                res.uploadBaseTextureIfNeeded(cmd.baseBitmap, cmd.baseRevision)
                drawer.drawBaseCopy(hasBase = cmd.baseBitmap != null && res.baseTexId != 0, fallbackArgb = cmd.fallbackBgArgb)
                if (cmd.proxyRects.isNotEmpty()) {
                    GLES30.glEnable(GLES30.GL_BLEND)
                    GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                    drawer.drawProxyRects(cmd.proxyRects, cmd.viewportWidthPx, cmd.viewportHeightPx)
                    GLES30.glDisable(GLES30.GL_BLEND)
                }
            }

            val firstStyle = cmd.islands.firstOrNull()?.style
            val outFboIdx = drawer.runDualKawasePyramid(
                srcTexId = res.fboTexIds[0],
                srcWidth = res.fboWidths[0],
                srcHeight = res.fboHeights[0],
                spreadMultiplier = 1.0f,
                vibrancy = firstStyle?.vibrancy ?: 1.15f,
                highlightKnee = firstStyle?.highlightKnee ?: 0.78f,
                shallowPyramid = true,
                onDegraded = ::markDegraded,
            )
            if (outFboIdx < 0) return

            val reader = res.atlasReader ?: return
            val surf = res.atlasEglSurface
            if (surf == EGL14.EGL_NO_SURFACE || !res.makeCurrent(surf, ::markDegraded)) return

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, layout.atlasWidth, layout.atlasHeight)
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            drawer.drawAtlasIslands(
                cmd = cmd,
                blurredTexId = res.fboTexIds[outFboIdx],
                blurredW = res.fboWidths[outFboIdx],
                blurredH = res.fboHeights[outFboIdx],
                useLiveOesBounds = useLiveOes,
            )

            // Re-check staleness before presenting so an owner/size switch mid-render never overwrites.
            if (isAtlasCommandStale(cmd, latestCaptureStamp.get())) return

            val wrapped = swapAndWrapHardwareBitmap(surf, reader, res.atlasRing) ?: return
            val imageBitmap: ImageBitmap = wrapped.asImageBitmap()
            postedToMain = true
            postCoalescedAtlasReady(
                AtlasFrameSnapshot(
                    revision = cmd.revision,
                    bitmap = imageBitmap,
                    layout = layout,
                    night = cmd.night,
                    palette = cmd.palette,
                    baseRevision = cmd.baseRevision,
                    captureOwnerId = cmd.captureOwnerId,
                    captureGeneration = cmd.captureGeneration,
                ),
            )
        } finally {
            if (!postedToMain) {
                onAtlasRenderSettled(cmd.revision)
            }
        }
    }

    private fun handleRenderModal(cmd: ModalBakeCommand) {
        val srcBitmap = cmd.snapshotBitmap
        try {
            if (!res.ensureInitialized(::markDegraded)) return
            val modalW = if (srcBitmap.width >= srcBitmap.height) 480 else 300
            val modalH = if (srcBitmap.width >= srcBitmap.height) 300 else 480
            if (!res.ensureModalSurface(modalW, modalH)) return
            if (!res.ensurePyramidFbos(modalW, modalH, ::markDegraded)) return
            if (!res.makeCurrent(res.pbufferSurface, ::markDegraded)) return
            if (!res.uploadModalSourceTexture(srcBitmap)) return

            val modalOutIdx = drawer.runDualKawasePyramid(
                srcTexId = res.modalSourceTextureId(),
                srcWidth = srcBitmap.width.coerceAtLeast(8),
                srcHeight = srcBitmap.height.coerceAtLeast(8),
                spreadMultiplier = 1.45f,
                vibrancy = if (cmd.night) 1.08f else 1.14f,
                highlightKnee = if (cmd.night) 0.65f else 0.82f,
                shallowPyramid = false,
                onDegraded = ::markDegraded,
            )
            if (modalOutIdx < 0) return

            val reader = res.modalReader ?: return
            val surf = res.modalEglSurface
            if (!res.makeCurrent(surf, ::markDegraded)) return
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, modalW, modalH)
            GLES30.glDisable(GLES30.GL_BLEND)
            drawer.drawModalComposite(res.fboTexIds[modalOutIdx], cmd.washArgb)

            val wrapped = swapAndWrapHardwareBitmap(surf, reader, res.modalRing) ?: return
            val imageBitmap = wrapped.asImageBitmap()
            mainHandler.post {
                if (!released) {
                    onModalReady(ModalBackdropSnapshot(cmd.revision, cmd.night, imageBitmap))
                }
            }
        } finally {
            runCatching { if (!srcBitmap.isRecycled) srcBitmap.recycle() }
        }
    }

    private fun swapAndWrapHardwareBitmap(
        surface: android.opengl.EGLSurface,
        reader: ImageReader,
        ring: GlassSlotRing<Image>,
    ): Bitmap? {
        val sync = EGL15.eglCreateSync(
            res.eglDisplay,
            EGL15.EGL_SYNC_FENCE,
            longArrayOf(EGL14.EGL_NONE.toLong()),
            0,
        )
        GLES30.glFlush()
        if (!EGL14.eglSwapBuffers(res.eglDisplay, surface)) {
            if (EGL14.eglGetError() == EGL14.EGL_CONTEXT_LOST) markDegraded()
            res.destroySyncSafely(sync)
            return null
        }
        res.waitSyncSafely(sync)

        val image = acquireImageSafely(reader) ?: return null
        val hwBuffer = image.hardwareBuffer ?: run {
            image.close()
            return null
        }
        val wrapped = try {
            Bitmap.wrapHardwareBuffer(hwBuffer, ColorSpace.get(ColorSpace.Named.SRGB))
        } catch (_: Throwable) {
            null
        }
        if (wrapped == null) {
            image.close()
            return null
        }
        ring.push(image)
        return wrapped
    }

    private fun acquireImageSafely(reader: ImageReader): Image? {
        return try {
            reader.acquireNextImage()
        } catch (_: IllegalStateException) {
            runCatching { reader.acquireLatestImage() }.getOrNull()
        }
    }

    private fun markDegraded() {
        degraded = true
        res.tearDown()
        mainHandler.post {
            onCaptureSurfaceReady(null)
            onEngineHealthChanged(false)
        }
    }

    companion object {
        private const val MSG_RENDER_ATLAS = 1
        private const val MSG_RENDER_MODAL = 2
        private const val MSG_TRIM_STOP = 3
        private const val MSG_RELEASE = 4
        private const val MSG_PREPARE_CAPTURE = 5

        internal fun isAtlasCommandStale(
            cmd: AtlasRenderCommand,
            latest: CaptureFrameStamp,
        ): Boolean {
            if (cmd.hasLiveOesFrame) {
                if (latest.ownerId != 0 && cmd.captureOwnerId != latest.ownerId) return true
                if (cmd.captureGeneration < latest.generation) return true
                if (latest.bufWidth > 0 && latest.bufHeight > 0 &&
                    (cmd.captureBufWidth != latest.bufWidth || cmd.captureBufHeight != latest.bufHeight)
                ) {
                    return true
                }
                return false
            }
            if (cmd.captureOwnerId != 0 && latest.ownerId != 0 && cmd.captureOwnerId != latest.ownerId) {
                return true
            }
            return false
        }
    }
}
