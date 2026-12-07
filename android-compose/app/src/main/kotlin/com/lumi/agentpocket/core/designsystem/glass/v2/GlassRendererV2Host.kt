package com.lumi.agentpocket.core.designsystem.glass.v2

import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lumi.agentpocket.DownsampledBackdropMath
import com.lumi.agentpocket.DreamColors
import com.lumi.agentpocket.UnifiedGlassLevel
import com.lumi.agentpocket.ViewportContentRegion
import com.lumi.agentpocket.ViewportSurfaceObserver
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/** Active overlay composition-local checked by glass chrome/modals. */
internal val LocalGlassRendererV2 = staticCompositionLocalOf<GlassRendererV2State?> { null }

/** Private window-scoped host sharing one EGL context across nested ViewportBackdropHosts. */
internal val LocalRootGlassRendererV2 = staticCompositionLocalOf<GlassRendererV2State?> { null }

/**
 * Window-scoped coordinator between Compose layout/scroll observers and the offscreen
 * GlassGLThreadEngine. Never mutates Compose SnapshotState inside draw passes.
 */
@Stable
internal class GlassRendererV2State(
    private val mainHandler: Handler,
) : ViewportSurfaceObserver {
    var atlasSnapshot by mutableStateOf<AtlasFrameSnapshot?>(null)
        private set

    var modalSnapshot by mutableStateOf<ModalBackdropSnapshot?>(null)
        private set

    var engineDegraded by mutableStateOf(false)
        private set

    var captureDirtyNonce by mutableIntStateOf(0)
        private set

    var activeCaptureOwnerId by mutableIntStateOf(NO_CAPTURE_OWNER)
        private set

    var viewportWidthPx: Float = 0f
        private set

    var viewportHeightPx: Float = 0f
        private set

    @Volatile
    internal var activeCaptureHandle: GlassCaptureSurfaceHandle? = null
        private set
    private var requestedCaptureW: Int = 0
    private var requestedCaptureH: Int = 0
    internal var hasLiveOesCapture: Boolean = false
        private set
    private val captureGenerationCounter = AtomicLong(0L)
    private var liveCaptureSeq: Long = 0L
    private var captureSurfaceGeneration: Int = 0
    private var captureLeftPx: Float = 0f
    private var captureTopPx: Float = 0f
    private var captureWidthPx: Float = 0f
    private var captureHeightPx: Float = 0f
    private var captureBufWidth: Int = 0
    private var captureBufHeight: Int = 0
    internal var lastCaptureUptimeMs: Long = 0L
        private set
    internal var pendingSettleCapture: Boolean = false
        private set
    private var activeIdleIntervalMs: Long = MIN_IDLE_CAPTURE_INTERVAL_MS
    private var activeScrollIntervalMs: Long = MIN_SCROLL_CAPTURE_INTERVAL_MS
    private var activePauseDuringScroll: Boolean = false
    private var consecutiveCaptureFailures: Int = 0
    private val captureOwnerStack = ArrayList<Int>()
    internal val liveCaptureHolder = V2LiveCaptureHolder()

    private val inFlightAtlasRevision = AtomicLong(0L)
    internal val isRenderInFlight: Boolean
        get() = inFlightAtlasRevision.get() != 0L

    private var viewportLeftPx: Float = 0f
    private var viewportTopPx: Float = 0f
    private var density: Float = 1f
    private var night: Boolean = false
    private var palette: String = "mint"
    private var accent: Color = Color(0xFF4C7BFF)
    private var baseBitmap: Bitmap? = null
    private var baseRevision: Int = 0
    private var isTypingPaused: () -> Boolean = { false }

    private val islands = LinkedHashMap<String, GlassRegisteredIsland>()
    private val paneRegions = LinkedHashMap<String, PaneViewportRegions>()
    private val activeModalKeys = LinkedHashMap<String, Long>()

    private var engine: GlassGlThreadEngine? = null
    private var started: Boolean = true
    private var enabled: Boolean = false
    private var typingHoldUntilMs: Long = 0L
    private var pauseDuringScroll: Boolean = false
    @Volatile
    var scrollInProgress: Boolean = false
    private var atlasRevision: Long = 0L
    private var modalRevision: Long = 0L
    private var lastDispatchedSignature: Long = Long.MIN_VALUE
    private var renderDispatchQueued: Boolean = false
    private var pendingForceDispatch: Boolean = false
    private var cachedPackedLayoutSignature: Long = Long.MIN_VALUE
    private var cachedPackedLayout: PackedAtlasLayout? = null

    private val typingResumeRunnable = Runnable {
        if (!isPausedNow()) {
            captureDirtyNonce = captureDirtyNonce + 1
            scheduleCoalescedRender()
        }
    }

    private val scrollTickRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!scrollInProgress || activePauseDuringScroll || !enabled || !started || engineDegraded) return
            // Single-in-flight backpressure: skip live capture invalidation while GL is still rendering
            // the previous atlas, smoothly retaining the last valid atlas snapshot.
            if (!isRenderInFlight && hasActiveChromeIslands() && !isTypingPausedNow()) {
                captureDirtyNonce = captureDirtyNonce + 1
            }
            mainHandler.postDelayed(this, effectiveScrollCaptureIntervalMs())
        }
    }

    private val settleConfirmRunnable = Runnable {
        if (!scrollInProgress && enabled && started && !engineDegraded && hasActiveChromeIslands()) {
            pendingSettleCapture = true
            captureDirtyNonce = captureDirtyNonce + 1
            scheduleCoalescedRender()
        }
    }

    fun effectiveScrollCaptureIntervalMs(): Long =
        activeScrollIntervalMs.coerceAtLeast(MIN_SCROLL_CAPTURE_INTERVAL_MS)

    fun currentCaptureGeneration(): Long = captureGenerationCounter.get()

    fun isActiveCaptureOwner(ownerId: Int): Boolean =
        ownerId != NO_CAPTURE_OWNER && activeCaptureOwnerId == ownerId

    fun isCaptureOwnerRegistered(ownerId: Int): Boolean =
        ownerId != NO_CAPTURE_OWNER && captureOwnerStack.contains(ownerId)

    /**
     * Registers [ownerId] onto the LIFO capture owner stack. A newly mounted child/overlay host
     * becomes the active owner without allowing already-mounted background hosts to steal focus
     * back on recomposition.
     */
    fun claimCaptureOwner(ownerId: Int): Boolean {
        if (ownerId == NO_CAPTURE_OWNER) return false
        if (captureOwnerStack.contains(ownerId)) {
            return activeCaptureOwnerId == ownerId
        }
        captureOwnerStack.add(ownerId)
        onActiveCaptureOwnerChanged(ownerId)
        return true
    }

    /**
     * Removes [ownerId] from the LIFO stack. If it was the active owner, ownership cleanly reverts
     * to the previous stacked host (e.g., Pad root / PadHomeDashboard) and schedules a fresh capture
     * while retaining the last compatible atlas snapshot so there is no opaque white flash.
     */
    fun releaseCaptureOwner(ownerId: Int) {
        if (ownerId == NO_CAPTURE_OWNER) return
        if (!captureOwnerStack.remove(ownerId)) return
        val nextOwner = captureOwnerStack.lastOrNull() ?: NO_CAPTURE_OWNER
        if (nextOwner != activeCaptureOwnerId) {
            onActiveCaptureOwnerChanged(nextOwner)
        }
    }

    private fun onActiveCaptureOwnerChanged(newOwnerId: Int) {
        activeCaptureOwnerId = newOwnerId
        val gen = captureGenerationCounter.incrementAndGet()
        hasLiveOesCapture = false
        captureSurfaceGeneration = 0
        pendingSettleCapture = false
        scrollInProgress = false
        mainHandler.removeCallbacks(scrollTickRunnable)
        mainHandler.removeCallbacks(settleConfirmRunnable)
        engine?.updateCaptureStamp(newOwnerId, gen, 0, 0)
        if (newOwnerId != NO_CAPTURE_OWNER && enabled && started && !engineDegraded) {
            captureDirtyNonce = captureDirtyNonce + 1
            scheduleCoalescedRender()
        }
    }

    fun updateCaptureCadence(
        idleIntervalMs: Long,
        scrollIntervalMs: Long,
        pauseDuringScroll: Boolean,
    ) {
        activeIdleIntervalMs = idleIntervalMs.coerceAtLeast(MIN_IDLE_CAPTURE_INTERVAL_MS)
        activeScrollIntervalMs = scrollIntervalMs.coerceAtLeast(MIN_SCROLL_CAPTURE_INTERVAL_MS)
        activePauseDuringScroll = pauseDuringScroll
    }

    fun activeChromeClipBands(
        captureLeftPx: Float,
        captureTopPx: Float,
        captureWidthPx: Float,
        captureHeightPx: Float,
        bufWidth: Int,
        bufHeight: Int,
    ): List<CaptureClipBand> = GlassSceneProxyMath.computeLiveCaptureClipBands(
        islands = islands.values,
        captureLeftPx = captureLeftPx,
        captureTopPx = captureTopPx,
        captureWidthPx = captureWidthPx,
        captureHeightPx = captureHeightPx,
        bufWidth = bufWidth,
        bufHeight = bufHeight,
        density = density,
    )

    fun hasActiveChromeIslands(): Boolean =
        islands.values.any { it.level != UnifiedGlassLevel.MODAL && it.rootWidthPx >= 2f && it.rootHeightPx >= 2f }

    fun getOrRequestCaptureHandle(bufW: Int, bufH: Int): GlassCaptureSurfaceHandle? {
        if (!enabled || !started || engineDegraded || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val existing = activeCaptureHandle
        if (existing != null && !existing.released && existing.surface.isValid &&
            existing.width == bufW && existing.height == bufH
        ) {
            return existing
        }
        val sizeChanged = (requestedCaptureW > 0 && requestedCaptureH > 0) &&
            (requestedCaptureW != bufW || requestedCaptureH != bufH)
        if (requestedCaptureW != bufW || requestedCaptureH != bufH || existing == null) {
            requestedCaptureW = bufW
            requestedCaptureH = bufH
            if (sizeChanged || (existing != null && (existing.width != bufW || existing.height != bufH))) {
                val gen = captureGenerationCounter.incrementAndGet()
                hasLiveOesCapture = false
                captureSurfaceGeneration = 0
                engine?.updateCaptureStamp(activeCaptureOwnerId, gen, bufW, bufH)
            }
            getOrCreateEngine()?.prepareCaptureSurface(bufW, bufH)
        }
        return null
    }

    fun notifyLiveCapturePosted(
        captureOwnerId: Int,
        captureSurfaceGeneration: Int,
        captureLeftPx: Float,
        captureTopPx: Float,
        captureWidthPx: Float,
        captureHeightPx: Float,
        captureBufWidth: Int,
        captureBufHeight: Int,
        nowUptimeMs: Long,
    ) {
        if (captureOwnerId != activeCaptureOwnerId) return
        val gen = captureGenerationCounter.incrementAndGet()
        this.captureLeftPx = captureLeftPx
        this.captureTopPx = captureTopPx
        this.captureWidthPx = captureWidthPx
        this.captureHeightPx = captureHeightPx
        this.captureBufWidth = captureBufWidth
        this.captureBufHeight = captureBufHeight
        this.captureSurfaceGeneration = captureSurfaceGeneration
        this.lastCaptureUptimeMs = nowUptimeMs
        this.pendingSettleCapture = false
        this.hasLiveOesCapture = true
        this.consecutiveCaptureFailures = 0
        this.liveCaptureSeq = gen
        engine?.updateCaptureStamp(captureOwnerId, gen, captureBufWidth, captureBufHeight)
        // Never pack/dispatch synchronously inside drawWithContent; schedule coalesced async render.
        pendingForceDispatch = true
        scheduleCoalescedRender()
    }

    fun reportCaptureFailure() {
        consecutiveCaptureFailures++
        if (consecutiveCaptureFailures >= 2) {
            engineDegraded = true
            activeCaptureHandle = null
            hasLiveOesCapture = false
            captureSurfaceGeneration = 0
            inFlightAtlasRevision.set(0L)
            clearVisibleSnapshots()
            engine?.trimOnStop()
        }
    }

    fun isTypingPausedNow(nowUptimeMs: Long = SystemClock.uptimeMillis()): Boolean =
        nowUptimeMs < typingHoldUntilMs

    fun updateScrollInProgress(
        scrolling: Boolean,
        ownerId: Int = NO_CAPTURE_OWNER,
    ) {
        if (scrolling && ownerId != NO_CAPTURE_OWNER &&
            activeCaptureOwnerId != NO_CAPTURE_OWNER &&
            ownerId != activeCaptureOwnerId
        ) {
            return
        }
        val wasScrolling = scrollInProgress
        scrollInProgress = scrolling
        if (wasScrolling != scrolling) {
            mainHandler.removeCallbacks(scrollTickRunnable)
            mainHandler.removeCallbacks(settleConfirmRunnable)
            if (scrolling) {
                pendingSettleCapture = false
                if (!activePauseDuringScroll) {
                    if (!isRenderInFlight) {
                        captureDirtyNonce = captureDirtyNonce + 1
                    }
                    mainHandler.postDelayed(scrollTickRunnable, effectiveScrollCaptureIntervalMs())
                }
            } else {
                // Single post-rebound settle confirmation capture (+110ms) so scrolling stops cleanly on the final frame.
                mainHandler.postDelayed(settleConfirmRunnable, SETTLE_CONFIRM_DELAY_MS)
            }
            scheduleCoalescedRender()
        }
    }

    fun markTypingActivity(nowUptimeMs: Long = SystemClock.uptimeMillis()) {
        typingHoldUntilMs = nowUptimeMs + DownsampledBackdropMath.DEFAULT_TYPING_HOLD_MS
        mainHandler.removeCallbacks(typingResumeRunnable)
        mainHandler.postDelayed(typingResumeRunnable, DownsampledBackdropMath.DEFAULT_TYPING_HOLD_MS + 16L)
    }

    fun isPausedNow(nowUptimeMs: Long = SystemClock.uptimeMillis()): Boolean {
        if (nowUptimeMs < typingHoldUntilMs) return true
        return pauseDuringScroll && scrollInProgress
    }

    private val coalescedDispatchRunnable = Runnable {
        renderDispatchQueued = false
        val force = pendingForceDispatch
        pendingForceDispatch = false
        dispatchAtlasRenderIfDirty(force = force)
    }

    fun updateRootBounds(leftPx: Float, topPx: Float, widthPx: Float, heightPx: Float) {
        if (widthPx <= 1f || heightPx <= 1f) return
        val changed =
            kotlin.math.abs(this.viewportWidthPx - widthPx) > 1f ||
                kotlin.math.abs(this.viewportHeightPx - heightPx) > 1f ||
                kotlin.math.abs(this.viewportLeftPx - leftPx) > 1f ||
                kotlin.math.abs(this.viewportTopPx - topPx) > 1f
        this.viewportLeftPx = leftPx
        this.viewportTopPx = topPx
        this.viewportWidthPx = widthPx
        this.viewportHeightPx = heightPx
        if (changed) {
            scheduleCoalescedRender()
        }
    }

    fun updateEnvironment(
        isRootHost: Boolean,
        enabled: Boolean,
        pauseDuringScroll: Boolean,
        density: Float,
        night: Boolean,
        palette: String,
        accent: Color,
        baseBitmap: Bitmap?,
        baseRevision: Int,
    ) {
        if (!isRootHost && this.viewportWidthPx > 1f && this.viewportHeightPx > 1f) {
            if (baseBitmap != null && this.baseBitmap == null) {
                this.baseBitmap = baseBitmap
                this.baseRevision = baseRevision
                scheduleCoalescedRender()
            }
            return
        }
        val envChanged =
            this.enabled != enabled ||
                this.night != night ||
                this.palette != palette ||
                this.accent != accent ||
                this.baseRevision != baseRevision

        this.enabled = enabled
        this.pauseDuringScroll = pauseDuringScroll
        this.density = density.coerceIn(0.75f, 5.0f)
        this.night = night
        this.palette = palette
        this.accent = accent
        if (baseBitmap != null || isRootHost) {
            this.baseBitmap = baseBitmap
            this.baseRevision = baseRevision
        }
        this.isTypingPaused = { isPausedNow() }

        if (!enabled) {
            clearVisibleSnapshots()
            engine?.trimOnStop()
            return
        }
        if (envChanged) {
            scheduleCoalescedRender()
        }
    }

    fun registerOrUpdateIsland(island: GlassRegisteredIsland) {
        if (!enabled || engineDegraded) return
        val prev = islands[island.id]
        if (prev == island) return
        val hadChrome = hasActiveChromeIslands()
        islands[island.id] = island
        if (!hadChrome && hasActiveChromeIslands() && !hasLiveOesCapture) {
            captureDirtyNonce = captureDirtyNonce + 1
        }
        scheduleCoalescedRender()
    }

    fun unregisterIsland(id: String) {
        if (islands.remove(id) != null) {
            scheduleCoalescedRender()
        }
    }

    override fun onViewportRegionsChanged(
        paneKey: String,
        viewportLeftInRootPx: Float,
        viewportTopInRootPx: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        regions: List<ViewportContentRegion>,
    ) {
        if (!enabled || engineDegraded || !started) return
        if (this.viewportWidthPx <= 1f && viewportWidthPx > 1f) {
            this.viewportLeftPx = viewportLeftInRootPx
            this.viewportTopPx = viewportTopInRootPx
            this.viewportWidthPx = viewportWidthPx
            this.viewportHeightPx = viewportHeightPx
        }
        paneRegions[paneKey] = PaneViewportRegions(
            viewportLeftPx = viewportLeftInRootPx,
            viewportWidthPx = viewportWidthPx,
            regions = regions,
        )
        if (!isTypingPaused()) {
            if (activeCaptureHandle != null) {
                val nowMs = SystemClock.uptimeMillis()
                val scrolling = scrollInProgress
                if (!(scrolling && activePauseDuringScroll)) {
                    val minInterval = if (scrolling) effectiveScrollCaptureIntervalMs() else activeIdleIntervalMs
                    val overlapsChrome = scrolling || !hasLiveOesCapture ||
                        GlassSceneProxyMath.anyRegionIntersectsChromeIslands(
                            islands = islands.values,
                            paneLeftPx = viewportLeftInRootPx,
                            paneWidthPx = viewportWidthPx,
                            regions = regions,
                            density = density,
                        )
                    if (overlapsChrome &&
                        (!hasLiveOesCapture || !isRenderInFlight) &&
                        (!hasLiveOesCapture || (nowMs - lastCaptureUptimeMs) >= minInterval)
                    ) {
                        captureDirtyNonce = captureDirtyNonce + 1
                    }
                }
            } else {
                // Frame-0 fallback before OES SurfaceTexture is ready
                scheduleCoalescedRender()
            }
        }
    }

    fun requestModalBackdrop(
        modalKey: String,
        hostView: View,
        night: Boolean,
        palette: String,
        accent: Color,
    ) {
        if (!enabled || engineDegraded || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (activeModalKeys.containsKey(modalKey) && modalSnapshot?.night == night) return
        val reqRev = ++modalRevision
        activeModalKeys[modalKey] = reqRev
        val vw = viewportWidthPx.roundToInt().coerceAtLeast(hostView.width.coerceAtLeast(320))
        val vh = viewportHeightPx.roundToInt().coerceAtLeast(hostView.height.coerceAtLeast(200))
        val gl = getOrCreateEngine() ?: return

        GlassModalSnapshotter.captureWindowSnapshot(
            hostView = hostView,
            viewportWidthPx = vw,
            viewportHeightPx = vh,
            handler = mainHandler,
        ) { bmp ->
            if (bmp == null) return@captureWindowSnapshot
            if (activeModalKeys[modalKey] != reqRev || !started || engineDegraded) {
                if (!bmp.isRecycled) bmp.recycle()
                return@captureWindowSnapshot
            }
            gl.submitModalBake(
                ModalBakeCommand(
                    revision = reqRev,
                    snapshotBitmap = bmp,
                    night = night,
                    // Surface glaze & Beer-Lambert meniscus are applied uniformly in Compose (GlassV2SurfaceModifier),
                    // keeping the GPU modal texture as a pure blurred backdrop with zero double wash.
                    washArgb = 0,
                ),
            )
        }
    }

    fun releaseModalBackdrop(modalKey: String) {
        if (activeModalKeys.remove(modalKey) != null && activeModalKeys.isEmpty()) {
            modalSnapshot = null
        }
    }

    fun drawAtlasSlice(
        canvas: Canvas,
        slot: PackedAtlasSlot,
        islandWidthPx: Float,
        islandHeightPx: Float,
        paint: Paint,
    ) {
        val snap = atlasSnapshot ?: return
        drawAtlasSlice(canvas, snap, slot, islandWidthPx, islandHeightPx, paint)
    }

    internal fun drawAtlasSlice(
        canvas: Canvas,
        snap: AtlasFrameSnapshot,
        slot: PackedAtlasSlot,
        islandWidthPx: Float,
        islandHeightPx: Float,
        paint: Paint,
    ) {
        // Equal-size fast path: draw directly in 1 call with zero List<AtlasBlitPatch> allocation.
        if (GlassAtlasPacker.isEqualSizeFastPath(slot, islandWidthPx, islandHeightPx)) {
            val margin = slot.recordedShadowMarginPx
            val totalDstW = (islandWidthPx + margin * 2f).roundToInt().coerceAtLeast(2)
            val totalDstH = (islandHeightPx + margin * 2f).roundToInt().coerceAtLeast(2)
            val marginInt = margin.roundToInt()
            canvas.drawImageRect(
                image = snap.bitmap,
                srcOffset = IntOffset(slot.atlasX, slot.atlasY),
                srcSize = IntSize(slot.atlasWidth, slot.atlasHeight),
                dstOffset = IntOffset(-marginInt, -marginInt),
                dstSize = IntSize(totalDstW, totalDstH),
                paint = paint,
            )
            return
        }
        val patches = GlassAtlasPacker.computeBlitPatches(
            slot = slot,
            currentWidthPx = islandWidthPx,
            currentHeightPx = islandHeightPx,
        )
        for (p in patches) {
            canvas.drawImageRect(
                image = snap.bitmap,
                srcOffset = IntOffset(p.srcX, p.srcY),
                srcSize = IntSize(p.srcWidth, p.srcHeight),
                dstOffset = IntOffset(p.dstX, p.dstY),
                dstSize = IntSize(p.dstWidth, p.dstHeight),
                paint = paint,
            )
        }
    }

    internal fun onLifecycleStart() {
        started = true
        lastDispatchedSignature = Long.MIN_VALUE
        hasLiveOesCapture = false
        captureSurfaceGeneration = 0
        requestedCaptureW = 0
        requestedCaptureH = 0
        inFlightAtlasRevision.set(0L)
        captureDirtyNonce = captureDirtyNonce + 1
        scheduleCoalescedRender()
    }

    internal fun onLifecycleStop() {
        started = false
        mainHandler.removeCallbacks(coalescedDispatchRunnable)
        mainHandler.removeCallbacks(typingResumeRunnable)
        mainHandler.removeCallbacks(scrollTickRunnable)
        mainHandler.removeCallbacks(settleConfirmRunnable)
        renderDispatchQueued = false
        pendingForceDispatch = false
        activeCaptureHandle = null
        hasLiveOesCapture = false
        captureSurfaceGeneration = 0
        requestedCaptureW = 0
        requestedCaptureH = 0
        inFlightAtlasRevision.set(0L)
        cachedPackedLayout = null
        cachedPackedLayoutSignature = Long.MIN_VALUE
        clearVisibleSnapshots()
        engine?.trimOnStop()
    }

    internal fun releaseEngine() {
        started = false
        mainHandler.removeCallbacks(coalescedDispatchRunnable)
        mainHandler.removeCallbacks(typingResumeRunnable)
        mainHandler.removeCallbacks(scrollTickRunnable)
        mainHandler.removeCallbacks(settleConfirmRunnable)
        renderDispatchQueued = false
        pendingForceDispatch = false
        activeCaptureHandle = null
        hasLiveOesCapture = false
        captureSurfaceGeneration = 0
        captureOwnerStack.clear()
        activeCaptureOwnerId = NO_CAPTURE_OWNER
        inFlightAtlasRevision.set(0L)
        cachedPackedLayout = null
        cachedPackedLayoutSignature = Long.MIN_VALUE
        clearVisibleSnapshots()
        activeModalKeys.clear()
        engine?.release()
        engine = null
    }

    private fun clearVisibleSnapshots() {
        atlasSnapshot = null
        modalSnapshot = null
        lastDispatchedSignature = Long.MIN_VALUE
    }

    private fun scheduleCoalescedRender() {
        if (!enabled || !started || engineDegraded || renderDispatchQueued) return
        renderDispatchQueued = true
        mainHandler.post(coalescedDispatchRunnable)
    }

    private fun dispatchAtlasRenderIfDirty(force: Boolean) {
        if (!enabled || !started || engineDegraded) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (viewportWidthPx <= 1f || viewportHeightPx <= 1f) return
        val chromeIslands = islands.values.filter {
            it.level != UnifiedGlassLevel.MODAL && it.rootWidthPx >= 2f && it.rootHeightPx >= 2f
        }
        if (chromeIslands.isEmpty()) return

        val useLiveOes = hasLiveOesCapture && captureBufWidth >= 4 && captureBufHeight >= 4
        if (!useLiveOes && activeCaptureOwnerId != NO_CAPTURE_OWNER && !force) {
            val retained = atlasSnapshot
            val compatibleRetained = retained != null &&
                retained.night == night &&
                retained.palette == palette &&
                retained.baseRevision == baseRevision
            if (compatibleRetained) {
                // Retain the previous valid atlas while waiting for a fresh live capture after owner switch/resize.
                return
            }
        }
        val proxyRects = if (useLiveOes) {
            emptyList()
        } else {
            val proxyPalette = GlassProxyPaletteResolver.resolveProxyPalette(
                night = night,
                palette = palette,
                accent = accent,
            )
            GlassSceneProxyMath.buildCulledProxyRects(
                islands = chromeIslands,
                panesRegions = paneRegions.values.toList(),
                density = density,
                paletteColors = proxyPalette,
            )
        }

        val vwInt = viewportWidthPx.roundToInt()
        val vhInt = viewportHeightPx.roundToInt()
        val signature = computeRenderSignature(
            islands = chromeIslands,
            proxyRects = proxyRects,
            baseRevision = baseRevision,
            liveCaptureSeq = if (useLiveOes) liveCaptureSeq else 0L,
            night = night,
            palette = palette,
            accentArgb = accent.toArgb(),
            vw = vwInt,
            vh = vhInt,
        )
        if (!force && signature == lastDispatchedSignature && atlasSnapshot != null) return

        val layoutSignature = computeLayoutSignature(
            islands = chromeIslands,
            density = density,
            vw = vwInt,
            vh = vhInt,
        )
        val packed = if (cachedPackedLayout != null && layoutSignature == cachedPackedLayoutSignature) {
            cachedPackedLayout!!
        } else {
            val requests = chromeIslands.map { isl ->
                GlassIslandRequest(
                    id = isl.id,
                    rootLeftPx = isl.rootLeftPx,
                    rootTopPx = isl.rootTopPx,
                    rootWidthPx = isl.rootWidthPx,
                    rootHeightPx = isl.rootHeightPx,
                    cornerRadiusPx = isl.cornerRadiusPx,
                    cornerExponent = isl.cornerExponent,
                )
            }
            GlassAtlasPacker.pack(
                islands = requests,
                density = density,
            ).also { plan ->
                cachedPackedLayout = plan
                cachedPackedLayoutSignature = layoutSignature
            }
        }
        if (packed.slots.isEmpty()) return

        val gl = getOrCreateEngine() ?: return
        lastDispatchedSignature = signature
        val rev = ++atlasRevision
        val fallbackBgArgb = DreamColors.agslSpec(palette = palette, nightMode = night).baseColor.toArgb()
        inFlightAtlasRevision.set(rev)
        val accepted = gl.submitAtlasFrame(
            AtlasRenderCommand(
                revision = rev,
                baseBitmap = baseBitmap,
                baseRevision = baseRevision,
                fallbackBgArgb = fallbackBgArgb,
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
                density = density,
                night = night,
                islands = chromeIslands,
                proxyRects = proxyRects,
                packedLayout = packed,
                hasLiveOesFrame = useLiveOes,
                captureLeftPx = captureLeftPx,
                captureTopPx = captureTopPx,
                captureWidthPx = captureWidthPx,
                captureHeightPx = captureHeightPx,
                captureBufWidth = captureBufWidth,
                captureBufHeight = captureBufHeight,
                palette = palette,
                captureOwnerId = activeCaptureOwnerId,
                captureGeneration = if (useLiveOes) liveCaptureSeq else captureGenerationCounter.get(),
                captureSurfaceGeneration = if (useLiveOes) captureSurfaceGeneration else 0,
            ),
        )
        if (!accepted) {
            inFlightAtlasRevision.compareAndSet(rev, 0L)
        }
    }

    private fun getOrCreateEngine(): GlassGlThreadEngine? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || engineDegraded) return null
        engine?.let { return it }
        val created = GlassGlThreadEngine(
            mainHandler = mainHandler,
            onAtlasReady = { snapshot ->
                inFlightAtlasRevision.compareAndSet(snapshot.revision, 0L)
                val ownerCompatible = snapshot.captureOwnerId == NO_CAPTURE_OWNER ||
                    activeCaptureOwnerId == NO_CAPTURE_OWNER ||
                    snapshot.captureOwnerId == activeCaptureOwnerId
                if (started && enabled && !engineDegraded && ownerCompatible) {
                    atlasSnapshot = snapshot
                }
            },
            onModalReady = { snapshot ->
                if (started && enabled && !engineDegraded && activeModalKeys.isNotEmpty()) {
                    modalSnapshot = snapshot
                }
            },
            onEngineHealthChanged = { healthy ->
                if (!healthy) {
                    engineDegraded = true
                    activeCaptureHandle = null
                    hasLiveOesCapture = false
                    captureSurfaceGeneration = 0
                    inFlightAtlasRevision.set(0L)
                    clearVisibleSnapshots()
                }
            },
            onCaptureSurfaceReady = { handle ->
                activeCaptureHandle = handle
                if (handle != null && started && enabled && !engineDegraded) {
                    captureDirtyNonce = captureDirtyNonce + 1
                }
            },
            onAtlasRenderSettled = { settledRevision ->
                inFlightAtlasRevision.compareAndSet(settledRevision, 0L)
            },
        )
        created.updateCaptureStamp(
            ownerId = activeCaptureOwnerId,
            generation = captureGenerationCounter.get(),
            bufWidth = if (hasLiveOesCapture) captureBufWidth else 0,
            bufHeight = if (hasLiveOesCapture) captureBufHeight else 0,
        )
        engine = created
        return created
    }

    private fun computeLayoutSignature(
        islands: List<GlassRegisteredIsland>,
        density: Float,
        vw: Int,
        vh: Int,
    ): Long {
        var h = 1469598103934665603L
        fun mix(v: Long) {
            h = (h xor v) * 1099511628211L
        }
        mix(density.toRawBits().toLong())
        mix(vw.toLong())
        mix(vh.toLong())
        mix(islands.size.toLong())
        for (isl in islands) {
            mix(isl.id.hashCode().toLong())
            mix(isl.rootLeftPx.roundToInt().toLong())
            mix(isl.rootTopPx.roundToInt().toLong())
            mix(isl.rootWidthPx.roundToInt().toLong())
            mix(isl.rootHeightPx.roundToInt().toLong())
            mix(isl.cornerRadiusPx.roundToInt().toLong())
            mix(isl.cornerExponent.toRawBits().toLong())
        }
        return h
    }

    private fun computeRenderSignature(
        islands: List<GlassRegisteredIsland>,
        proxyRects: List<ProxyDrawRect>,
        baseRevision: Int,
        liveCaptureSeq: Long,
        night: Boolean,
        palette: String,
        accentArgb: Int,
        vw: Int,
        vh: Int,
    ): Long {
        var h = 1469598103934665603L
        fun mix(v: Long) {
            h = (h xor v) * 1099511628211L
        }
        mix(baseRevision.toLong())
        mix(liveCaptureSeq)
        mix(if (night) 1L else 0L)
        mix(palette.hashCode().toLong())
        mix(accentArgb.toLong())
        mix(vw.toLong())
        mix(vh.toLong())
        for (isl in islands) {
            mix(isl.id.hashCode().toLong())
            mix(isl.rootLeftPx.roundToInt().toLong())
            mix(isl.rootTopPx.roundToInt().toLong())
            mix(isl.rootWidthPx.roundToInt().toLong())
            mix(isl.rootHeightPx.roundToInt().toLong())
            mix(isl.style.bodyTopArgb.toLong())
        }
        for (r in proxyRects) {
            mix(r.leftPx.roundToInt().toLong())
            mix(r.topPx.roundToInt().toLong())
            mix(r.rightPx.roundToInt().toLong())
            mix(r.bottomPx.roundToInt().toLong())
            mix(r.colorArgb.toLong())
        }
        return h
    }

    companion object {
        const val NO_CAPTURE_OWNER = 0
        const val MIN_IDLE_CAPTURE_INTERVAL_MS = 220L
        const val MIN_SCROLL_CAPTURE_INTERVAL_MS = 50L
        const val SETTLE_CONFIRM_DELAY_MS = 110L
    }
}

@Composable
internal fun rememberGlassRendererV2State(): Pair<GlassRendererV2State, Boolean> {
    val inherited = LocalRootGlassRendererV2.current
    val state = remember(inherited) {
        inherited ?: GlassRendererV2State(Handler(Looper.getMainLooper()))
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val isRootHost = inherited == null

    DisposableEffect(state, lifecycleOwner, isRootHost) {
        if (!isRootHost) {
            return@DisposableEffect onDispose {}
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> state.onLifecycleStart()
                Lifecycle.Event.ON_STOP -> state.onLifecycleStop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            state.releaseEngine()
        }
    }
    return state to isRootHost
}
