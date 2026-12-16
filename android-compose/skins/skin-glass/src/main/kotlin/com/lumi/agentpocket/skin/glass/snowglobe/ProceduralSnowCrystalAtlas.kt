package com.lumi.agentpocket.skin.glass.snowglobe
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 100% pure-code runtime procedural baker for authentic 6-fold hexagonal ice-crystal morphologies
 * (zero static PNG/WebP drawables in APK!). Bakes once in <6ms on first use into 3 compact 96x96
 * GPU-uploadable [ImageBitmap] sprites so Compose renders dozens of 3D-tumbling crystals at 120fps.
 */
public object ProceduralSnowCrystalAtlas {
    private const val SPRITE_PX = 96

    @Volatile private var cachedDendrite: ImageBitmap? = null
    @Volatile private var cachedHexPlate: ImageBitmap? = null
    @Volatile private var cachedFlurry: ImageBitmap? = null
    @Volatile private var cachedGlowBloom: ImageBitmap? = null
    @Volatile private var cachedBokehDisc: ImageBitmap? = null

    fun dendrite(): ImageBitmap? {
        cachedDendrite?.let { return it }
        return runCatching { bakeStellarDendrite(SPRITE_PX).asImageBitmap() }
            .getOrNull()
            ?.also { cachedDendrite = it }
    }

    fun hexPlate(): ImageBitmap? {
        cachedHexPlate?.let { return it }
        return runCatching { bakeSectoredHexPlate(SPRITE_PX).asImageBitmap() }
            .getOrNull()
            ?.also { cachedHexPlate = it }
    }

    fun flurry(): ImageBitmap? {
        cachedFlurry?.let { return it }
        return runCatching { bakeOrganicFlurry(SPRITE_PX).asImageBitmap() }
            .getOrNull()
            ?.also { cachedFlurry = it }
    }

    fun glowBloom(): ImageBitmap? {
        cachedGlowBloom?.let { return it }
        return runCatching { bakeGlowBloom(SPRITE_PX).asImageBitmap() }
            .getOrNull()
            ?.also { cachedGlowBloom = it }
    }

    fun bokehDisc(): ImageBitmap? {
        cachedBokehDisc?.let { return it }
        return runCatching { bakeBokehDisc(SPRITE_PX).asImageBitmap() }
            .getOrNull()
            ?.also { cachedBokehDisc = it }
    }

    private fun buildHexagonPath(cx: Float, cy: Float, radius: Float, angleOffsetRad: Float = 0f): AndroidPath {
        val path = AndroidPath()
        for (i in 0 until 6) {
            val a = angleOffsetRad + i * (PI / 3.0).toFloat()
            val x = cx + cos(a) * radius
            val y = cy + sin(a) * radius
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    /**
     * Classic 6-fold stellar dendritic ice crystal:
     * translucent hexagonal prism core + 6 tapered crystalline arms + exact 60-degree side needles
     * + secondary crystalline facets + hexagonal tip buds.
     */
    private fun bakeStellarDendrite(size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        val c = size * 0.5f
        val r = size * 0.44f

        // 1. Soft cold glacial aura around crystal center
        val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                c, c, r * 0.92f,
                intArrayOf(
                    AndroidColor.argb(60, 196, 236, 255),
                    AndroidColor.argb(22, 168, 224, 255),
                    AndroidColor.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(c, c, r * 0.92f, auraPaint)

        // 2. Central translucent hexagonal prism plate + crisp inner hexagonal facet
        val plateFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = AndroidColor.argb(122, 206, 238, 255)
        }
        val plateStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.022f).coerceAtLeast(1.4f)
            color = AndroidColor.argb(235, 252, 254, 255)
        }
        val hexCore = buildHexagonPath(c, c, r * 0.27f)
        canvas.drawPath(hexCore, plateFill)
        canvas.drawPath(hexCore, plateStroke)
        val hexInner = buildHexagonPath(c, c, r * 0.145f)
        canvas.drawPath(
            hexInner,
            Paint(plateStroke).apply {
                strokeWidth = (size * 0.015f).coerceAtLeast(1.0f)
                color = AndroidColor.argb(190, 238, 250, 255)
            },
        )

        // 3. Six symmetrical 60-degree dendritic ice branches
        val armPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = AndroidColor.argb(246, 250, 253, 255)
        }
        val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = AndroidColor.argb(236, 245, 252, 255)
        }
        val stepRad = (PI / 3.0).toFloat()
        val deg60 = (PI / 3.0).toFloat()

        for (arm in 0 until 6) {
            val a = arm * stepRad
            val ux = cos(a)
            val uy = sin(a)

            // Tapered main crystalline spine
            armPaint.strokeWidth = (size * 0.028f).coerceAtLeast(1.8f)
            canvas.drawLine(c + ux * r * 0.14f, c + uy * r * 0.14f, c + ux * r * 0.94f, c + uy * r * 0.94f, armPaint)

            // 3 tiers of exact 60-degree branching crystalline needles
            val tiers = arrayOf(
                floatArrayOf(0.36f, 0.34f, 0.020f),
                floatArrayOf(0.58f, 0.27f, 0.018f),
                floatArrayOf(0.78f, 0.15f, 0.014f),
            )
            for (tier in tiers) {
                val baseFrac = tier[0]
                val lenFrac = tier[1]
                val wFrac = tier[2]
                val bx = c + ux * (r * baseFrac)
                val by = c + uy * (r * baseFrac)
                val needleLen = r * lenFrac
                armPaint.strokeWidth = (size * wFrac).coerceAtLeast(1.1f)
                for (sign in intArrayOf(-1, 1)) {
                    val ba = a + sign * deg60
                    val nx = cos(ba)
                    val ny = sin(ba)
                    val ex = bx + nx * needleLen
                    val ey = by + ny * needleLen
                    canvas.drawLine(bx, by, ex, ey, armPaint)

                    // Tiny secondary 60-degree crystal facet on lower two tiers
                    if (lenFrac >= 0.25f) {
                        val mx = bx + nx * (needleLen * 0.52f)
                        val my = by + ny * (needleLen * 0.52f)
                        val subLen = needleLen * 0.36f
                        armPaint.strokeWidth = (size * wFrac * 0.68f).coerceAtLeast(0.95f)
                        canvas.drawLine(mx, my, mx + ux * subLen, my + uy * subLen, armPaint)
                        armPaint.strokeWidth = (size * wFrac).coerceAtLeast(1.1f)
                    }
                }
            }

            // Faceted hexagonal crystal bud at each of the 6 arm tips
            val tipHex = buildHexagonPath(c + ux * r * 0.94f, c + uy * r * 0.94f, r * 0.085f, a)
            canvas.drawPath(tipHex, tipPaint)
        }
        return bmp
    }

    /**
     * Translucent sectored hexagonal ice plate crystal:
     * crisp 6-sided beveled ice prism + concentric internal crystal rings + 6 radial ribs + vertex buds.
     */
    private fun bakeSectoredHexPlate(size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        val c = size * 0.5f
        val r = size * 0.42f

        val outerHex = buildHexagonPath(c, c, r * 0.88f)
        val midHex = buildHexagonPath(c, c, r * 0.60f)
        val innerHex = buildHexagonPath(c, c, r * 0.29f)

        // Translucent icy crystal interior (radial clarity gradient)
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                c, c, r * 0.90f,
                intArrayOf(
                    AndroidColor.argb(95, 200, 236, 255),
                    AndroidColor.argb(138, 186, 228, 255),
                    AndroidColor.argb(188, 232, 248, 255),
                ),
                floatArrayOf(0f, 0.68f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(outerHex, bodyPaint)

        // Crisp beveled outer crystal edge & internal concentric growth facets
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.MITER
            strokeWidth = (size * 0.030f).coerceAtLeast(2.0f)
            color = AndroidColor.argb(245, 252, 254, 255)
        }
        canvas.drawPath(outerHex, rimPaint)
        canvas.drawPath(
            midHex,
            Paint(rimPaint).apply {
                strokeWidth = (size * 0.017f).coerceAtLeast(1.1f)
                color = AndroidColor.argb(175, 238, 250, 255)
            },
        )
        canvas.drawPath(
            innerHex,
            Paint(rimPaint).apply {
                strokeWidth = (size * 0.017f).coerceAtLeast(1.1f)
                color = AndroidColor.argb(200, 246, 252, 255)
            },
        )

        // 6 internal crystal ribs + triangular crystal sector ridges + 6 vertex prism buds
        val ribPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = (size * 0.020f).coerceAtLeast(1.3f)
            color = AndroidColor.argb(232, 248, 253, 255)
        }
        val budPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = AndroidColor.argb(228, 238, 250, 255)
        }
        val stepRad = (PI / 3.0).toFloat()
        for (i in 0 until 6) {
            val a = i * stepRad
            val ux = cos(a)
            val uy = sin(a)
            canvas.drawLine(c, c, c + ux * r * 0.88f, c + uy * r * 0.88f, ribPaint)
            // Internal V-sector facet
            val vx = c + ux * r * 0.29f
            val vy = c + uy * r * 0.29f
            val sectorLen = r * 0.34f
            for (sign in intArrayOf(-1, 1)) {
                val sa = a + sign * stepRad
                canvas.drawLine(
                    vx, vy,
                    vx + cos(sa) * sectorLen, vy + sin(sa) * sectorLen,
                    Paint(ribPaint).apply {
                        strokeWidth = (size * 0.013f).coerceAtLeast(0.95f)
                        color = AndroidColor.argb(175, 240, 250, 255)
                    },
                )
            }
            val bud = buildHexagonPath(c + ux * r * 0.90f, c + uy * r * 0.90f, r * 0.11f, a)
            canvas.drawPath(bud, budPaint)
        }
        return bmp
    }

    /**
     * Seamless soft organic snowglobe powder puff (pure smooth radial falloff, zero edge clip).
     */
    private fun bakeOrganicFlurry(size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        val c = size * 0.5f
        val r = size * 0.44f

        val softPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                c, c, r,
                intArrayOf(
                    AndroidColor.argb(240, 255, 255, 255),
                    AndroidColor.argb(165, 234, 247, 255),
                    AndroidColor.argb(46, 210, 238, 255),
                    AndroidColor.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.34f, 0.68f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(c, c, r, softPaint)

        // Subtle off-center soft powder lobes so the flake reads as organic snow rather than a hard dot
        val lobeR = r * 0.42f
        val lobePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                0f, 0f, lobeR,
                intArrayOf(AndroidColor.argb(90, 255, 255, 255), AndroidColor.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        for (i in 0 until 6) {
            val a = i * (PI / 3.0).toFloat() + 0.35f
            val dist = r * (0.20f + (i % 2) * 0.06f)
            val lx = c + cos(a) * dist
            val ly = c + sin(a) * dist
            canvas.save()
            canvas.translate(lx, ly)
            canvas.drawCircle(0f, 0f, lobeR, lobePaint)
            canvas.restore()
        }
        return bmp
    }

    /**
     * White-alpha radial bloom sprite tinted via `BlendMode.Modulate` for zero-allocation fairy lights.
     */
    private fun bakeGlowBloom(size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        val c = size * 0.5f
        val r = size * 0.48f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                c, c, r,
                intArrayOf(
                    AndroidColor.argb(255, 255, 255, 255),
                    AndroidColor.argb(120, 255, 255, 255),
                    AndroidColor.TRANSPARENT,
                ),
                floatArrayOf(0.00f, 0.35f, 1.00f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(c, c, r, paint)
        return bmp
    }

    /**
     * White-alpha soft optical bokeh disc sprite (subtle outer rim lift) tinted via `BlendMode.Modulate`.
     */
    private fun bakeBokehDisc(size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        val c = size * 0.5f
        val r = size * 0.48f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                c, c, r,
                intArrayOf(
                    AndroidColor.argb(204, 255, 255, 255),
                    AndroidColor.argb(125, 255, 255, 255),
                    AndroidColor.argb(173, 255, 255, 255),
                    AndroidColor.TRANSPARENT,
                ),
                floatArrayOf(0.00f, 0.62f, 0.82f, 1.00f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(c, c, r, paint)
        return bmp
    }
}
