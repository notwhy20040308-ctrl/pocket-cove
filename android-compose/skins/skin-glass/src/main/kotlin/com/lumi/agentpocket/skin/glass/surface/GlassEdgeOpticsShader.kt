package com.lumi.agentpocket.skin.glass.surface

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Pure per-pixel continuous AGSL rounded-box SDF & Beer-Lambert curved-glass shaders (API 33+, ISS-428).
 *
 * Models real physical curved glass optics at every pixel with zero Canvas stroke stairsteps,
 * zero abrupt interior-to-white cliffs, and zero `pow(0, p)` GPU undefined behavior:
 * 1. Continuous C1 Beer-Lambert curved glass-wall absorption (`u^2 * (1.55 - 0.55*u)`) smoothly
 *    deepening along the palette's jewel hue from interior -> outer curved wall.
 * 2. Smooth kink-free SDF normal blended with radial orientation for liquid-smooth 45°/225° light flow.
 * 3. Luminous tinted internal crystal caustic bridging the Beer-Lambert glass wall into the specular rim.
 * 4. Directional 45°/225° Fresnel specular glint (tinted grazing crystal on unlit sides -> crisp white peak).
 * 5. TPDF Interleaved Gradient Noise dithering to eliminate 8-bit gradient banding.
 */
internal object GlassEdgeOpticsShader {

    private const val SHARED_SDF_AGSL = """
float radiusAt(float2 p, float4 radii) {
    if (p.x < 0.0) {
        return (p.y < 0.0) ? radii.x : radii.w;
    } else {
        return (p.y < 0.0) ? radii.y : radii.z;
    }
}

float sdRoundedRect(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - (halfSize - float2(r));
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

float2 gradSdRoundedRect(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - (halfSize - float2(r));
    float2 s = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
    if (q.x > 0.0 || q.y > 0.0) {
        float2 mq = max(q, 0.0);
        float len = length(mq);
        return len > 1e-4 ? s * (mq / len) : float2(0.0, -1.0);
    }
    float gx = smoothstep(-3.0, 3.0, q.x - q.y);
    float2 rawN = s * float2(gx, 1.0 - gx);
    float nLen = length(rawN);
    return nLen > 1e-4 ? rawN / nLen : float2(0.0, -1.0);
}

// Kink-free blended 3D light normal: uses exact corner radius r (zero straight-to-corner pinch)
// smoothly mixed with normalized radial direction so 45/225 specular light flows continuously 360 deg.
float2 blendedGlassNormal(float2 p, float2 halfSize, float r) {
    float2 sdfN = gradSdRoundedRect(p, halfSize, r);
    float2 uPos = p / max(halfSize, float2(1.0));
    float uLen = length(uPos);
    float2 radN = uLen > 1e-4 ? (uPos / uLen) : float2(0.0, -1.0);
    float2 blended = sdfN * 0.62 + radN * 0.38;
    float bLen = length(blended);
    return bLen > 1e-4 ? (blended / bLen) : sdfN;
}

float4 overPremul(float4 dst, float3 srcRgb, float srcA) {
    float a = clamp(srcA, 0.0, 1.0);
    float3 srcP = clamp(srcRgb, 0.0, 1.0) * a;
    return float4(srcP + dst.rgb * (1.0 - a), a + dst.a * (1.0 - a));
}

float ignDither(float2 coord) {
    return fract(52.9829189 * fract(dot(coord, float2(0.06711056, 0.00583715)))) - 0.5;
}
"""

    /**
     * Pass 1 (BEHIND drawContent): optional translucent dome body, soft diagonal skylight,
     * whisper-subtle shaded-arc curved thickness micro-refraction (zero dark trench), and a
     * broad C-infinity silky curved-bevel skylight cushion so the translucent interior rolls
     * smoothly into the curved glass rim without any abrupt flat-to-white cliff.
     */
    internal const val BODY_AND_BEVEL_AGSL: String = """
uniform float2 uSize;
uniform float4 uCornerRadii;
uniform float uBevelPx;
uniform float4 uBodyTop;
uniform float4 uBodyMid;
uniform float4 uBodyBot;
uniform float4 uJewelTint; // rgb = harmonized atmospheric glass-thickness hue, a = shadePeak (<= 0.05)
uniform float4 uRimColor;
uniform float4 uParams;    // x=cushionPeak, y=skylightPeak, z=grazingWrap, w=isNight
""" + SHARED_SDF_AGSL + """
half4 main(float2 coord) {
    float2 halfSize = max(uSize * 0.5, float2(1.0));
    float2 p = coord - halfSize;
    float minHalf = min(halfSize.x, halfSize.y);
    float r = clamp(radiusAt(p, uCornerRadii), 1.0, minHalf);
    float sd = sdRoundedRect(p, halfSize, r);
    if (sd > 0.75) {
        return half4(0.0);
    }
    float depthIn = max(-sd, 0.0);
    float bodyAlpha = uBodyTop.a + uBodyMid.a + uBodyBot.a;
    float maxBevelReach = max(uBevelPx * 3.5, 24.0);
    if (bodyAlpha <= 0.002 && uParams.y <= 0.002 && depthIn > maxBevelReach) {
        return half4(0.0);
    }
    float2 lightN = blendedGlassNormal(p, halfSize, r);

    float4 acc = float4(0.0);

    // 1. Optional translucent 3-stop crystalline dome body (0 alpha when live backdrop owns body).
    if (uBodyTop.a + uBodyMid.a + uBodyBot.a > 0.002) {
        float yNorm = clamp(coord.y / max(uSize.y, 1.0), 0.0, 1.0);
        float4 body = (yNorm < 0.48)
            ? mix(uBodyTop, uBodyMid, yNorm / 0.48)
            : mix(uBodyMid, uBodyBot, (yNorm - 0.48) / 0.52);
        acc = overPremul(acc, body.rgb, body.a);
    }

    // 2. Soft diagonal ambient skylight kiss (top-left dome reflection).
    if (uParams.y > 0.002) {
        float diag = clamp((coord.x / max(uSize.x, 1.0) + coord.y / max(uSize.y, 1.0)) * 0.5, 0.0, 1.0);
        float skyBase = max(1.0 - diag * 1.40, 0.0);
        acc = overPremul(acc, float3(1.0), uParams.y * skyBase * skyBase);
    }

    // 3. Sculpted organic 45 deg top-left key + 225 deg internal bounce lighting (zero pow(0, p) UB).
    //    Focused around curved corners so straight edges taper gracefully instead of closing into a neon box.
    float2 keyDir = normalize(float2(-0.68, -0.73));
    float ndl = dot(lightN, keyDir);
    float keyS = smoothstep(-0.15, 1.0, ndl);
    float keyArc = keyS * keyS * sqrt(max(keyS, 1e-4));
    float bncS = smoothstep(0.04, 1.0, -ndl);
    float bounceArc = bncS * bncS * sqrt(max(bncS, 1e-4)) * 0.54;
    float litArc = clamp(max(keyArc, bounceArc), 0.0, 1.0);

    // 4a. Whisper-delicate atmospheric curved-glass thickness shading on shaded/unlit Day bevel arc
    //     (<= 0.045 alpha, zero painted dark trench, preserves 3D spatial elevation on bright pastels).
    if (uJewelTint.a > 0.001 && uParams.w < 0.5) {
        float shadeS = smoothstep(-0.55, 0.85, -ndl);
        float shadeArc = 0.20 + 0.80 * shadeS;
        float shadeDecay = max(uBevelPx * 0.38, 3.8);
        float tShade = exp(-depthIn / shadeDecay);
        float shadeW = shadeArc * (1.0 - keyArc * 0.82);
        acc = overPremul(acc, uJewelTint.rgb, uJewelTint.a * tShade * shadeW);
    }

    // 4b. Broad silky C-infinity curved-bevel skylight cushion bridging interior -> Fresnel lip.
    if (uParams.x > 0.001) {
        float cushionDecay = max(uBevelPx * 0.45, 4.4);
        float tCushion = exp(-depthIn / cushionDecay);
        float cushionW = mix(0.07, 1.0, litArc);
        acc = overPremul(acc, uRimColor.rgb, uParams.x * tCushion * cushionW);
    }

    // 5. TPDF micro-dither to eliminate 8-bit banding along smooth curved gradients.
    float dither = ignDither(coord) * (1.2 / 255.0) * acc.a;
    acc.rgb = clamp(acc.rgb + float3(dither), float3(0.0), float3(acc.a));
    return half4(acc);
}
"""

    /**
     * Pass 2 (OVER drawContent): soft, feathered, unclipped directional 45°/225° Fresnel specular
     * gleam (SrcOver, never BlendMode.Plus white clipping) plus a whisper-soft optical edge contact
     * seal so glass reads as 3D curved crystal instead of a 2D razor-sharp white wireframe.
     */
    internal const val SPECULAR_RIM_AGSL: String = """
uniform float2 uSize;
uniform float4 uCornerRadii;
uniform float uRimWidthPx;
uniform float4 uJewelTint;
uniform float4 uRimColor; // rgb + a=rimPeak
uniform float4 uParams;   // x=reserved, y=rimMinGrazing, z=outerSealAlpha, w=isNight
""" + SHARED_SDF_AGSL + """
half4 main(float2 coord) {
    float2 halfSize = max(uSize * 0.5, float2(1.0));
    float2 p = coord - halfSize;
    float minHalf = min(halfSize.x, halfSize.y);
    float r = clamp(radiusAt(p, uCornerRadii), 1.0, minHalf);
    float sd = sdRoundedRect(p, halfSize, r);
    if (sd > 0.75) {
        return half4(0.0);
    }
    float depthIn = max(-sd, 0.0);
    float maxReach = max(uRimWidthPx * 4.8, 9.0);
    if (depthIn > maxReach) {
        return half4(0.0);
    }
    float2 lightN = blendedGlassNormal(p, halfSize, r);

    float2 keyDir = normalize(float2(-0.68, -0.73));
    float ndl = dot(lightN, keyDir);
    float keyS = smoothstep(-0.15, 1.0, ndl);
    float keyArc = keyS * keyS * sqrt(max(keyS, 1e-4));
    float bncS = smoothstep(0.04, 1.0, -ndl);
    float bounceArc = bncS * bncS * sqrt(max(bncS, 1e-4)) * 0.54;
    float litArc = clamp(max(keyArc, bounceArc), 0.0, 1.0);
    float rimArc = clamp(uParams.y + (1.0 - uParams.y) * litArc, 0.0, 1.0);

    float4 acc = float4(0.0);

    // 1. Soft, feathered, unclipped directional Fresnel specular lip (super-Gaussian roll-off, zero razor cliff).
    if (uRimColor.a > 0.002) {
        float rimRatio = depthIn / max(uRimWidthPx, 1.0);
        float tRim = exp(-rimRatio * sqrt(max(rimRatio, 1e-4)) * 0.92);
        acc = overPremul(acc, uRimColor.rgb, uRimColor.a * tRim * rimArc);
    }

    // 2. Whisper-soft outer glass-pane contact seal (~0.80dp Gaussian) for effortless separation
    //    on bright pastel sky/mint and dark starfield without drawing a hard border line.
    if (uParams.z > 0.001) {
        float sealW = max(uRimWidthPx * 0.55, 1.0);
        float sealR = depthIn / sealW;
        float tSeal = exp(-sealR * sealR * 1.10);
        float3 sealRgb = mix(uJewelTint.rgb, float3(0.0), uParams.w);
        float sealWeight = mix(0.18 + 0.82 * (1.0 - keyArc * 0.88), 1.0, uParams.w);
        acc = overPremul(acc, sealRgb, uParams.z * tSeal * sealWeight);
    }

    return half4(acc);
}
"""

    /**
     * Resolves exact `(topLeft, topRight, bottomRight, bottomLeft)` corner radii in px for any
     * Compose [Shape], including `ContinuousRoundedRectangle` (which returns `Outline.Generic`).
     */
    internal fun resolveCornerRadiiPx(
        shape: Shape,
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): FloatArray {
        val w = size.width.coerceAtLeast(1f)
        val h = size.height.coerceAtLeast(1f)
        val minHalf = minOf(w, h) * 0.5f
        if (shape === ContinuousCapsule || shape === CircleShape) {
            return floatArrayOf(minHalf, minHalf, minHalf, minHalf)
        }
        if (shape is CornerBasedShape) {
            val isLtr = layoutDirection == LayoutDirection.Ltr
            val squircleApexFit = if (shape is ContinuousRoundedRectangle) 1.045f else 1f
            val ts = shape.topStart.toPx(size, density).coerceAtLeast(0f) * squircleApexFit
            val te = shape.topEnd.toPx(size, density).coerceAtLeast(0f) * squircleApexFit
            val be = shape.bottomEnd.toPx(size, density).coerceAtLeast(0f) * squircleApexFit
            val bs = shape.bottomStart.toPx(size, density).coerceAtLeast(0f) * squircleApexFit
            var tl = if (isLtr) ts else te
            var tr = if (isLtr) te else ts
            var br = if (isLtr) be else bs
            var bl = if (isLtr) bs else be
            var scale = 1f
            if (tl + tr > w && tl + tr > 0f) scale = minOf(scale, w / (tl + tr))
            if (bl + br > w && bl + br > 0f) scale = minOf(scale, w / (bl + br))
            if (tl + bl > h && tl + bl > 0f) scale = minOf(scale, h / (tl + bl))
            if (tr + br > h && tr + br > 0f) scale = minOf(scale, h / (tr + br))
            return floatArrayOf(
                (tl * scale).coerceAtMost(minHalf),
                (tr * scale).coerceAtMost(minHalf),
                (br * scale).coerceAtMost(minHalf),
                (bl * scale).coerceAtMost(minHalf),
            )
        }
        val outline = shape.createOutline(size, layoutDirection, density)
        return when (outline) {
            is Outline.Rounded -> {
                val rr = outline.roundRect
                floatArrayOf(
                    rr.topLeftCornerRadius.x.coerceAtMost(minHalf),
                    rr.topRightCornerRadius.x.coerceAtMost(minHalf),
                    rr.bottomRightCornerRadius.x.coerceAtMost(minHalf),
                    rr.bottomLeftCornerRadius.x.coerceAtMost(minHalf),
                )
            }
            is Outline.Rectangle -> floatArrayOf(0f, 0f, 0f, 0f)
            else -> {
                val r = with(density) { 20.dp.toPx() }.coerceAtMost(minHalf)
                floatArrayOf(r, r, r, r)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun acquireBodyShader(): RuntimeShader? =
        bodyShaderPool.acquire() ?: runCatching { RuntimeShader(BODY_AND_BEVEL_AGSL) }.getOrNull()

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun releaseBodyShader(shader: RuntimeShader?) {
        if (shader != null) {
            bodyShaderPool.release(shader)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun acquireRimShader(): RuntimeShader? =
        rimShaderPool.acquire() ?: runCatching { RuntimeShader(SPECULAR_RIM_AGSL) }.getOrNull()

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun releaseRimShader(shader: RuntimeShader?) {
        if (shader != null) {
            rimShaderPool.release(shader)
        }
    }

    private val bodyShaderPool = BoundedGlassShaderPool<RuntimeShader>(maxSize = MAX_POOLED_SHADERS)
    private val rimShaderPool = BoundedGlassShaderPool<RuntimeShader>(maxSize = MAX_POOLED_SHADERS)

    internal const val MAX_POOLED_SHADERS: Int = 48

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun updateBodyAndBevelBrush(
        shader: RuntimeShader,
        size: Size,
        cornerRadiiPx: FloatArray,
        bevelPx: Float,
        bodyTop: Color,
        bodyMid: Color,
        bodyBot: Color,
        jewelTint: Color,
        chromaticDepth: Float,
        rimColor: Color,
        shoulderPeak: Float,
        skylightPeak: Float,
        grazingWrap: Float,
        night: Boolean,
    ): ShaderBrush? = runCatching {
        shader.setFloatUniform("uSize", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
        shader.setFloatUniform(
            "uCornerRadii",
            cornerRadiiPx[0],
            cornerRadiiPx[1],
            cornerRadiiPx[2],
            cornerRadiiPx[3],
        )
        shader.setFloatUniform("uBevelPx", bevelPx.coerceAtLeast(2f))
        shader.setFloatUniform("uBodyTop", bodyTop.red, bodyTop.green, bodyTop.blue, bodyTop.alpha)
        shader.setFloatUniform("uBodyMid", bodyMid.red, bodyMid.green, bodyMid.blue, bodyMid.alpha)
        shader.setFloatUniform("uBodyBot", bodyBot.red, bodyBot.green, bodyBot.blue, bodyBot.alpha)
        shader.setFloatUniform("uJewelTint", jewelTint.red, jewelTint.green, jewelTint.blue, chromaticDepth.coerceIn(0f, 0.12f))
        shader.setFloatUniform("uRimColor", rimColor.red, rimColor.green, rimColor.blue, 1f)
        shader.setFloatUniform(
            "uParams",
            shoulderPeak.coerceIn(0f, 0.35f),
            skylightPeak.coerceIn(0f, 0.45f),
            grazingWrap.coerceIn(0.02f, 0.60f),
            if (night) 1f else 0f,
        )
        ShaderBrush(shader)
    }.getOrNull()

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun createBodyAndBevelBrush(
        size: Size,
        cornerRadiiPx: FloatArray,
        bevelPx: Float,
        bodyTop: Color,
        bodyMid: Color,
        bodyBot: Color,
        jewelTint: Color,
        chromaticDepth: Float,
        rimColor: Color,
        shoulderPeak: Float,
        skylightPeak: Float,
        grazingWrap: Float,
        night: Boolean,
    ): ShaderBrush? = runCatching {
        updateBodyAndBevelBrush(
            shader = RuntimeShader(BODY_AND_BEVEL_AGSL),
            size = size,
            cornerRadiiPx = cornerRadiiPx,
            bevelPx = bevelPx,
            bodyTop = bodyTop,
            bodyMid = bodyMid,
            bodyBot = bodyBot,
            jewelTint = jewelTint,
            chromaticDepth = chromaticDepth,
            rimColor = rimColor,
            shoulderPeak = shoulderPeak,
            skylightPeak = skylightPeak,
            grazingWrap = grazingWrap,
            night = night,
        )
    }.getOrNull()

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun updateSpecularRimBrush(
        shader: RuntimeShader,
        size: Size,
        cornerRadiiPx: FloatArray,
        rimWidthPx: Float,
        jewelTint: Color,
        rimColor: Color,
        rimPeak: Float,
        shoulderPeak: Float,
        rimMinGrazing: Float,
        outerSealAlpha: Float,
        night: Boolean,
    ): ShaderBrush? = runCatching {
        shader.setFloatUniform("uSize", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
        shader.setFloatUniform(
            "uCornerRadii",
            cornerRadiiPx[0],
            cornerRadiiPx[1],
            cornerRadiiPx[2],
            cornerRadiiPx[3],
        )
        shader.setFloatUniform("uRimWidthPx", rimWidthPx.coerceAtLeast(0.8f))
        shader.setFloatUniform("uJewelTint", jewelTint.red, jewelTint.green, jewelTint.blue, 1f)
        shader.setFloatUniform("uRimColor", rimColor.red, rimColor.green, rimColor.blue, rimPeak.coerceIn(0f, 1f))
        shader.setFloatUniform(
            "uParams",
            shoulderPeak.coerceIn(0f, 0.35f),
            rimMinGrazing.coerceIn(0.02f, 0.50f),
            outerSealAlpha.coerceIn(0f, 0.50f),
            if (night) 1f else 0f,
        )
        ShaderBrush(shader)
    }.getOrNull()

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun createSpecularRimBrush(
        size: Size,
        cornerRadiiPx: FloatArray,
        rimWidthPx: Float,
        jewelTint: Color,
        rimColor: Color,
        rimPeak: Float,
        shoulderPeak: Float,
        rimMinGrazing: Float,
        outerSealAlpha: Float,
        night: Boolean,
    ): ShaderBrush? = runCatching {
        updateSpecularRimBrush(
            shader = RuntimeShader(SPECULAR_RIM_AGSL),
            size = size,
            cornerRadiiPx = cornerRadiiPx,
            rimWidthPx = rimWidthPx,
            jewelTint = jewelTint,
            rimColor = rimColor,
            rimPeak = rimPeak,
            shoulderPeak = shoulderPeak,
            rimMinGrazing = rimMinGrazing,
            outerSealAlpha = outerSealAlpha,
            night = night,
        )
    }.getOrNull()
}

/**
 * Bounded LIFO object pool for pre-compiled AGSL [RuntimeShader] wrappers (ISS-445).
 * Recycles attached shaders across `LazyColumn` scroll detach/reattach and keeps total native Skia
 * shader allocations strictly capped over multi-hour sessions without main-thread SkSL recompilation.
 */
internal class BoundedGlassShaderPool<T : Any>(
    val maxSize: Int,
) {
    private val items = ArrayDeque<T>(maxSize.coerceAtLeast(1))

    val size: Int
        @Synchronized get() = items.size

    @Synchronized
    fun acquire(): T? = if (items.isEmpty()) null else items.removeLast()

    @Synchronized
    fun release(item: T): Boolean {
        if (maxSize <= 0 || items.size >= maxSize) return false
        items.addLast(item)
        return true
    }

    @Synchronized
    fun clear() {
        items.clear()
    }
}
