package com.lumi.agentpocket.skin.glass.backdrop
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.lumi.agentpocket.skin.glass.GlassLiveOverrides
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import kotlin.math.roundToInt

/**
 * Authoritative AGSL organic silk-fold mesh palette specification for all 4 Liquid Glass themes.
 */
public fun buildDreamAgslSpec(
    palette: String,
    nightMode: Boolean,
    nightGlowScale: Float = 1.0f
): SilkMeshPaletteSpec {
    if (nightMode) {
        val recipe = GlassMaterialSource.resolve(night = true, palette = palette)
        return SilkMeshPaletteSpec(
            key = "night",
            nightMode = true,
            baseColor = recipe.backdropBaseTop,
            anchorPrimary = recipe.backdropOrbPrimary,
            anchorSecondary = recipe.backdropOrbSecondary,
            anchorWarmAccent = recipe.backdropOrbWarm,
            anchorDeepAccent = recipe.backdropOrbDeep,
            silkSheenColor = recipe.backdropSheen,
            glowScale = nightGlowScale.coerceIn(0.25f, 2.0f)
        )
    }
    return when (palette) {
        "sky" -> SilkMeshPaletteSpec(
            key = "sky",
            nightMode = false,
            baseColor = Color(0xFFCCE1FD),         // Rich Alpine Glacier Silk (WCAG AA safe)
            anchorPrimary = Color(0xFF72AEFF),     // Luminous Cerulean Ribbon
            anchorSecondary = Color(0xFF66DEF3),   // Luminous Glacier Aqua
            anchorWarmAccent = Color(0xFFFFBC9D),  // Warm Dawn Peach Highlight
            anchorDeepAccent = Color(0xFFA09AF9),  // Clear Periwinkle Iris
            silkSheenColor = Color(0xFFF4F8FF)     // Crisp Pearl Skylight
        )
        "cream" -> SilkMeshPaletteSpec(
            key = "cream",
            nightMode = false,
            baseColor = Color(0xFFF4D8BE),         // Rich Porcelain Apricot Silk (WCAG AA safe)
            anchorPrimary = Color(0xFFF89F56),     // Sunlit Amber Apricot
            anchorSecondary = Color(0xFFF492A2),   // Clear Rose Blush
            anchorWarmAccent = Color(0xFFFCCC62),  // Warm Honey Sunlight
            anchorDeepAccent = Color(0xFFE8A480),  // Sculpted Terracotta Sand
            silkSheenColor = Color(0xFFFFF8EE)     // Ivory Pearl Sheen
        )
        "snowglobe" -> SilkMeshPaletteSpec(
            key = "snowglobe",
            nightMode = false,
            baseColor = Color(0xFFC5E1F7),
            anchorPrimary = Color(0xFF76BCEF),
            anchorSecondary = Color(0xFF7CD3D4),
            anchorWarmAccent = Color(0xFFF7CBB0),
            anchorDeepAccent = Color(0xFFE3A1AD),
            silkSheenColor = Color(0xFFF6FBFF)
        )
        else -> SilkMeshPaletteSpec(
            key = "mint",
            nightMode = false,
            baseColor = Color(0xFFADE7D5),         // Rich Morning Jade Silk (WCAG AA safe)
            anchorPrimary = Color(0xFF38C496),     // Vivid Glacial Emerald
            anchorSecondary = Color(0xFF3CC7DC),   // Clear Lagoon Aqua
            anchorWarmAccent = Color(0xFF8FEEC4),  // Crisp Spring Celadon
            anchorDeepAccent = Color(0xFF62B4DE),  // Deep Sky Lagoon
            silkSheenColor = Color(0xFFEEFCF6)     // Morning Dew Pearl
        )
    }
}

/**
 * Authoritative static Backdrop Light Rig specification for all 4 themes (mint / sky / cream / night).
 * Pairs an oblique top-left key skylight with a restrained lower-right diagonal theme depth glow
 * and upper-right counter-fill so foreground Liquid Glass islands and gems refract rich optical depth.
 */
public fun buildDreamLightRigSpec(
    palette: String,
    nightMode: Boolean,
    nightGlowScale: Float = 1.0f
): BackdropLightRigSpec {
    if (nightMode) {
        val recipe = GlassMaterialSource.resolve(night = true, palette = palette)
        val g = nightGlowScale.coerceIn(0.25f, 2.0f)
        return BackdropLightRigSpec(
            key = "night",
            nightMode = true,
            keyLightColor = recipe.backdropOrbPrimary,
            keyLightCenterX = 0.16f,
            keyLightCenterY = 0.14f,
            keyLightRadiusFraction = 0.62f,
            keyLightIntensity = (0.10f * g).coerceIn(0.04f, 0.14f),
            fillLightColor = recipe.backdropOrbSecondary,
            fillLightCenterX = 0.84f,
            fillLightCenterY = 0.26f,
            fillLightRadiusFraction = 0.50f,
            fillLightIntensity = (0.07f * g).coerceIn(0.03f, 0.11f),
            diagonalAccentColor = recipe.backdropOrbWarm,
            diagonalAccentCenterX = 0.82f,
            diagonalAccentCenterY = 0.82f,
            diagonalAccentRadiusFraction = 0.54f,
            diagonalAccentIntensity = (0.08f * g).coerceIn(0.03f, 0.12f)
        )
    }
    return when (palette) {
        "sky" -> BackdropLightRigSpec(
            key = "sky",
            nightMode = false,
            keyLightColor = Color(0xFFF8FBFF),
            keyLightCenterX = 0.14f,
            keyLightCenterY = 0.12f,
            keyLightRadiusFraction = 0.64f,
            keyLightIntensity = 0.34f,
            fillLightColor = Color(0xFFFFB48A),
            fillLightCenterX = 0.84f,
            fillLightCenterY = 0.30f,
            fillLightRadiusFraction = 0.48f,
            fillLightIntensity = 0.20f,
            diagonalAccentColor = Color(0xFF3B82F6),
            diagonalAccentCenterX = 0.86f,
            diagonalAccentCenterY = 0.84f,
            diagonalAccentRadiusFraction = 0.56f,
            diagonalAccentIntensity = 0.24f
        )
        "cream" -> BackdropLightRigSpec(
            key = "cream",
            nightMode = false,
            keyLightColor = Color(0xFFFFFDF7),
            keyLightCenterX = 0.14f,
            keyLightCenterY = 0.12f,
            keyLightRadiusFraction = 0.64f,
            keyLightIntensity = 0.36f,
            fillLightColor = Color(0xFFFB8DA0),
            fillLightCenterX = 0.84f,
            fillLightCenterY = 0.28f,
            fillLightRadiusFraction = 0.48f,
            fillLightIntensity = 0.18f,
            diagonalAccentColor = Color(0xFFF59E0B),
            diagonalAccentCenterX = 0.86f,
            diagonalAccentCenterY = 0.84f,
            diagonalAccentRadiusFraction = 0.56f,
            diagonalAccentIntensity = 0.24f
        )
        "snowglobe" -> BackdropLightRigSpec(
            key = "snowglobe",
            nightMode = false,
            keyLightColor = Color(0xFFFFFFFF),
            keyLightCenterX = 0.16f,
            keyLightCenterY = 0.12f,
            keyLightRadiusFraction = 0.64f,
            keyLightIntensity = 0.36f,
            fillLightColor = Color(0xFFF7C7A8),
            fillLightCenterX = 0.84f,
            fillLightCenterY = 0.66f,
            fillLightRadiusFraction = 0.50f,
            fillLightIntensity = 0.20f,
            diagonalAccentColor = Color(0xFF60B2EE),
            diagonalAccentCenterX = 0.86f,
            diagonalAccentCenterY = 0.18f,
            diagonalAccentRadiusFraction = 0.52f,
            diagonalAccentIntensity = 0.22f
        )
        else -> BackdropLightRigSpec(
            key = "mint",
            nightMode = false,
            keyLightColor = Color(0xFFF6FFFC),
            keyLightCenterX = 0.14f,
            keyLightCenterY = 0.12f,
            keyLightRadiusFraction = 0.64f,
            keyLightIntensity = 0.34f,
            fillLightColor = Color(0xFF5AD7E8),
            fillLightCenterX = 0.84f,
            fillLightCenterY = 0.28f,
            fillLightRadiusFraction = 0.48f,
            fillLightIntensity = 0.18f,
            diagonalAccentColor = Color(0xFF1EB998),
            diagonalAccentCenterX = 0.86f,
            diagonalAccentCenterY = 0.84f,
            diagonalAccentRadiusFraction = 0.56f,
            diagonalAccentIntensity = 0.24f
        )
    }
}

@Composable
public fun Modifier.dreamyStaticBackdropMaterial(nightMode: Boolean, palette: String): Modifier {
    val liveRev = GlassLiveOverrides.composeRevision
    val fallbackSpec = remember(palette, nightMode, liveRev) {
        buildDreamBackdropSpec(palette = palette, nightMode = nightMode, nightGlowScale = 1.0f)
    }
    val lightRig = remember(palette, nightMode, liveRev) {
        buildDreamLightRigSpec(palette = palette, nightMode = nightMode, nightGlowScale = 1.0f)
    }
    val agslSpec = remember(palette, nightMode, liveRev) {
        buildDreamAgslSpec(palette = palette, nightMode = nightMode, nightGlowScale = 1.0f)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val shader = remember { SilkMeshBackdropShader.createShaderOrNull() }
        if (shader != null) {
            return drawWithCache {
                val activeRev = GlassLiveOverrides.composeRevision
                val brush = if (activeRev.isNotEmpty()) {
                    SilkMeshBackdropShader.buildBrushOrNull(
                        shader = shader,
                        widthPx = size.width,
                        heightPx = size.height,
                        spec = agslSpec
                    )
                } else null
                onDrawBehind {
                    if (brush != null) {
                        drawRect(brush = brush)
                    } else {
                        drawFallbackCanvasBackdrop(fallbackSpec, lightRig)
                    }
                }
            }
        }
    }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val configuration = LocalConfiguration.current
    val preferLandscape = configuration.screenWidthDp >= configuration.screenHeightDp
    var asyncBackdrop by remember(agslSpec, preferLandscape) {
        mutableStateOf(SilkBackdropBitmapCache.get(agslSpec, preferLandscape))
    }
    LaunchedEffect(agslSpec, preferLandscape) {
        if (asyncBackdrop != null) return@LaunchedEffect
        val rendered = withContext(Dispatchers.Default) {
            SilkBackdropBitmapCache.getOrRender(
                agslSpec = agslSpec,
                bucketLandscape = preferLandscape,
                density = density,
                layoutDirection = layoutDirection,
                fallbackSpec = fallbackSpec,
                lightRig = lightRig,
            )
        }
        if (rendered != null) {
            asyncBackdrop = rendered
        }
    }
    return drawWithCache {
        val bucketLandscape = size.width >= size.height
        val cachedBackdrop = SilkBackdropBitmapCache.get(agslSpec, bucketLandscape) ?: asyncBackdrop
        val instantGradient = if (cachedBackdrop == null) {
            Brush.verticalGradient(fallbackSpec.baseGradient)
        } else {
            null
        }
        onDrawBehind {
            if (cachedBackdrop != null) {
                drawImage(
                    image = cachedBackdrop,
                    dstSize = IntSize(
                        size.width.roundToInt().coerceAtLeast(1),
                        size.height.roundToInt().coerceAtLeast(1)
                    )
                )
            } else if (instantGradient != null) {
                drawRect(brush = instantGradient)
            } else {
                drawFallbackCanvasBackdrop(fallbackSpec, lightRig)
            }
        }
    }
}

public const val SILK_BACKDROP_LONG_EDGE_PX: Int = 200
public const val SILK_BACKDROP_SHORT_EDGE_PX: Int = 125

private data class SilkBackdropCacheKey(
    val spec: SilkMeshPaletteSpec,
    val landscape: Boolean,
)

/**
 * Process-wide LRU cache of pre-baked API < 33 silk mesh backdrop bitmaps so switching between
 * Home, Chat, Split panes, and Settings never re-renders pixels or stalls cold startup on UI thread.
 */
public object SilkBackdropBitmapCache {
    private const val MAX_ENTRIES = 8
    private val cache = object : LinkedHashMap<SilkBackdropCacheKey, ImageBitmap>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SilkBackdropCacheKey, ImageBitmap>?): Boolean =
            size > MAX_ENTRIES
    }
    var revision by mutableIntStateOf(0)
        private set

    fun get(spec: SilkMeshPaletteSpec, landscape: Boolean): ImageBitmap? = synchronized(cache) {
        cache[SilkBackdropCacheKey(spec, landscape)]
    }

    fun put(spec: SilkMeshPaletteSpec, landscape: Boolean, bitmap: ImageBitmap) {
        synchronized(cache) {
            cache[SilkBackdropCacheKey(spec, landscape)] = bitmap
        }
        revision++
    }

    fun size(): Int = synchronized(cache) { cache.size }

    fun clear() {
        synchronized(cache) { cache.clear() }
    }

    fun dimensionsFor(landscape: Boolean): Pair<Int, Int> =
        if (landscape) SILK_BACKDROP_LONG_EDGE_PX to SILK_BACKDROP_SHORT_EDGE_PX
        else SILK_BACKDROP_SHORT_EDGE_PX to SILK_BACKDROP_LONG_EDGE_PX

    fun getOrRender(
        agslSpec: SilkMeshPaletteSpec,
        bucketLandscape: Boolean,
        density: androidx.compose.ui.unit.Density,
        layoutDirection: LayoutDirection,
        fallbackSpec: BackdropPaletteSpec,
        lightRig: BackdropLightRigSpec,
    ): ImageBitmap? {
        get(agslSpec, bucketLandscape)?.let { return it }
        val rendered = renderCachedSilkOrFallbackBitmap(
            bucketLandscape = bucketLandscape,
            density = density,
            layoutDirection = layoutDirection,
            agslSpec = agslSpec,
            fallbackSpec = fallbackSpec,
            lightRig = lightRig,
        ) ?: return null
        put(agslSpec, bucketLandscape, rendered)
        return rendered
    }
}

/**
 * Renders the API < 33 static backdrop off-thread using the exact same [SilkMeshBackdropShader] math
 * as Android 13+ AGSL phones (200x125 landscape / 125x200 portrait, TPDF micro-dithered,
 * hardware bilinear upscaled at 0.00ms/frame), falling back to Canvas only if Bitmap fails.
 */
private fun renderCachedSilkOrFallbackBitmap(
    bucketLandscape: Boolean,
    density: androidx.compose.ui.unit.Density,
    layoutDirection: LayoutDirection,
    agslSpec: SilkMeshPaletteSpec,
    fallbackSpec: BackdropPaletteSpec,
    lightRig: BackdropLightRigSpec,
): ImageBitmap? {
    val (bmpW, bmpH) = SilkBackdropBitmapCache.dimensionsFor(bucketLandscape)
    SilkMeshBackdropShader.renderSilkMeshBitmapOrNull(bmpW, bmpH, agslSpec)?.let {
        return it.asImageBitmap()
    }
    return renderCachedFallbackBackdropBitmap(
        size = Size(bmpW.toFloat(), bmpH.toFloat()),
        density = density,
        layoutDirection = layoutDirection,
        spec = fallbackSpec,
        lightRig = lightRig,
    )
}

/**
 * Renders the API < 33 fallback backdrop once into a compact static RGB_565/ARGB_8888 bitmap
 * (downscaled <= 512px on the long edge because smooth atmospheric washes upscale cleanly with
 * bilinear filtering) so HarmonyOS / Android 12 tablets pay ZERO per-frame Path/Brush allocation.
 */
private fun renderCachedFallbackBackdropBitmap(
    size: Size,
    density: androidx.compose.ui.unit.Density,
    layoutDirection: LayoutDirection,
    spec: BackdropPaletteSpec,
    lightRig: BackdropLightRigSpec
): ImageBitmap? {
    val srcW = size.width
    val srcH = size.height
    if (srcW < 2f || srcH < 2f) return null
    val maxEdge = 800f
    val scale = (maxEdge / maxOf(srcW, srcH)).coerceAtMost(1f)
    val bmpW = (srcW * scale).roundToInt().coerceAtLeast(2)
    val bmpH = (srcH * scale).roundToInt().coerceAtLeast(2)
    return runCatching {
        val androidBitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val imageBitmap = androidBitmap.asImageBitmap()
        val canvas = Canvas(imageBitmap)
        val drawScope = CanvasDrawScope()
        drawScope.draw(
            density = density,
            layoutDirection = layoutDirection,
            canvas = canvas,
            size = Size(bmpW.toFloat(), bmpH.toFloat())
        ) {
            drawFallbackCanvasBackdrop(spec, lightRig)
        }
        applyBackdropMicroDither(androidBitmap)
        imageBitmap
    }.getOrNull()
}

/**
 * Applies fast one-shot Interleaved Gradient Noise (IGN) TPDF micro-dithering (±1.25/255) directly
 * onto the cached fallback bitmap so 8-bit dark night gradients on API < 33 tablets render silky
 * smooth with zero visible concentric banding rings (ISS-354).
 */
private fun applyBackdropMicroDither(bitmap: Bitmap) {
    val w = bitmap.width
    val h = bitmap.height
    if (w < 2 || h < 2) return
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    var idx = 0
    for (y in 0 until h) {
        val yTerm = y * 0.00583715f
        for (x in 0 until w) {
            val p = pixels[idx]
            // Fast IGN hash in [0, 1) -> centered TPDF-like step in [-1, +1]
            val f1 = (52.9829189f * (((x * 0.06711056f + yTerm) % 1f + 1f) % 1f)) % 1f
            val f2 = (52.9829189f * ((((x + 17) * 0.06711056f + (y + 31) * 0.00583715f) % 1f + 1f) % 1f)) % 1f
            val delta = ((f1 - f2) * 1.45f).roundToInt()
            if (delta != 0) {
                val a = p ushr 24
                val r = ((p ushr 16) and 0xFF) + delta
                val g = ((p ushr 8) and 0xFF) + delta
                val b = (p and 0xFF) + delta
                pixels[idx] = (a shl 24) or
                    (r.coerceIn(0, 255) shl 16) or
                    (g.coerceIn(0, 255) shl 8) or
                    b.coerceIn(0, 255)
            }
            idx++
        }
    }
    bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
}

private fun DrawScope.drawFallbackCanvasBackdrop(
    spec: BackdropPaletteSpec,
    lightRig: BackdropLightRigSpec
) {
    val w = size.width
    val h = size.height
    val maxDim = maxOf(w, h)
    val aspect = (w / h.coerceAtLeast(1f)).coerceIn(0.45f, 2.2f)
    // On wide tablet screens (aspect > 0.72), soften lobe contrast slightly so large open
    // margins beside chat bubbles stay calm and airy just like the AGSL silk mesh on phones.
    val wideSoften = if (aspect > 0.72f) 0.84f else 1.0f

    // 1. Sculpted diagonal luminous base field
    drawRect(
        brush = Brush.linearGradient(
            colors = spec.baseGradient,
            start = Offset(0f, 0f),
            end = Offset(w, h)
        )
    )

    // 2. Sculpted translucent fluid color lobes
    spec.orbs.forEach { orb ->
        val center = Offset(w * orb.xFraction, h * orb.yFraction)
        val radius = maxDim * orb.radiusFraction
        val baseColor = orb.color.copy(alpha = (orb.color.alpha * wideSoften).coerceIn(0f, 1f))
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    baseColor,
                    baseColor.copy(alpha = baseColor.alpha * 0.36f),
                    Color.Transparent
                ),
                center = center,
                radius = radius
            ),
            center = center,
            radius = radius
        )
    }

    // 2.5 Static Backdrop Light Rig: oblique top-left key skylight + upper-right fill + lower-right depth pool
    val rigLights = listOf(
        Triple(
            Offset(w * lightRig.keyLightCenterX, h * lightRig.keyLightCenterY),
            maxDim * lightRig.keyLightRadiusFraction,
            lightRig.keyLightColor.copy(alpha = lightRig.keyLightIntensity)
        ),
        Triple(
            Offset(w * lightRig.fillLightCenterX, h * lightRig.fillLightCenterY),
            maxDim * lightRig.fillLightRadiusFraction,
            lightRig.fillLightColor.copy(alpha = lightRig.fillLightIntensity * wideSoften)
        ),
        Triple(
            Offset(w * lightRig.diagonalAccentCenterX, h * lightRig.diagonalAccentCenterY),
            maxDim * lightRig.diagonalAccentRadiusFraction,
            lightRig.diagonalAccentColor.copy(alpha = lightRig.diagonalAccentIntensity * wideSoften)
        )
    )
    rigLights.forEach { (center, radius, color) ->
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    color,
                    color.copy(alpha = color.alpha * 0.32f),
                    Color.Transparent
                ),
                center = center,
                radius = radius
            ),
            center = center,
            radius = radius
        )
    }

    // 3. Soft atmospheric silk washes (ISS-330): replaces harsh unblurred 3-stroke Bezier ribbons
    // with broad, zero-hard-edge radial silk sheens aligned with the AGSL silk mesh aesthetic.
    spec.ribbons.forEachIndexed { idx, ribbon ->
        val midX = w * ((ribbon.c1X + ribbon.c2X) * 0.5f)
        val midY = h * ((ribbon.c1Y + ribbon.c2Y) * 0.5f)
        val sheenColor = ribbon.coreColors.getOrNull(ribbon.coreColors.size / 2) ?: Color.White
        val washTint = ribbon.haloColors.getOrNull(ribbon.haloColors.size / 2) ?: Color.Transparent
        val radius = maxDim * (if (idx == 0) 0.58f else 0.52f)
        val tintAlpha = (washTint.alpha * 0.42f * wideSoften).coerceIn(0f, 0.20f)
        val sheenAlpha = (sheenColor.alpha * 0.34f * wideSoften).coerceIn(0f, 0.24f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    sheenColor.copy(alpha = sheenAlpha),
                    washTint.copy(alpha = tintAlpha),
                    Color.Transparent
                ),
                center = Offset(midX, midY),
                radius = radius
            ),
            center = Offset(midX, midY),
            radius = radius
        )
    }
}
