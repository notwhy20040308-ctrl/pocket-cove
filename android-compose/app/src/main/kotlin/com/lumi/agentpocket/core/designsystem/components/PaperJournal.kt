package com.lumi.agentpocket

import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.lumi.agentpocket.skin.paper.PaperMaterialSource

internal val LocalPaperJournal = staticCompositionLocalOf { false }
internal val LocalActiveSkinId = staticCompositionLocalOf { "liquid_glass" }

internal object JournalPaper {
    fun page(night: Boolean) = PaperMaterialSource.resolve(night).page
    fun card(night: Boolean) = PaperMaterialSource.resolve(night).card
    fun note(night: Boolean) = PaperMaterialSource.resolve(night).note
    fun noteEdge(night: Boolean) = PaperMaterialSource.resolve(night).noteEdge
    fun noteHighlight(night: Boolean) = PaperMaterialSource.resolve(night).noteHighlight
    fun tape(night: Boolean) = PaperMaterialSource.resolve(night).tape
    fun inset(night: Boolean) = PaperMaterialSource.resolve(night).inset
    fun folderTabIdle(night: Boolean) = PaperMaterialSource.resolve(night).folderTabIdle
    fun ink(night: Boolean) = PaperMaterialSource.resolve(night).ink
    fun inkMuted(night: Boolean) = PaperMaterialSource.resolve(night).inkMuted
    fun rule(night: Boolean) = PaperMaterialSource.resolve(night).rule
    fun ruleStrong(night: Boolean) = PaperMaterialSource.resolve(night).ruleStrong
    fun margin(night: Boolean) = PaperMaterialSource.resolve(night).vermilion
    fun vermilion(night: Boolean) = PaperMaterialSource.resolve(night).vermilion
    fun folio(night: Boolean) = PaperMaterialSource.resolve(night).folio
    fun warn(night: Boolean) = PaperMaterialSource.resolve(night).warn
    fun pine(night: Boolean) = PaperMaterialSource.resolve(night).pine
    fun blue(night: Boolean) = PaperMaterialSource.resolve(night).blue
    fun onSeal(night: Boolean) = PaperMaterialSource.resolve(night).onSeal
    fun shadowInk(night: Boolean) = PaperMaterialSource.resolve(night).shadowInk
    fun shadow(night: Boolean) = PaperMaterialSource.resolve(night).shadow
    fun cutLight(night: Boolean) = PaperMaterialSource.resolve(night).cutLight
    fun inlineCodeBg(night: Boolean) = inset(night)
    fun inlineCodeInk(night: Boolean) = ink(night)
    fun cap(night: Boolean) = if (night) 4 else 5

    fun stamp(palette: String, night: Boolean): Color = PaperMaterialSource.resolve(night).stamp(palette)

    fun platformInk(agent: String, night: Boolean): Color =
        PaperMaterialSource.resolve(night).platforms.forPlatform(agent)
}

internal const val PAPER_FIBER_SHADER = """
uniform float2 uSize;
uniform float uDensity;
uniform float uStock;
uniform float uCap;
uniform float3 uBase8;

float hash2(float2 p) {
    float3 q = fract(float3(p.x, p.y, p.x) * float3(.1031, .1030, .0973));
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}
float field(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    f = f*f*(3.0-2.0*f);
    return 2.0 * mix(mix(hash2(i), hash2(i+float2(1,0)), f.x),
                     mix(hash2(i+float2(0,1)), hash2(i+float2(1,1)), f.x), f.y)-1.0;
}
float2 axes(float2 p, float2 along) {
    return float2(dot(p,along), dot(p,float2(-along.y,along.x)));
}
half4 main(float2 xy) {
    float d = max(uDensity, 0.5);
    float2 p = xy / d;
    float warp = field(p / 24.0 + float2(17,3));
    float2 a = axes(p,float2(.9563,.2924)) + float2(0,1.7*warp);
    float2 b = axes(p,float2(.8988,-.4384)) + float2(0,-warp);
    float longF  = field(a / float2(10.0,max(.85,1.35/d)));
    float shortF = field(b / float2(3.8,max(.65,1.35/d)) + float2(7,31));
    float pulp = field(p / 1.6 + float2(3,19));
    float2 uv = clamp(xy/max(uSize,float2(1)),0.0,1.0);
    float sheen = 1.0-2.0*dot(uv,float2(.62,.38));
    float relief = .27*longF + .17*shortF + .30*pulp + .26*sheen;
    float2 px = floor(xy);
    float dith = .5*(hash2(px)-hash2(px+float2(59,23)));
    float delta = uStock*clamp((uCap-.5)*relief+dith,-uCap,uCap);
    float3 s = clamp((uBase8+float3(delta))/255.0,0.0,1.0);
    // All proposed paper stock channels exceed the sRGB linear toe, even at -5.
    float3 linear = pow((s+.055)/1.055,float3(2.4));
    return half4(fromLinearSrgb(linear),1);
}
"""

/** Seamless fields use independent periods, measured at two texels per dp. */
private class FiberField(val period: Int, angle: Double, seed: Int) {
    private val samples = ByteArray(period * period)

    init {
        val noise = ByteArray(samples.size).also { kotlin.random.Random(seed).nextBytes(it) }
        val radians = angle * PI / 180.0
        val radius = if (angle > 0) 10 else 4
        val offsets = (-radius..radius).map { t ->
            (t * cos(radians)).roundToInt() to (t * sin(radians)).roundToInt()
        }
        val pulpPeriod = (period / 3.2f).roundToInt()
        val pulp = ByteArray(pulpPeriod * pulpPeriod).also { kotlin.random.Random(seed + 1).nextBytes(it) }
        fun pulpAt(x: Int, y: Int): Float {
            val u = x.toFloat() * pulpPeriod / period
            val v = y.toFloat() * pulpPeriod / period
            val x0 = u.toInt()
            val y0 = v.toInt()
            val x1 = (x0 + 1) % pulpPeriod
            val y1 = (y0 + 1) % pulpPeriod
            val f = u - x0
            val g = v - y0
            return (1 - g) * ((1 - f) * pulp[y0 * pulpPeriod + x0] + f * pulp[y0 * pulpPeriod + x1]) +
                g * ((1 - f) * pulp[y1 * pulpPeriod + x0] + f * pulp[y1 * pulpPeriod + x1])
        }
        for (y in 0 until period) for (x in 0 until period) {
            var sum = 0
            for ((dx, dy) in offsets) {
                val row = (y + dy + period) % period
                sum += noise[row * period + (x + dx + period) % period]
            }
            val fiber = (sum * 3 / offsets.size).coerceIn(-127, 127)
            val value = if (angle > 0) fiber else ((.17f * fiber + .30f * pulpAt(x, y)) / .47f).roundToInt()
            samples[y * period + x] = value.coerceIn(-127, 127).toByte()
        }
    }

    fun sample(x: Float, y: Float): Float {
        val ix = x.toInt()
        val iy = y.toInt()
        val x0 = ix % period
        val x1 = (x0 + 1) % period
        val row0 = (iy % period) * period
        val row1 = ((iy + 1) % period) * period
        val fx = x - ix
        val fy = y - iy
        val a = samples[row0 + x0] * (1 - fx) + samples[row0 + x1] * fx
        val b = samples[row1 + x0] * (1 - fx) + samples[row1 + x1] * fx
        return (a + (b - a) * fy) / 127f
    }
}

internal object PaperTextureCache {
    private val longField by lazy { FiberField(251, 17.0, 719) }
    private val shortField by lazy { FiberField(379, -26.0, 2311) }
    private data class Stocks(val card: ShaderBrush, val page: ShaderBrush)
    private data class PageKey(val size: IntSize, val density: Float, val night: Boolean)

    private val stocks = mutableStateMapOf<Boolean, Stocks>()
    private val stockLock = Mutex()
    private val pageLock = Mutex()
    private val pages = object : LruCache<PageKey, androidx.compose.ui.graphics.ImageBitmap>(12_000_000) {
        override fun sizeOf(key: PageKey, value: androidx.compose.ui.graphics.ImageBitmap): Int =
            value.width * value.height * 4
    }

    fun overlayBrush(night: Boolean) = stocks[night]?.card
    fun baseBrush(night: Boolean) = stocks[night]?.page

    suspend fun prepare(night: Boolean) {
        if (stocks[night] != null) return
        stockLock.withLock {
            if (stocks[night] != null) return
            // The page and several material surfaces can request the same stock on first composition.
            val ready = withContext(Dispatchers.Default) { buildStocks(night) }
            if (ready != null) stocks[night] = ready
        }
    }

    private fun buildStocks(night: Boolean): Stocks? =
        runCatching {
            val base = JournalPaper.page(night)
            val cap = JournalPaper.cap(night)
            val period = longField.period
            fun tile(overlay: Boolean): ShaderBrush {
                val px = IntArray(period * period) { i ->
                    val f = longField.sample((i % period).toFloat(), (i / period).toFloat())
                    if (overlay) {
                        // Transparent micrograin. At full strength the channel shift is <= cap.
                        val alpha = (kotlin.math.abs(f) * cap).roundToInt()
                        (alpha shl 24) or (if (f > 0) 0xffffff else 0)
                    } else shiftedPaper(base, (f * cap * .27f).roundToInt())
                }
                val bitmap = Bitmap.createBitmap(px, period, period, Bitmap.Config.ARGB_8888)
                return ShaderBrush(ImageShader(bitmap.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
            }
            Stocks(tile(true), tile(false))
        }.getOrNull()

    suspend fun pageImage(size: IntSize, density: Float, night: Boolean): androidx.compose.ui.graphics.ImageBitmap? {
        val key = PageKey(size, density, night)
        pages.get(key)?.let { return it }
        return withContext(Dispatchers.Default) {
            pageLock.withLock {
                pages.get(key) ?: rasterizePage(size, density, night)?.also { pages.put(key, it) }
            }
        }
    }

    private suspend fun rasterizePage(size: IntSize, density: Float, night: Boolean): androidx.compose.ui.graphics.ImageBitmap? =
        runCatching {
            val scale = kotlin.math.sqrt(1_500_000.0 / (size.width.toDouble() * size.height)).coerceAtMost(1.0)
            val width = (size.width * scale).toInt().coerceAtLeast(1)
            val height = (size.height * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val row = IntArray(width)
            val step = (2 / (scale * density)).toFloat()
            val cap = JournalPaper.cap(night)
            val colors = IntArray(2 * cap + 1) { shiftedPaper(JournalPaper.page(night), it - cap) }
            for (y in 0 until height) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                for (x in row.indices) {
                    val light = 1f - 2f * (.62f * x / width + .38f * y / height)
                    val relief = .27f * longField.sample(x * step, y * step) +
                        .47f * shortField.sample(x * step, y * step) + .26f * light
                    row[x] = colors[cap + (cap * relief).roundToInt().coerceIn(-cap, cap)]
                }
                bitmap.setPixels(row, 0, width, 0, y, width, 1)
            }
            bitmap.asImageBitmap()
        }.getOrNull()

    private fun shiftedPaper(base: Color, delta: Int): Int {
        fun channel(c: Float) = ((255 * c).roundToInt() + delta).coerceIn(0, 255)
        return (255 shl 24) or (channel(base.red) shl 16) or (channel(base.green) shl 8) or channel(base.blue)
    }
}

@RequiresApi(33)
private object PaperApi33 {
    fun compile(night: Boolean): ((Size, Float) -> Brush?)? = runCatching {
        val shader = android.graphics.RuntimeShader(PAPER_FIBER_SHADER)
        val stock = JournalPaper.page(night)
        shader.setFloatUniform("uBase8", stock.red * 255, stock.green * 255, stock.blue * 255)
        shader.setFloatUniform("uCap", JournalPaper.cap(night).toFloat())
        shader.setFloatUniform("uStock", 1f)
        val bind: (Size, Float) -> Brush? = { size, density ->
            runCatching {
                shader.setFloatUniform("uSize", size.width, size.height)
                shader.setFloatUniform("uDensity", density)
                ShaderBrush(shader)
            }.getOrNull()
        }
        bind
    }.getOrNull()
}

@Composable
internal fun JournalBackdrop(night: Boolean, modifier: Modifier = Modifier) {
    if (PocketPackNativeCanvas(modifier)) return
    val view = LocalView.current
    val accelerated = Build.VERSION.SDK_INT >= 33 && runCatching { view.isHardwareAccelerated }.getOrDefault(false)
    val density = LocalDensity.current.density
    key(night, density, accelerated) {
        var viewport by remember { mutableStateOf(IntSize.Zero) }
        var bind by remember { mutableStateOf<((Size, Float) -> Brush?)?>(null) }
        var useFallback by remember { mutableStateOf(!accelerated) }
        var fallback by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
        LaunchedEffect(Unit) {
            if (accelerated && Build.VERSION.SDK_INT >= 33) {
                bind = withContext(Dispatchers.Default) { PaperApi33.compile(night) }
                useFallback = bind == null
            }
            PaperTextureCache.prepare(night)
        }
        LaunchedEffect(useFallback, viewport) {
            if (useFallback && viewport.width > 0 && viewport.height > 0) {
                kotlinx.coroutines.delay(100)
                fallback = PaperTextureCache.pageImage(viewport, density, night)
            }
        }
        Box(modifier.fillMaxSize().onSizeChanged { viewport = it }.drawWithCache {
            val brush = bind?.invoke(size, density)
            val page = JournalPaper.page(night)
            onDrawBehind {
                val hardware = brush != null && runCatching { drawContext.canvas.nativeCanvas.isHardwareAccelerated }.getOrDefault(false)
                val image = fallback
                when {
                    hardware -> drawRect(brush)
                    image != null -> drawImage(image, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
                    else -> drawRect(page)
                }
            }
        })
    }
}

internal fun Modifier.journalPaperGrain(night: Boolean, stock: Float = .45f): Modifier = drawWithContent {
    PaperTextureCache.overlayBrush(night)?.let { drawRect(it, alpha = stock) }
    drawContent()
}

internal fun Modifier.journalImpression(night: Boolean): Modifier = drawBehind {
    val edge = Size(size.width, 1f)
    drawRect(JournalPaper.shadowInk(night).copy(alpha = if (night) .45f else .14f), size = edge)
    drawRect(JournalPaper.cutLight(night).copy(alpha = if (night) .08f else .30f), Offset(0f, size.height - 1f), edge)
}

internal fun Modifier.journalCard(
    night: Boolean,
    cornerRadius: Dp = 6.dp,
    note: Boolean = false,
    accentEdge: Color? = null,
    stackedShadow: Boolean = true,
    customShape: Shape? = null,
): Modifier = journalCard(night, cornerRadius, note, accentEdge, stackedShadow, customShape, Color.Unspecified)

internal fun Modifier.journalCard(
    night: Boolean,
    cornerRadius: Dp = 6.dp,
    note: Boolean = false,
    accentEdge: Color? = null,
    stackedShadow: Boolean = true,
    customShape: Shape? = null,
    faceColor: Color,
): Modifier {
    val shape = customShape ?: RoundedCornerShape(cornerRadius)
    val bg = when {
        faceColor != Color.Unspecified -> faceColor
        note -> JournalPaper.note(night)
        else -> JournalPaper.card(night)
    }
    val face = drawBehind {
        if (stackedShadow) {
            if (customShape != null) {
                translate(top = 1.dp.toPx()) {
                    drawOutline(shape.createOutline(size, layoutDirection, this), JournalPaper.shadow(night))
                }
            } else {
                drawRoundRect(
                    JournalPaper.shadow(night),
                    Offset(0f, 1.dp.toPx()),
                    size,
                    CornerRadius(cornerRadius.toPx()),
                )
            }
        }
    }.clip(shape).background(bg).journalPaperGrain(night, if (note) .55f else .45f)
    val cut = if (note) face.journalImpression(night) else face.drawBehind {
        drawRect(JournalPaper.cutLight(night), size = Size(size.width, .5.dp.toPx().coerceAtLeast(1f)))
    }
    return if (accentEdge != null) cut.border(1.dp, accentEdge, shape) else cut
}

internal fun Modifier.journalSheet(night: Boolean, note: Boolean = false) = journalCard(night, note = note)

internal fun Modifier.journalStickyNote(night: Boolean, accent: Color, highlighted: Boolean = false): Modifier =
    journalCard(night, cornerRadius = 4.dp, note = true, accentEdge = accent.takeIf { highlighted })

@Composable
internal fun JournalEditorialRule(night: Boolean, modifier: Modifier = Modifier) {
    val pixel = with(LocalDensity.current) { 1.toDp() }
    Column(modifier.fillMaxWidth()) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(JournalPaper.ruleStrong(night)))
        Spacer(Modifier.height(2.dp))
        Spacer(Modifier.fillMaxWidth().height(pixel).background(JournalPaper.rule(night)))
    }
}

internal data class JournalEdgeLevels(val top: Int = 0, val bottom: Int = 0)

internal fun journalEdgeLevels(
    ready: Boolean, forward: Boolean, backward: Boolean,
    historyDistancePx: Int, latestDistancePx: Int, rampPx: Float
): JournalEdgeLevels {
    if (!ready || rampPx <= 0f) return JournalEdgeLevels()
    fun level(scrollable: Boolean, distance: Int): Int {
        if (!scrollable) return 0
        val p = (distance / rampPx).coerceIn(0f, 1f)
        return (16 * p * p * (3 - 2 * p)).roundToInt()
    }
    return JournalEdgeLevels(level(forward, historyDistancePx), level(backward, latestDistancePx))
}

/** Both bands extend into the list, with the contact line nearest the stock. */
internal fun Modifier.journalFolio(night: Boolean, topBar: Boolean, level: () -> Int): Modifier =
    background(JournalPaper.folio(night)).drawBehind {
        val weight = level().coerceIn(0, 16) / 16f
        if (weight > 0f) {
            val width = 2.5.dp.toPx() * weight
            val contact = width.coerceAtMost(1f)
            fun band(start: Float, end: Float, alpha: Float) {
                if (end <= start) return
                val y = if (topBar) size.height + start else -end
                drawRect(JournalPaper.shadowInk(night).copy(alpha = alpha * weight),
                    Offset(0f, y), Size(size.width, end - start))
            }
            band(0f, contact, if (night) .52f else .12f)
            band(contact, width, if (night) .24f else .06f)
        }
    }

internal fun Modifier.journalInset(night: Boolean, quote: Boolean = false): Modifier {
    val stock = background(JournalPaper.inset(night)).journalImpression(night)
    return if (quote) stock.drawBehind {
        drawRect(JournalPaper.margin(night), size = Size(2.dp.toPx(), size.height))
    } else stock
}

/**
 * Tactile rectangular stationery stamp chip (filters, toggles, tabs).
 */
internal fun Modifier.journalStamp(
    night: Boolean,
    tint: Color,
    selected: Boolean,
    cornerRadius: Dp = 5.dp
): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    val bg = if (selected) tint.copy(alpha = if (night) 0.09f else 0.055f) else JournalPaper.card(night)
    val edge = if (selected) tint else JournalPaper.rule(night)
    return background(bg, shape).border(if (selected) 1.3.dp else 0.9.dp, edge, shape)
}

/**
 * Crisp ink-framed square tool button for Paper Journal headers.
 */
internal fun Modifier.journalIconButton(night: Boolean, cornerRadius: Dp = 6.dp): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    return background(JournalPaper.card(night), shape)
        .border(1.dp, JournalPaper.rule(night), shape)
}

internal fun Modifier.journalEntry(night: Boolean, user: Boolean, highlighted: Boolean): Modifier =
    if (user) {
        journalStickyNote(night = night, accent = JournalPaper.margin(night), highlighted = highlighted)
    } else if (highlighted) {
        drawBehind {
            drawRect(JournalPaper.note(night).copy(alpha = 0.45f))
            val stroke = 3.dp.toPx()
            drawLine(JournalPaper.margin(night), Offset(stroke / 2, 0f), Offset(stroke / 2, size.height), stroke)
        }
    } else {
        this
    }

internal fun journalDay(timestampMs: Long): java.time.LocalDate? =
    timestampMs.takeIf { it > 0 }?.let {
        java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    }

internal fun PocketModels.TurnNode.canViewProcess() =
    role == "assistant" && status == "final" && id.isNotBlank() && !id.startsWith("delivery-")
