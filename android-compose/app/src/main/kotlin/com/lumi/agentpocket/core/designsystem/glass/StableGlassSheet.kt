package com.lumi.agentpocket

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import android.os.Build
import com.lumi.agentpocket.core.designsystem.glass.v2.LocalGlassRendererV2
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.theme.keepSheetOnStatusBarSwipe
import com.lumi.agentpocket.core.theme.PocketDialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.kyant.backdrop.Backdrop
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt


/**
 * Authoritative optical presets for all Liquid Glass bottom sheets (ISS-282):
 * - [LIGHT_ACTION]: short quick pickers (`添加附件`, quick model/choice sheets) — airy physical frosted glass.
 * - [DENSE_READER]: info-dense sheets (`会话状态`, `子代理看板`, `本轮过程`, `目标`, `设置`, `大纲`, `项目与中枢`)
 *   — deep, high-legibility physical frosted glass with vibrancy & curved top-bevel skylight.
 */
enum class GlassSheetPreset {
    LIGHT_ACTION,
    DENSE_READER
}

/**
 * Pure deterministic optical parameter bundle resolved for ([GlassSheetPreset], [night], [palette]).
 * Zero [GlassProbe] hits so unit tests can assert blur & translucency bounds directly.
 */
internal data class GlassSheetOpticalSpec(
    val preset: GlassSheetPreset,
    val blurRadiusDp: Float,
    val dialogBlurBehindDp: Float,
    val vibrancySaturation: Float,
    val veilTop: Color,
    val veilMid: Color,
    val veilBottom: Color,
    val veilTopAlpha: Float,
    val veilMidAlpha: Float,
    val veilBottomAlpha: Float,
    val topSheenAlpha: Float,
    val rimHighlightAlpha: Float,
    val scrimMaxAlpha: Float
)

internal fun resolveGlassSheetOpticalSpec(
    preset: GlassSheetPreset,
    night: Boolean,
    palette: String = "mint"
): GlassSheetOpticalSpec {
    val recipe = GlassMaterialSource.resolve(night = night, palette = palette)
    val baseTop = recipe.sheetTop
    val baseMid = recipe.sheetMid
    val baseBot = recipe.sheetBottom
    return when (preset) {
        GlassSheetPreset.LIGHT_ACTION -> {
            val topA = if (night) 0.66f else 0.72f
            val midA = if (night) 0.62f else 0.69f
            val botA = if (night) 0.68f else 0.74f
            GlassSheetOpticalSpec(
                preset = preset,
                blurRadiusDp = 16f,
                dialogBlurBehindDp = 16f,
                vibrancySaturation = if (night) 1.24f else 1.18f,
                veilTop = baseTop.copy(alpha = topA),
                veilMid = baseMid.copy(alpha = midA),
                veilBottom = baseBot.copy(alpha = botA),
                veilTopAlpha = topA,
                veilMidAlpha = midA,
                veilBottomAlpha = botA,
                topSheenAlpha = recipe.sheetTopSheenAlpha,
                rimHighlightAlpha = recipe.sheetRimHighlightAlpha,
                scrimMaxAlpha = if (night) 0.46f else 0.18f
            )
        }
        GlassSheetPreset.DENSE_READER -> {
            val topA = if (night) 0.88f else 0.88f
            val midA = if (night) 0.86f else 0.86f
            val botA = if (night) 0.89f else 0.89f
            GlassSheetOpticalSpec(
                preset = preset,
                blurRadiusDp = 24f,
                dialogBlurBehindDp = 24f,
                vibrancySaturation = if (night) 1.28f else 1.20f,
                veilTop = baseTop.copy(alpha = topA),
                veilMid = baseMid.copy(alpha = midA),
                veilBottom = baseBot.copy(alpha = botA),
                veilTopAlpha = topA,
                veilMidAlpha = midA,
                veilBottomAlpha = botA,
                topSheenAlpha = recipe.sheetTopSheenAlpha,
                rimHighlightAlpha = recipe.sheetRimHighlightAlpha,
                scrimMaxAlpha = if (night) 0.64f else 0.22f
            )
        }
    }
}

/**
 * Unified glass bottom sheet with native drag-to-dismiss & optional peek-to-expand spring physics.
 *
 * Unlike Material3 1.4 ModalBottomSheet (whose parent `onPreScroll` intercepts upward drags and fights
 * inner `verticalScroll`/`LazyColumn` bounce physics), this sheet keeps layout height constant and
 * translates via `graphicsLayer { translationY = offsetPx }` clamped strictly to `[0f, sheetHeightPx]`:
 * - Once expanded (`offsetPx <= 0.5f`), upward drags/flings are NEVER intercepted.
 * - Downward drags on the drag handle OR when inner scroll reaches the top pull the sheet smoothly
 *   with synchronized scrim dimming, then spring to peek/expanded or dismiss cleanly.
 */
@Composable
fun StableGlassBottomSheet(
    onDismissRequest: () -> Unit,
    night: Boolean,
    palette: String,
    cornerRadius: Dp = 28.dp,
    contentColor: Color = DreamColors.inkPrimary(night, palette),
    peekFraction: Float? = null,
    fullBleedTop: Boolean = false,
    animateEntrance: Boolean = true,
    highLegibility: Boolean = false,
    preset: GlassSheetPreset = GlassSheetPreset.DENSE_READER,
    frostedBackdrop: Backdrop? = null,
    containerColor: Color = Color.Unspecified,
    entranceTravel: Dp? = null,
    windowBlur: Boolean = true,
    padMaxWidthDp: Dp = 640.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val isPadFloatingCard = !fullBleedTop && LocalConfiguration.current.screenWidthDp >= 840
    fun outline(radius: Dp) = if (isPadFloatingCard) {
        resolveFastGlassShape(
            shape = ContinuousRoundedRectangle(radius),
            fallbackCornerDp = radius,
        )
    } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        RoundedCornerShape(topStart = radius, topEnd = radius, bottomStart = 0.dp, bottomEnd = 0.dp)
    } else {
        ContinuousRoundedRectangle(
            topStart = radius, topEnd = radius, bottomStart = 0.dp, bottomEnd = 0.dp
        )
    }
    val renderPolicy = LocalRenderPolicy.current
    val captureAllowed = canCaptureGlassBackdrop()
    val effectiveFrostedBackdrop = frostedBackdrop.takeIf { captureAllowed }
    val effectiveCornerRadius = if (isPadFloatingCard) 24.dp else cornerRadius
    val material = rememberPocketDrawerMaterial(night, effectiveCornerRadius, ::outline, nativeGlass = true)
    val glassOptics = material == null || material.recipe.base == PocketMaterialBase.Glass
    if (glassOptics && TRACE_GLASS) GlassProbe.hit("StableGlassBottomSheet")
    val reduceMotion by rememberUpdatedState(LocalReduceMotion.current || material?.recipe?.snapMotion == true)
    val effectivePreset = if (highLegibility) GlassSheetPreset.DENSE_READER else preset
    val opticalSpec = remember(effectivePreset, night, palette) {
        resolveGlassSheetOpticalSpec(preset = effectivePreset, night = night, palette = palette)
    }
    val scope = rememberCoroutineScope()
    val latestOnDismiss by rememberUpdatedState(onDismissRequest)
    val animateEntranceOnMount = remember { animateEntrance && !reduceMotion }
    val entranceTravelPx = with(LocalDensity.current) { entranceTravel?.toPx() }
    var sheetHeightPx by remember { mutableFloatStateOf(0f) }
    var offsetPx by remember { mutableFloatStateOf(if (animateEntranceOnMount) Float.NaN else 0f) }
    var awaitingFirstDraw by remember { mutableStateOf(false) }
    var entryTint by remember { mutableFloatStateOf(1f) }
    var entryAlpha by remember { mutableFloatStateOf(1f) }
    var closing by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<Job?>(null) }

    fun peekOffsetFor(height: Float): Float {
        if (peekFraction == null || height <= 1f) return 0f
        return (height * (1f - peekFraction.coerceIn(0.35f, 0.92f))).coerceAtLeast(0f)
    }

    fun animateOffsetTo(
        target: Float,
        initialVelocity: Float = 0f,
        waitForFirstDraw: Boolean = false,
        shortEntry: Boolean = false,
        onFinished: (() -> Unit)? = null
    ) {
        settleJob?.cancel()
        val maxH = if (sheetHeightPx > 1f) sheetHeightPx else 1200f
        val start = if (offsetPx.isNaN()) maxH else offsetPx.coerceIn(0f, maxH)
        val clampedTarget = target.coerceIn(0f, maxH)
        if (reduceMotion) {
            awaitingFirstDraw = false
            offsetPx = clampedTarget
            onFinished?.invoke()
            return
        }
        awaitingFirstDraw = waitForFirstDraw
        if (shortEntry) {
            entryTint = enteringPanelTint(0f)
            entryAlpha = enteringPanelContentAlpha(0f)
        }
        settleJob = scope.launch {
            try {
                val effectiveMaxH: Float
                val effectiveStart: Float
                val effectiveTarget: Float
                if (waitForFirstDraw) {
                    // Park offscreen across 2 vsyncs so Dialog creation, first layout, and GPU upload
                    // complete before the entrance spring starts ticking at a clean t = 0 frame.
                    withFrameNanos { }
                    withFrameNanos { }
                    awaitingFirstDraw = false
                    val readyHeight = if (sheetHeightPx > 1f) sheetHeightPx else start
                    effectiveMaxH = readyHeight
                    effectiveStart = readyHeight
                    effectiveTarget = peekOffsetFor(readyHeight).coerceIn(0f, readyHeight)
                    offsetPx = readyHeight
                } else {
                    effectiveMaxH = maxH
                    effectiveStart = start
                    effectiveTarget = clampedTarget
                }
                animate(
                    initialValue = effectiveStart,
                    targetValue = effectiveTarget,
                    initialVelocity = initialVelocity,
                    animationSpec = if (onFinished != null) {
                        tween(durationMillis = 210, easing = FastOutSlowInEasing)
                    } else if (shortEntry) {
                        panelEntryAnimation
                    } else {
                        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
                    }
                ) { value, _ ->
                    val currentMax = if (sheetHeightPx > 1f) sheetHeightPx else effectiveMaxH
                    offsetPx = value.coerceIn(0f, currentMax)
                    if (shortEntry && effectiveStart > effectiveTarget) {
                        val p = (effectiveStart - value) / (effectiveStart - effectiveTarget)
                        entryTint = enteringPanelTint(p)
                        entryAlpha = enteringPanelContentAlpha(p)
                    }
                }
            } finally {
                if (shortEntry) {
                    entryTint = 1f
                    entryAlpha = 1f
                }
                if (waitForFirstDraw) awaitingFirstDraw = false
                onFinished?.invoke()
            }
        }
    }

    fun dismissWithAnimation(initialVelocity: Float = 0f) {
        if (closing) return
        closing = true
        val target = if (sheetHeightPx > 1f) sheetHeightPx else 1200f
        animateOffsetTo(target, initialVelocity.coerceAtLeast(0f)) {
            latestOnDismiss()
        }
    }

    fun settleSheet(velocityY: Float) {
        if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return
        val cur = offsetPx.coerceIn(0f, sheetHeightPx)
        val peekOff = peekOffsetFor(sheetHeightPx)
        val hasPeek = peekFraction != null && peekOff > 24f

        when {
            velocityY > 2200f -> dismissWithAnimation(velocityY)
            velocityY > 1050f -> {
                if (hasPeek && cur < peekOff - 24f) animateOffsetTo(peekOff, velocityY)
                else dismissWithAnimation(velocityY)
            }
            velocityY < -900f -> animateOffsetTo(0f, velocityY)
            !hasPeek -> {
                if (cur > sheetHeightPx * 0.28f) dismissWithAnimation(velocityY)
                else animateOffsetTo(0f, velocityY)
            }
            else -> {
                val dismissThreshold = peekOff + (sheetHeightPx - peekOff) * 0.34f
                val expandThreshold = peekOff * 0.52f
                when {
                    cur > dismissThreshold -> dismissWithAnimation(velocityY)
                    cur < expandThreshold -> animateOffsetTo(0f, velocityY)
                    else -> animateOffsetTo(peekOff, velocityY)
                }
            }
        }
    }

    val sheetNestedScroll = remember(peekFraction) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return Offset.Zero
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val dy = available.y
                if (dy < 0f && offsetPx > 0.5f) {
                    awaitingFirstDraw = false
                    settleJob?.cancel()
                    val next = (offsetPx + dy).coerceAtLeast(0f)
                    val consumed = next - offsetPx
                    offsetPx = next
                    return Offset(0f, consumed)
                }
                if (dy > 0f && offsetPx > 0.5f) {
                    awaitingFirstDraw = false
                    settleJob?.cancel()
                    val next = (offsetPx + dy).coerceAtMost(sheetHeightPx)
                    val consumed = next - offsetPx
                    offsetPx = next
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return Offset.Zero
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val dy = available.y
                if (dy > 0f) {
                    settleJob?.cancel()
                    val next = (offsetPx + dy).coerceAtMost(sheetHeightPx)
                    val consumedY = next - offsetPx
                    offsetPx = next
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return Velocity.Zero
                if (offsetPx > 0.5f) {
                    settleSheet(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return Velocity.Zero
                if (offsetPx > 0.5f) {
                    settleSheet(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }
        }
    }

    val handleDragState = rememberDraggableState { delta ->
        if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return@rememberDraggableState
        awaitingFirstDraw = false
        settleJob?.cancel()
        offsetPx = (offsetPx + delta).coerceIn(0f, sheetHeightPx)
    }

    val maxScrimAlpha = opticalSpec.scrimMaxAlpha
    val sheetInk = material?.ink ?: contentColor
    val handleColor = sheetInk.copy(alpha = if (night) 0.30f else 0.22f)
    val sheetShape = material?.shape ?: outline(effectiveCornerRadius)

    val accent = material?.accent ?: DreamColors.themeAccent(palette, night)
    val sheetContext = LocalContext.current
    val allowWindowBlur = windowBlur && glassOptics &&
        (renderPolicy.allowWindowBlur || renderPolicy.allowDownsampledOpticalBackdrop) &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val hasHardwareWindowBlur = remember(sheetContext, allowWindowBlur) {
        allowWindowBlur &&
            runCatching {
                sheetContext.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled != false
            }.getOrDefault(true)
    }
    val sheetBody: @Composable () -> Unit = {
        Box(modifier = Modifier.fillMaxSize()) {
            // Dynamic Scrim
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val fraction = when {
                            sheetHeightPx > 1f && !offsetPx.isNaN() -> 1f - offsetPx / sheetHeightPx
                            animateEntranceOnMount -> 0f
                            else -> 1f
                        }
                        alpha = maxScrimAlpha * fraction.coerceIn(0f, 1f) * entryTint
                    }
                    .background(material?.scrim ?: Color.Black)
                    .keepSheetOnStatusBarSwipe()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { dismissWithAnimation() }
                    )
            )

            val activeFrostedBackdrop = effectiveFrostedBackdrop?.takeIf { hasHardwareWindowBlur }
            val activeGlassV2 = if (glassOptics && activeFrostedBackdrop == null) {
                LocalGlassRendererV2.current?.takeIf { !it.engineDegraded }
            } else null
            val activeDownsampledBackdrop = if (
                glassOptics &&
                activeFrostedBackdrop == null &&
                activeGlassV2 == null &&
                canCaptureDownsampledBackdrop()
            ) {
                LocalDownsampledBackdrop.current
            } else null
            val useGpuFrost = activeFrostedBackdrop != null
            val useDownsampledFrost = (activeDownsampledBackdrop != null || activeGlassV2 != null) &&
                LocalPocketOverlayPortal.current != null
            var restingCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
            // Bottom Sheet / Pad Centered Floating Glass Card Container (ISS-353)
            Box(
                modifier = Modifier
                    .align(if (isPadFloatingCard) Alignment.Center else Alignment.BottomCenter)
                    .then(
                        if (isPadFloatingCard) {
                            Modifier
                                .widthIn(max = padMaxWidthDp)
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 20.dp)
                                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.84f).coerceAtLeast(360f).dp)
                        } else {
                            Modifier.fillMaxWidth()
                        }
                    )
                    .statusBarsPadding()
                    .then(if (fullBleedTop) Modifier.fillMaxHeight() else if (isPadFloatingCard) Modifier else Modifier.padding(top = 12.dp))
                    .imePadding()
                    .then(if (useGpuFrost || useDownsampledFrost) Modifier.onGloballyPositioned { restingCoordinates = it } else Modifier)
            ) {
                val sheetMotionMod = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { sz ->
                        val h = sz.height.toFloat()
                        if (h <= 1f) return@onSizeChanged
                        val oldHeight = sheetHeightPx
                        val firstMeasure = oldHeight <= 1f || offsetPx.isNaN()
                        sheetHeightPx = h
                        if (firstMeasure) {
                            if (animateEntranceOnMount) {
                                val resting = peekOffsetFor(h)
                                offsetPx = sheetEntranceOffsetPx(h, resting, entranceTravelPx)
                                animateOffsetTo(resting, waitForFirstDraw = entranceTravelPx == null, shortEntry = entranceTravelPx != null)
                            } else {
                                offsetPx = peekOffsetFor(h)
                            }
                        } else if (!closing) {
                            offsetPx = when {
                                awaitingFirstDraw || (oldHeight > 1f && offsetPx >= oldHeight - 1f) -> h
                                offsetPx <= 0.5f -> 0f
                                else -> offsetPx.coerceIn(0f, h)
                            }
                        }
                    }
                    .graphicsLayer {
                        // Reuse the composed outline (including text) while only its position changes.
                        if (useGpuFrost) compositingStrategy = CompositingStrategy.Offscreen
                        if (offsetPx.isNaN()) {
                            alpha = 0f
                            translationY = 4000f
                        } else {
                            alpha = entryAlpha
                            translationY = offsetPx
                        }
                    }
                    // On wide landscape Pad floating modal cards, disable inner-scroll pull-to-dismiss
                    // so scrolling long lists/diffs to the top never accidentally closes the dialog (ISS-358).
                    .then(if (isPadFloatingCard) Modifier else Modifier.nestedScroll(sheetNestedScroll))

                val useUnifiedDialogVeil = glassOptics && !useGpuFrost && !useDownsampledFrost &&
                    (material != null || containerColor == Color.Unspecified)
                val sheetSurfaceMod = when {
                    activeFrostedBackdrop != null -> sheetMotionMod.clip(sheetShape).frostedSheetSurface(
                        backdrop = activeFrostedBackdrop,
                        restingCoordinates = { restingCoordinates },
                        night = night,
                        accent = accent,
                        spec = opticalSpec
                    )
                    useDownsampledFrost -> sheetMotionMod.unifiedGlassSurface(
                        level = UnifiedGlassLevel.MODAL,
                        shape = sheetShape,
                        night = night,
                        palette = palette,
                        accent = accent,
                        fallbackCornerDp = effectiveCornerRadius,
                        restingRootPositionOverride = {
                            restingCoordinates?.takeIf { it.isAttached }?.positionInRoot()
                        },
                    )
                    useUnifiedDialogVeil -> sheetMotionMod.clip(sheetShape).dialogGlassSheetSurface(
                        night = night,
                        accent = accent,
                        spec = opticalSpec,
                        hasWindowBlurBehind = hasHardwareWindowBlur
                    )
                    else -> sheetMotionMod
                }

                val fallbackSurfaceColor = when {
                    useGpuFrost || useDownsampledFrost || useUnifiedDialogVeil || material != null -> Color.Transparent
                    else -> containerColor
                }

                Surface(
                    shape = sheetShape,
                    color = fallbackSurfaceColor,
                    contentColor = sheetInk,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = sheetSurfaceMod
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(sheetShape)
                            .then(if (glassOptics) Modifier.liquidGlassSheetOverlay(
                                cornerRadius = material?.recipe?.radiusDp?.dp ?: effectiveCornerRadius,
                                night = night,
                                accent = accent,
                                shape = sheetShape,
                                topSheenAlpha = opticalSpec.topSheenAlpha,
                                rimHighlightAlpha = opticalSpec.rimHighlightAlpha
                            ) else Modifier)
                            .then(material?.modifier ?: Modifier)
                            .then(if (isPadFloatingCard) Modifier else Modifier.navigationBarsPadding())
                    ) {
                        if (isPadFloatingCard) {
                            Spacer(Modifier.height(16.dp))
                        } else {
                            // Tactile Drag Handle Zone (always draggable regardless of inner scroll)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(26.dp)
                                    .draggable(
                                        state = handleDragState,
                                        orientation = Orientation.Vertical,
                                        onDragStopped = { velocity -> settleSheet(velocity) }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(38.dp)
                                        .height(4.dp)
                                        .clip(CircleShape)
                                        .background(handleColor)
                                )
                            }
                        }
                        ProvidePocketMaterialColors(material) { content() }
                    }
                }
            }
        }
    }

    val activePortal = LocalPocketOverlayPortal.current
    val hostInPortal = activePortal != null &&
        glassOptics &&
        (
            effectiveFrostedBackdrop != null ||
                LocalGlassRendererV2.current != null ||
                (canCaptureDownsampledBackdrop() && LocalDownsampledBackdrop.current != null)
            )

    if (hostInPortal && activePortal != null) {
        val portalEntryId = remember { "stable-sheet-${System.identityHashCode(scope)}" }
        val entry = remember(portalEntryId) {
            PocketOverlayPortalEntry(
                id = portalEntryId,
                anchorBoundsInRoot = null,
                offset = androidx.compose.ui.unit.DpOffset.Zero,
                onDismiss = { dismissWithAnimation() },
                fullscreenModal = true,
                content = {
                    BackHandler { dismissWithAnimation() }
                    sheetBody()
                },
            )
        }
        entry.onDismiss = { dismissWithAnimation() }
        entry.content = {
            BackHandler { dismissWithAnimation() }
            sheetBody()
        }
        DisposableEffect(activePortal, portalEntryId) {
            activePortal.upsert(entry)
            onDispose { activePortal.remove(portalEntryId) }
        }
    } else if (effectiveFrostedBackdrop != null) {
        BackHandler { dismissWithAnimation() }
        sheetBody()
    } else {
        val blurPx = with(LocalDensity.current) { opticalSpec.dialogBlurBehindDp.dp.roundToPx() }
        PocketDialog(
            onDismissRequest = { dismissWithAnimation() },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                dismissOnBackPress = true,
                dismissOnClickOutside = false
            )
        ) {
            val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect {
                if (dialogWindow != null) {
                    if (dialogWindow.attributes.dimAmount != 0f) dialogWindow.setDimAmount(0f)
                    if (dialogWindow.attributes.windowAnimations != 0) dialogWindow.setWindowAnimations(0)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        runCatching {
                            val attrs = dialogWindow.attributes
                            val flag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                            if (hasHardwareWindowBlur && ((attrs.flags and flag) == 0 || attrs.blurBehindRadius != blurPx)) {
                                attrs.flags = attrs.flags or flag
                                attrs.blurBehindRadius = blurPx
                                dialogWindow.attributes = attrs
                            } else if (!hasHardwareWindowBlur && (attrs.flags and flag) != 0) {
                                dialogWindow.clearFlags(flag)
                            }
                        }
                    }
                }
            }
            ProvideAppLanguageLocals {
                sheetBody()
            }
        }
    }
}

// Record the live backdrop at the sheet's resting position with Kyant-matched vibrancy + preset blur.
// The render layer and its translucent veil travel with the sheet, so dragging stays locked at 120Hz.
private fun Modifier.frostedSheetSurface(
    backdrop: Backdrop,
    restingCoordinates: () -> LayoutCoordinates?,
    night: Boolean,
    accent: Color,
    spec: GlassSheetOpticalSpec
): Modifier = drawWithCache {
    val sampleSize = IntSize(
        (size.width / 4f).roundToInt().coerceAtLeast(1),
        (size.height / 4f).roundToInt().coerceAtLeast(1)
    )
    val sx = sampleSize.width / size.width.coerceAtLeast(1f)
    val sy = sampleSize.height / size.height.coerceAtLeast(1f)
    val layer = obtainGraphicsLayer()
    val radius = spec.blurRadiusDp.dp.toPx()
    layer.renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        runCatching {
            val blur = AndroidRenderEffect.createBlurEffect(radius * sx, radius * sy, Shader.TileMode.CLAMP)
            val satMatrix = ColorMatrix().apply { setSaturation(spec.vibrancySaturation) }
            val vibrancy = AndroidRenderEffect.createColorFilterEffect(ColorMatrixColorFilter(satMatrix))
            AndroidRenderEffect.createChainEffect(blur, vibrancy).asComposeRenderEffect()
        }.getOrElse {
            BlurEffect(radius * sx, radius * sy, TileMode.Clamp)
        }
    } else {
        BlurEffect(radius * sx, radius * sy, TileMode.Clamp)
    }
    val coordinates = restingCoordinates()
    layer.record(size = sampleSize) {
        scale(sx, sy, Offset.Zero) {
            with(backdrop) { drawBackdrop(this@drawWithCache, coordinates) }
        }
    }
    val veil = Brush.verticalGradient(
        0f to spec.veilTop,
        0.48f to spec.veilMid,
        1f to spec.veilBottom
    )
    val glow = if (night) null else Brush.radialGradient(
        listOf(accent.copy(alpha = 0.06f), Color.Transparent),
        center = Offset(size.width * 0.85f, size.height * 0.06f),
        radius = maxOf(size.width, size.height).coerceAtLeast(1f) * 0.72f
    )
    onDrawBehind {
        scale(1f / sx, 1f / sy, Offset.Zero) { drawLayer(layer) }
        drawRect(veil)
        if (glow != null) drawRect(glow)
    }
}

// Coherent translucent multi-stop veil + corner ambient optical glow for Dialog-hosted Liquid Glass sheets.
// Never assume OEM window FLAG_BLUR_BEHIND actually blurs behind transparent Compose dialogs (e.g. HyperOS/HarmonyOS):
// lock separate-window fallback dialogs to 0.98/0.96/0.98 frosted density so underlying chat text can NEVER bleed through.
private fun Modifier.dialogGlassSheetSurface(
    night: Boolean,
    accent: Color,
    spec: GlassSheetOpticalSpec,
    hasWindowBlurBehind: Boolean
): Modifier = drawWithCache {
    val recipe = GlassMaterialSource.resolve(night = night)
    val (topA, midA, botA) = Triple(1.00f, 0.99f, 1.00f)
    val veil = Brush.verticalGradient(
        0f to recipe.bodyTop.copy(alpha = topA),
        0.50f to recipe.bodyMid.copy(alpha = midA),
        1f to recipe.bodyBottom.copy(alpha = botA)
    )
    onDrawBehind {
        drawRect(veil)
    }
}

@Composable
internal fun ApplyGlassPopupWindowBlur(blurRadiusDp: Dp = 18.dp) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val renderPolicy = LocalRenderPolicy.current
    if (!renderPolicy.allowWindowBlur && !renderPolicy.allowDownsampledOpticalBackdrop) return
    val popupView = LocalView.current
    val popupContext = LocalContext.current
    val blurPx = with(LocalDensity.current) { blurRadiusDp.roundToPx() }
    SideEffect {
        runCatching {
            val wm = popupContext.getSystemService(WindowManager::class.java) ?: return@runCatching
            if (wm.isCrossWindowBlurEnabled == false) return@runCatching
            val root = popupView.rootView
            val lp = root.layoutParams as? WindowManager.LayoutParams ?: return@runCatching
            val flag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            if ((lp.flags and flag) == 0 || lp.blurBehindRadius != blurPx) {
                lp.flags = lp.flags or flag
                lp.blurBehindRadius = blurPx
                wm.updateViewLayout(root, lp)
            }
        }
    }
}

@Composable
fun SheetCloseButton(
    night: Boolean,
    inkMain: Color,
    onClick: () -> Unit
) {
    if (TRACE_GLASS) GlassProbe.hit("SheetCloseButton")
    val glassEdge = DreamColors.glassBorder(night)
    val closeDesc = stringResource(R.string.common_close_panel)
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(DreamColors.glassPillIdle(night))
            .border(0.85.dp, glassEdge, CircleShape)
            .semantics { contentDescription = closeDesc }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Rounded.Close, contentDescription = null, tint = inkMain, modifier = Modifier.size(16.dp))
    }
}

/**
 * Top-bar compact summary strip per WORKBENCH-CONTRACT.md:
 * Always shows (1) current model, (2) lowest-remaining applicable quota window, (3) session actual context.
 * Tapping anywhere opens the unified Model + Quota + Context sheet.
 */
