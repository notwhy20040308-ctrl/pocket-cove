package com.lumi.agentpocket.core.designsystem.glass.v2

import android.graphics.Bitmap
import android.graphics.Paint as AndroidPaint
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import com.lumi.agentpocket.BackdropCaptureBudget
import com.lumi.agentpocket.DownsampledBackdropMath
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Re-entrancy guard preventing nested `captureGlassV2Backdrop` hosts from recursively locking
 * `Surface.lockHardwareCanvas()` during an active offscreen capture pass.
 */
internal object GlassV2CaptureGuard {
    @Volatile
    var isRecording: Boolean = false
}

internal class V2LiveCaptureHolder {
    var rootPos: Offset = Offset.Zero
    var lastW: Int = 0
    var lastH: Int = 0
    var lastBaseBitmap: Bitmap? = null
    var lastNight: Boolean? = null
    var lastObservedScrolling: Boolean = false
    var lastCapturedDirtyNonce: Int = Int.MIN_VALUE
    val dstRect = Rect()
    val bitmapPaint = AndroidPaint(AndroidPaint.FILTER_BITMAP_FLAG)
}

/**
 * Captures the live Compose viewport content (real messages, typography, avatars, cards, links)
 * directly into the GLES 3.0 `SurfaceTexture(GL_TEXTURE_EXTERNAL_OES)` via zero-CPU-copy
 * `Surface.lockHardwareCanvas()`, feeding real pixels into Dual-Kawase blur + 16dp curved-bezel
 * SDF lens refraction on Android 10-16 (API 29+).
 */
internal fun Modifier.captureGlassV2Backdrop(
    state: GlassRendererV2State,
    captureOwnerId: Int,
    enabled: Boolean,
    night: Boolean,
    baseBackdropBitmap: Bitmap?,
    fallbackBgArgb: Int,
    budget: BackdropCaptureBudget,
): Modifier {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !enabled || !budget.enabled) return this
    val holder = state.liveCaptureHolder
    val effectiveIdleIntervalMs = maxOf(
        budget.idleRecordIntervalMs,
        GlassRendererV2State.MIN_IDLE_CAPTURE_INTERVAL_MS,
    )
    val effectiveScrollIntervalMs = maxOf(
        budget.scrollRecordIntervalMs,
        GlassRendererV2State.MIN_SCROLL_CAPTURE_INTERVAL_MS,
    )
    state.updateCaptureCadence(
        idleIntervalMs = effectiveIdleIntervalMs,
        scrollIntervalMs = effectiveScrollIntervalMs,
        pauseDuringScroll = budget.pauseDuringScroll,
    )
    return this
        .onPlaced { coords ->
            if (coords.isAttached) {
                val pos = coords.positionInRoot()
                if (abs(pos.x - holder.rootPos.x) > 0.5f || abs(pos.y - holder.rootPos.y) > 0.5f) {
                    holder.rootPos = pos
                }
            }
        }
        .drawWithContent {
            // Subscribe to draw-only captureDirtyNonce so scrolling/streaming inside child graphicsLayers
            // triggers throttled real-pixel captures without Compose recomposition.
            @Suppress("UNUSED_VARIABLE")
            val dirtyTick = state.captureDirtyNonce
            drawContent()
            if (GlassV2CaptureGuard.isRecording) return@drawWithContent
            if (!state.isActiveCaptureOwner(captureOwnerId)) return@drawWithContent
            if (state.engineDegraded || !state.hasActiveChromeIslands()) return@drawWithContent
            val w = size.width.roundToInt()
            val h = size.height.roundToInt()
            if (w < 4 || h < 4) return@drawWithContent

            val (bufW, bufH) = GlassSceneProxyMath.liveCaptureResolution(w.toFloat(), h.toFloat())
            val handle = state.getOrRequestCaptureHandle(bufW, bufH) ?: return@drawWithContent

            val nowMs = SystemClock.uptimeMillis()
            val envChanged = w != holder.lastW ||
                h != holder.lastH ||
                baseBackdropBitmap !== holder.lastBaseBitmap ||
                night != holder.lastNight
            val scrolling = state.scrollInProgress
            val justSettled = state.pendingSettleCapture
            holder.lastObservedScrolling = scrolling
            // Unconditional single-in-flight backpressure: while GL is still rendering the previous atlas,
            // never pile up another lockHardwareCanvas() + double drawContent() pass (during scroll OR idle/streaming).
            if (!justSettled && !envChanged && state.hasLiveOesCapture && state.isRenderInFlight) {
                return@drawWithContent
            }
            // Strict dirty-nonce gate: decorative child invalidations (e.g., 50ms pulse dots/timers) must
            // NEVER trigger a full-viewport lockHardwareCanvas() capture unless state explicitly marked content dirty.
            if (!justSettled && !envChanged && state.hasLiveOesCapture && dirtyTick == holder.lastCapturedDirtyNonce) {
                return@drawWithContent
            }
            val typing = state.isTypingPausedNow(nowMs)
            if (!DownsampledBackdropMath.shouldRecordFrame(
                    hasRecordedFrame = state.hasLiveOesCapture,
                    nowMs = nowMs,
                    lastRecordMs = state.lastCaptureUptimeMs,
                    sizeChanged = envChanged,
                    minIntervalMs = effectiveIdleIntervalMs,
                    isScrolling = scrolling,
                    justSettled = justSettled,
                    scrollIntervalMs = effectiveScrollIntervalMs,
                    pauseDuringScroll = budget.pauseDuringScroll,
                    isTyping = typing,
                )
            ) {
                return@drawWithContent
            }

            val clipBands = state.activeChromeClipBands(
                captureLeftPx = holder.rootPos.x,
                captureTopPx = holder.rootPos.y,
                captureWidthPx = w.toFloat(),
                captureHeightPx = h.toFloat(),
                bufWidth = handle.width,
                bufHeight = handle.height,
            )

            val captured = synchronized(handle.lock) {
                if (handle.released || !handle.surface.isValid) return@synchronized false
                val hwCanvas = try {
                    handle.surface.lockHardwareCanvas()
                } catch (_: Throwable) {
                    null
                } ?: return@synchronized false
                GlassV2CaptureGuard.isRecording = true
                var ok = false
                try {
                    if (baseBackdropBitmap != null && !baseBackdropBitmap.isRecycled) {
                        holder.dstRect.set(0, 0, handle.width, handle.height)
                        hwCanvas.drawBitmap(baseBackdropBitmap, null, holder.dstRect, holder.bitmapPaint)
                    } else {
                        hwCanvas.drawColor(fallbackBgArgb)
                    }
                    val sx = handle.width.toFloat() / w.toFloat()
                    val sy = handle.height.toFloat() / h.toFloat()
                    val prevCanvas = drawContext.canvas
                    drawContext.canvas = Canvas(hwCanvas)
                    try {
                        if (clipBands.isNotEmpty()) {
                            for (band in clipBands) {
                                val bandSave = hwCanvas.save()
                                hwCanvas.clipRect(band.left, band.top, band.right, band.bottom)
                                hwCanvas.scale(sx, sy)
                                this@drawWithContent.drawContent()
                                hwCanvas.restoreToCount(bandSave)
                            }
                        } else {
                            val saveCount = hwCanvas.save()
                            hwCanvas.scale(sx, sy)
                            this@drawWithContent.drawContent()
                            hwCanvas.restoreToCount(saveCount)
                        }
                        ok = true
                    } finally {
                        drawContext.canvas = prevCanvas
                    }
                } catch (_: Throwable) {
                    ok = false
                } finally {
                    GlassV2CaptureGuard.isRecording = false
                    try {
                        handle.surface.unlockCanvasAndPost(hwCanvas)
                    } catch (_: Throwable) {
                        ok = false
                    }
                }
                ok
            }

            if (captured) {
                holder.lastW = w
                holder.lastH = h
                holder.lastBaseBitmap = baseBackdropBitmap
                holder.lastNight = night
                holder.lastCapturedDirtyNonce = dirtyTick
                state.notifyLiveCapturePosted(
                    captureOwnerId = captureOwnerId,
                    captureSurfaceGeneration = handle.generation,
                    captureLeftPx = holder.rootPos.x,
                    captureTopPx = holder.rootPos.y,
                    captureWidthPx = w.toFloat(),
                    captureHeightPx = h.toFloat(),
                    captureBufWidth = handle.width,
                    captureBufHeight = handle.height,
                    nowUptimeMs = nowMs,
                )
            } else {
                state.reportCaptureFailure()
            }
        }
}
