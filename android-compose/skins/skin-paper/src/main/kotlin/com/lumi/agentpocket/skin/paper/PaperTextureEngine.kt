package com.lumi.agentpocket.skin.paper

import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private fun paperFiberCap(night: Boolean): Int = if (night) 4 else 5

public const val PAPER_FIBER_SHADER: String = """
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

public object PaperTextureCache {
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
            val base = PaperMaterialSource.resolve(night).page
            val cap = paperFiberCap(night)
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
            val cap = paperFiberCap(night)
            val pageColor = PaperMaterialSource.resolve(night).page
            val colors = IntArray(2 * cap + 1) { shiftedPaper(pageColor, it - cap) }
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
        val stock = PaperMaterialSource.resolve(night).page
        shader.setFloatUniform("uBase8", stock.red * 255, stock.green * 255, stock.blue * 255)
        shader.setFloatUniform("uCap", paperFiberCap(night).toFloat())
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
public fun JournalBackdrop(night: Boolean, modifier: Modifier = Modifier) {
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
            val page = PaperMaterialSource.resolve(night).page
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
