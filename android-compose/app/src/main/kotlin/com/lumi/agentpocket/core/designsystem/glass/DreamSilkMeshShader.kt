package com.lumi.agentpocket

import android.graphics.Bitmap
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ShaderBrush
import org.intellij.lang.annotations.Language
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure static zero-idle-GPU AGSL Organic Silk-Fold Mesh Backdrop (Android 13+, ISS-112):
 * - Zero animation clock / zero per-frame uniform updates: rendered into cached GPU output.
 * - 3-layer asymmetric low-frequency trigonometric domain warp along an oblique satin axis,
 *   completely eliminating circular radial-blob artifacts.
 * - 4 silk light anchors + dual flowing satin ridge highlights so floating Liquid Glass lenses
 *   refract graceful organic color currents.
 * - Triangular PDF Interleaved Gradient Noise (IGN) sub-pixel micro-dithering (`±1.5 / 255.0`)
 *   to eradicate 8-bit OLED banding completely.
 */
internal object SilkMeshBackdropShader {
    @Language("AGSL")
    internal const val SOURCE = """
        uniform float2 uSize;
        uniform float4 uBase;
        uniform float4 uColor0;
        uniform float4 uColor1;
        uniform float4 uColor2;
        uniform float4 uColor3;
        uniform float4 uSheen;
        uniform float uNight;
        uniform float uGlowScale;

        float ign(float2 p) {
            return fract(52.9829189 * fract(dot(p, float2(0.06711056, 0.00583715))));
        }

        half4 main(float2 fragCoord) {
            float2 safeSize = max(uSize, float2(1.0, 1.0));
            float2 uv = fragCoord / safeSize;

            // Aspect-aware centered coordinates rotated onto an oblique silk-weave axis (~31 deg)
            float aspect = safeSize.x / safeSize.y;
            float2 centered = uv - float2(0.5, 0.5);
            float2 p = float2(centered.x * clamp(aspect, 0.48, 1.85), centered.y);
            float2 rot = float2(
                p.x * 0.857 - p.y * 0.515,
                p.x * 0.515 + p.y * 0.857
            );

            // Asymmetric 3-stage smooth low-frequency trigonometric domain warp (organic silk drapery)
            float2 w1 = float2(
                sin(rot.y * 3.15 + rot.x * 1.10 + 0.55),
                cos(rot.x * 2.85 - rot.y * 1.25 - 0.35)
            );
            float2 q = rot + 0.24 * w1;

            float2 w2 = float2(
                sin(q.y * 4.10 - q.x * 1.95 + 1.42),
                cos(q.x * 3.65 + q.y * 1.85 + 0.78)
            );
            float2 s = q + 0.14 * w2;

            // Smooth anisotropic silk field weights (zero circular corner blobs!)
            float foldA = 0.5 + 0.5 * sin(s.x * 2.90 + s.y * 2.15 + 0.40);
            float foldB = 0.5 + 0.5 * cos(s.y * 3.35 - s.x * 1.85 + 1.15);
            float foldC = 0.5 + 0.5 * sin(s.x * 2.40 - s.y * 3.10 - 0.65);

            // Spatial directional modulation along oblique top-left / upper-right / lower-right / lower-left currents
            float m0 = smoothstep(0.08, 0.92, (1.0 - uv.x * 0.65) * (1.0 - uv.y * 0.58) * 0.72 + foldA * 0.42);
            float m1 = smoothstep(0.10, 0.92, (uv.x * 0.78) * (1.0 - uv.y * 0.45) * 0.70 + foldB * 0.44);
            float m2 = smoothstep(0.14, 0.94, (uv.x * 0.72) * (0.25 + uv.y * 0.75) * 0.68 + foldC * 0.42);
            float m3 = smoothstep(0.12, 0.94, (1.0 - uv.x * 0.68) * (uv.y * 0.82) * 0.72 + (1.0 - foldA) * 0.36);

            // Broad C-infinity Gaussian silk-current blooms (zero V-cusp ridge creases on wide tablets)
            float wideDamp = mix(1.0, 0.65, smoothstep(0.70, 1.35, aspect));
            float ridgeX = p.x * 1.15 + 0.5;
            float ridge1Field = (uv.y - 0.27) + 0.09 * wideDamp * sin(ridgeX * 3.2 + s.x * 1.1 + 0.4) + 0.04 * wideDamp * w2.y;
            float ridge1 = exp(-(ridge1Field * ridge1Field) * 14.0) * wideDamp;
            float ridge1Halo = exp(-(ridge1Field * ridge1Field) * 5.0) * wideDamp;

            float ridge2Field = (uv.y - 0.75) - 0.08 * wideDamp * cos(ridgeX * 2.9 - s.y * 1.0 + 0.9) + 0.035 * wideDamp * w1.x;
            float ridge2 = exp(-(ridge2Field * ridge2Field) * 16.0) * wideDamp;
            float ridge2Halo = exp(-(ridge2Field * ridge2Field) * 5.5) * wideDamp;

            float glow = clamp(uGlowScale, 0.25, 2.0);
            float3 col = uBase.rgb;

            // Static Backdrop Light Rig (P-RV / ISS-155):
            // 1. Oblique top-left skylight diffusion (soft elliptical falloff along ~34 deg diagonal)
            float2 keyVec = uv - float2(0.14, 0.12);
            float2 keyRot = float2(
                keyVec.x * 0.829 + keyVec.y * 0.559,
                -keyVec.x * 0.559 + keyVec.y * 0.829
            );
            float keyLight = exp(-dot(keyRot * float2(1.45, 2.15), keyRot * float2(1.45, 2.15)) * 1.35);

            // 2. Diagonal lower-right themed depth pool for bottom chrome & floating ear refraction
            float2 depthVec = uv - float2(0.86, 0.84);
            float diagDepth = exp(-dot(depthVec * float2(1.60, 1.45), depthVec * float2(1.60, 1.45)) * 1.75);

            // 3. Restrained upper-right cool/warm counter-glow
            float2 fillVec = uv - float2(0.84, 0.28);
            float counterFill = exp(-dot(fillVec * float2(1.70, 1.55), fillVec * float2(1.70, 1.55)) * 1.85);

            if (uNight > 0.5) {
                // Luminous deep nocturnal silk drapery so floating Liquid Glass lenses refract rich depth
                float nScale = 0.24 * glow;
                col = mix(col, uColor0.rgb, clamp(m0 * nScale * 1.08, 0.0, 0.32));
                col = mix(col, uColor1.rgb, clamp(m1 * nScale * 0.92, 0.0, 0.27));
                col = mix(col, uColor2.rgb, clamp(m2 * nScale * 0.82, 0.0, 0.24));
                col = mix(col, uColor3.rgb, clamp(m3 * nScale * 0.90, 0.0, 0.26));

                // Sweeping luminous midnight silk filaments (velvety obsidian folds, restrained nocturnal luma)
                float haloAmt = clamp((ridge1Halo * 0.095 + ridge2Halo * 0.07) * glow, 0.0, 0.15);
                float coreAmt = clamp((ridge1 * 0.085 + ridge2 * 0.065) * glow, 0.0, 0.13);
                col = mix(col, mix(uColor1.rgb, uColor0.rgb, 0.50), haloAmt);
                col = mix(col, uSheen.rgb, coreAmt);

                // Night Backdrop Light Rig: restrained skylight & lower-right depth without gray-fog wash
                float nightKeyAmt = clamp(keyLight * 0.09 * glow, 0.0, 0.12);
                float nightDepthAmt = clamp(diagDepth * 0.11 * glow, 0.0, 0.15);
                float nightFillAmt = clamp(counterFill * 0.08 * glow, 0.0, 0.11);
                col = mix(col, mix(uColor0.rgb, uSheen.rgb, 0.16), nightKeyAmt);
                col = mix(col, mix(uColor2.rgb, uColor1.rgb, 0.45), nightDepthAmt);
                col = mix(col, uColor1.rgb, nightFillAmt);

                // Gentle edge vignette preserving nocturnal depth without crushing silk to flat black
                float edgeDepth = smoothstep(0.36, 1.08, length(centered * float2(1.12, 0.95)));
                col = mix(col, uBase.rgb * 0.84, edgeDepth * 0.22);
            } else {
                // Airy luminous day silk-fold canvas: radiant readability center + rich peripheral silk hues
                col = mix(col, uColor0.rgb, m0 * 0.46);
                col = mix(col, uColor1.rgb, m1 * 0.42);
                col = mix(col, uColor2.rgb, m2 * 0.40);
                col = mix(col, uColor3.rgb, m3 * 0.36);

                // Breathable skylight center lift (keeps prose effortless without washing out to flat white)
                float skyBreath = smoothstep(0.76, 0.05, length((uv - float2(0.46, 0.38)) * float2(1.05, 0.92)));
                col = mix(col, uSheen.rgb, skyBreath * 0.30);

                // Day Backdrop Light Rig: oblique top-left key skylight + diagonal lower-right themed depth pool
                col = mix(col, uSheen.rgb, keyLight * 0.28);
                col = mix(col, mix(uColor0.rgb, uColor2.rgb, 0.48), diagDepth * 0.22);
                col = mix(col, mix(uColor1.rgb, uColor2.rgb, 0.55), counterFill * 0.14);

                // Broad velvety silk-current luminescence (zero hard curve lines across landscape screens)
                col = mix(col, mix(uColor1.rgb, uSheen.rgb, 0.55), ridge1Halo * 0.12);
                col = mix(col, uSheen.rgb, ridge1 * 0.10);
                col = mix(col, mix(uColor0.rgb, uSheen.rgb, 0.60), ridge2Halo * 0.09);
                col = mix(col, uSheen.rgb, ridge2 * 0.08);

                // Whisper-subtle oblique silk micro-fold shading for genuine fabric depth
                float microFold = (foldA * 0.55 + foldB * 0.45 - 0.5) * 0.055;
                col = clamp(col + float3(microFold), 0.0, 1.0);
            }

            // Triangular PDF Interleaved Gradient Noise micro-dithering (±1.5 / 255.0) — zero OLED 8-bit banding
            float n1 = ign(fragCoord);
            float n2 = ign(fragCoord + float2(13.0, 29.0));
            float tpdfDither = (n1 + n2 - 1.0) * (1.5 / 255.0);
            col = clamp(col + float3(tpdfDither), 0.0, 1.0);

            return half4(col, 1.0);
        }
    """

    /**
     * Safely compiles the static AGSL [RuntimeShader] on Android 13+ (API >= 33).
     * Returns `null` on older API levels, JVM unit tests, or if the GPU driver rejects compilation,
     * allowing [DreamyStaticBackdrop] to fall back cleanly to the high-precision Canvas renderer.
     */
    internal fun createShaderOrNull(
        sdkInt: Int = Build.VERSION.SDK_INT,
        shaderFactory: ((String) -> RuntimeShader)? = null
    ): RuntimeShader? {
        if (sdkInt < Build.VERSION_CODES.TIRAMISU) return null
        return runCatching {
            shaderFactory?.invoke(SOURCE) ?: createShaderApi33()
        }.getOrNull()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun createShaderApi33(): RuntimeShader = RuntimeShader(SOURCE)

    /**
     * Safely binds static palette uniforms and produces a cached [ShaderBrush].
     * Returns `null` if any uniform injection fails so the caller seamlessly falls back to Canvas.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun buildBrushOrNull(
        shader: RuntimeShader,
        widthPx: Float,
        heightPx: Float,
        spec: SilkMeshPaletteSpec
    ): ShaderBrush? = runCatching {
        shader.setFloatUniform("uSize", widthPx.coerceAtLeast(1f), heightPx.coerceAtLeast(1f))
        shader.setFloatUniform("uBase", spec.baseColor.red, spec.baseColor.green, spec.baseColor.blue, 1f)
        shader.setFloatUniform("uColor0", spec.anchorPrimary.red, spec.anchorPrimary.green, spec.anchorPrimary.blue, 1f)
        shader.setFloatUniform("uColor1", spec.anchorSecondary.red, spec.anchorSecondary.green, spec.anchorSecondary.blue, 1f)
        shader.setFloatUniform("uColor2", spec.anchorWarmAccent.red, spec.anchorWarmAccent.green, spec.anchorWarmAccent.blue, 1f)
        shader.setFloatUniform("uColor3", spec.anchorDeepAccent.red, spec.anchorDeepAccent.green, spec.anchorDeepAccent.blue, 1f)
        shader.setFloatUniform("uSheen", spec.silkSheenColor.red, spec.silkSheenColor.green, spec.silkSheenColor.blue, 1f)
        shader.setFloatUniform("uNight", if (spec.nightMode) 1f else 0f)
        shader.setFloatUniform("uGlowScale", spec.glowScale.coerceIn(0.25f, 2.0f))
        ShaderBrush(shader)
    }.getOrNull()

    private fun fract(v: Float): Float = v - floor(v)

    private fun ign(x: Float, y: Float): Float =
        fract(52.9829189f * fract(x * 0.06711056f + y * 0.00583715f))

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    /**
     * Exact CPU mirror of the Android 13+ AGSL [SOURCE] silk-fold mesh shader (P-2HC).
     * Evaluates a single pixel in ARGB_8888 so API < 33 tablets bake a one-shot cached bitmap
     * with the exact same organic silk drapery, luminance curve, and TPDF micro-dither as phones.
     */
    internal fun evalPixelArgb(
        fx: Float,
        fy: Float,
        widthPx: Float,
        heightPx: Float,
        spec: SilkMeshPaletteSpec,
    ): Int {
        val safeW = widthPx.coerceAtLeast(1f)
        val safeH = heightPx.coerceAtLeast(1f)
        val uvx = fx / safeW
        val uvy = fy / safeH

        val aspect = safeW / safeH
        val cx = uvx - 0.5f
        val cy = uvy - 0.5f
        val px = cx * aspect.coerceIn(0.48f, 1.85f)
        val py = cy
        val rotX = px * 0.857f - py * 0.515f
        val rotY = px * 0.515f + py * 0.857f

        val w1x = sin(rotY * 3.15f + rotX * 1.10f + 0.55f)
        val w1y = cos(rotX * 2.85f - rotY * 1.25f - 0.35f)
        val qx = rotX + 0.24f * w1x
        val qy = rotY + 0.24f * w1y

        val w2x = sin(qy * 4.10f - qx * 1.95f + 1.42f)
        val w2y = cos(qx * 3.65f + qy * 1.85f + 0.78f)
        val sx = qx + 0.14f * w2x
        val sy = qy + 0.14f * w2y

        val foldA = 0.5f + 0.5f * sin(sx * 2.90f + sy * 2.15f + 0.40f)
        val foldB = 0.5f + 0.5f * cos(sy * 3.35f - sx * 1.85f + 1.15f)
        val foldC = 0.5f + 0.5f * sin(sx * 2.40f - sy * 3.10f - 0.65f)

        val m0 = smoothstep(0.08f, 0.92f, (1f - uvx * 0.65f) * (1f - uvy * 0.58f) * 0.72f + foldA * 0.42f)
        val m1 = smoothstep(0.10f, 0.92f, (uvx * 0.78f) * (1f - uvy * 0.45f) * 0.70f + foldB * 0.44f)
        val m2 = smoothstep(0.14f, 0.94f, (uvx * 0.72f) * (0.25f + uvy * 0.75f) * 0.68f + foldC * 0.42f)
        val m3 = smoothstep(0.12f, 0.94f, (1f - uvx * 0.68f) * (uvy * 0.82f) * 0.72f + (1f - foldA) * 0.36f)

        val wideDamp = mix(1f, 0.65f, smoothstep(0.70f, 1.35f, aspect))
        val ridgeX = px * 1.15f + 0.5f
        val ridge1Field = (uvy - 0.27f) + 0.09f * wideDamp * sin(ridgeX * 3.2f + sx * 1.1f + 0.4f) + 0.04f * wideDamp * w2y
        val ridge1 = exp(-(ridge1Field * ridge1Field) * 14.0f) * wideDamp
        val ridge1Halo = exp(-(ridge1Field * ridge1Field) * 5.0f) * wideDamp

        val ridge2Field = (uvy - 0.75f) - 0.08f * wideDamp * cos(ridgeX * 2.9f - sy * 1.0f + 0.9f) + 0.035f * wideDamp * w1x
        val ridge2 = exp(-(ridge2Field * ridge2Field) * 16.0f) * wideDamp
        val ridge2Halo = exp(-(ridge2Field * ridge2Field) * 5.5f) * wideDamp

        val glow = spec.glowScale.coerceIn(0.25f, 2.0f)
        var r = spec.baseColor.red
        var g = spec.baseColor.green
        var b = spec.baseColor.blue

        val c0r = spec.anchorPrimary.red; val c0g = spec.anchorPrimary.green; val c0b = spec.anchorPrimary.blue
        val c1r = spec.anchorSecondary.red; val c1g = spec.anchorSecondary.green; val c1b = spec.anchorSecondary.blue
        val c2r = spec.anchorWarmAccent.red; val c2g = spec.anchorWarmAccent.green; val c2b = spec.anchorWarmAccent.blue
        val c3r = spec.anchorDeepAccent.red; val c3g = spec.anchorDeepAccent.green; val c3b = spec.anchorDeepAccent.blue
        val shr = spec.silkSheenColor.red; val shg = spec.silkSheenColor.green; val shb = spec.silkSheenColor.blue

        val kvx = uvx - 0.14f
        val kvy = uvy - 0.12f
        val krx = (kvx * 0.829f + kvy * 0.559f) * 1.45f
        val kry = (-kvx * 0.559f + kvy * 0.829f) * 2.15f
        val keyLight = exp(-(krx * krx + kry * kry) * 1.35f)

        val dvx = (uvx - 0.86f) * 1.60f
        val dvy = (uvy - 0.84f) * 1.45f
        val diagDepth = exp(-(dvx * dvx + dvy * dvy) * 1.75f)

        val fvx = (uvx - 0.84f) * 1.70f
        val fvy = (uvy - 0.28f) * 1.55f
        val counterFill = exp(-(fvx * fvx + fvy * fvy) * 1.85f)

        if (spec.nightMode) {
            val nScale = 0.24f * glow
            val t0 = (m0 * nScale * 1.08f).coerceIn(0f, 0.32f)
            val t1 = (m1 * nScale * 0.92f).coerceIn(0f, 0.27f)
            val t2 = (m2 * nScale * 0.82f).coerceIn(0f, 0.24f)
            val t3 = (m3 * nScale * 0.90f).coerceIn(0f, 0.26f)
            r = mix(r, c0r, t0); g = mix(g, c0g, t0); b = mix(b, c0b, t0)
            r = mix(r, c1r, t1); g = mix(g, c1g, t1); b = mix(b, c1b, t1)
            r = mix(r, c2r, t2); g = mix(g, c2g, t2); b = mix(b, c2b, t2)
            r = mix(r, c3r, t3); g = mix(g, c3g, t3); b = mix(b, c3b, t3)

            val haloAmt = ((ridge1Halo * 0.095f + ridge2Halo * 0.07f) * glow).coerceIn(0f, 0.15f)
            val coreAmt = ((ridge1 * 0.085f + ridge2 * 0.065f) * glow).coerceIn(0f, 0.13f)
            r = mix(r, mix(c1r, c0r, 0.50f), haloAmt)
            g = mix(g, mix(c1g, c0g, 0.50f), haloAmt)
            b = mix(b, mix(c1b, c0b, 0.50f), haloAmt)
            r = mix(r, shr, coreAmt); g = mix(g, shg, coreAmt); b = mix(b, shb, coreAmt)

            val nightKeyAmt = (keyLight * 0.09f * glow).coerceIn(0f, 0.12f)
            val nightDepthAmt = (diagDepth * 0.11f * glow).coerceIn(0f, 0.15f)
            val nightFillAmt = (counterFill * 0.08f * glow).coerceIn(0f, 0.11f)
            r = mix(r, mix(c0r, shr, 0.16f), nightKeyAmt)
            g = mix(g, mix(c0g, shg, 0.16f), nightKeyAmt)
            b = mix(b, mix(c0b, shb, 0.16f), nightKeyAmt)
            r = mix(r, mix(c2r, c1r, 0.45f), nightDepthAmt)
            g = mix(g, mix(c2g, c1g, 0.45f), nightDepthAmt)
            b = mix(b, mix(c2b, c1b, 0.45f), nightDepthAmt)
            r = mix(r, c1r, nightFillAmt); g = mix(g, c1g, nightFillAmt); b = mix(b, c1b, nightFillAmt)

            val ex = cx * 1.12f
            val ey = cy * 0.95f
            val edgeDepth = smoothstep(0.36f, 1.08f, sqrt(ex * ex + ey * ey))
            val eMix = edgeDepth * 0.22f
            r = mix(r, spec.baseColor.red * 0.84f, eMix)
            g = mix(g, spec.baseColor.green * 0.84f, eMix)
            b = mix(b, spec.baseColor.blue * 0.84f, eMix)
        } else {
            r = mix(r, c0r, m0 * 0.46f); g = mix(g, c0g, m0 * 0.46f); b = mix(b, c0b, m0 * 0.46f)
            r = mix(r, c1r, m1 * 0.42f); g = mix(g, c1g, m1 * 0.42f); b = mix(b, c1b, m1 * 0.42f)
            r = mix(r, c2r, m2 * 0.40f); g = mix(g, c2g, m2 * 0.40f); b = mix(b, c2b, m2 * 0.40f)
            r = mix(r, c3r, m3 * 0.36f); g = mix(g, c3g, m3 * 0.36f); b = mix(b, c3b, m3 * 0.36f)

            val sbx = (uvx - 0.46f) * 1.05f
            val sby = (uvy - 0.38f) * 0.92f
            val skyBreath = smoothstep(0.76f, 0.05f, sqrt(sbx * sbx + sby * sby))
            r = mix(r, shr, skyBreath * 0.30f)
            g = mix(g, shg, skyBreath * 0.30f)
            b = mix(b, shb, skyBreath * 0.30f)

            r = mix(r, shr, keyLight * 0.28f); g = mix(g, shg, keyLight * 0.28f); b = mix(b, shb, keyLight * 0.28f)
            r = mix(r, mix(c0r, c2r, 0.48f), diagDepth * 0.22f)
            g = mix(g, mix(c0g, c2g, 0.48f), diagDepth * 0.22f)
            b = mix(b, mix(c0b, c2b, 0.48f), diagDepth * 0.22f)
            r = mix(r, mix(c1r, c2r, 0.55f), counterFill * 0.14f)
            g = mix(g, mix(c1g, c2g, 0.55f), counterFill * 0.14f)
            b = mix(b, mix(c1b, c2b, 0.55f), counterFill * 0.14f)

            r = mix(r, mix(c1r, shr, 0.55f), ridge1Halo * 0.12f)
            g = mix(g, mix(c1g, shg, 0.55f), ridge1Halo * 0.12f)
            b = mix(b, mix(c1b, shb, 0.55f), ridge1Halo * 0.12f)
            r = mix(r, shr, ridge1 * 0.10f); g = mix(g, shg, ridge1 * 0.10f); b = mix(b, shb, ridge1 * 0.10f)
            r = mix(r, mix(c0r, shr, 0.60f), ridge2Halo * 0.09f)
            g = mix(g, mix(c0g, shg, 0.60f), ridge2Halo * 0.09f)
            b = mix(b, mix(c0b, shb, 0.60f), ridge2Halo * 0.09f)
            r = mix(r, shr, ridge2 * 0.08f); g = mix(g, shg, ridge2 * 0.08f); b = mix(b, shb, ridge2 * 0.08f)

            val microFold = (foldA * 0.55f + foldB * 0.45f - 0.5f) * 0.055f
            r = (r + microFold).coerceIn(0f, 1f)
            g = (g + microFold).coerceIn(0f, 1f)
            b = (b + microFold).coerceIn(0f, 1f)
        }

        val n1 = ign(fx, fy)
        val n2 = ign(fx + 13f, fy + 29f)
        val tpdfDither = (n1 + n2 - 1f) * (1.5f / 255f)
        val ir = ((r + tpdfDither).coerceIn(0f, 1f) * 255f).roundToInt()
        val ig = ((g + tpdfDither).coerceIn(0f, 1f) * 255f).roundToInt()
        val ib = ((b + tpdfDither).coerceIn(0f, 1f) * 255f).roundToInt()
        return (0xFF shl 24) or (ir shl 16) or (ig shl 8) or ib
    }

    /**
     * Bakes the exact Silk-Fold Mesh into a compact static ARGB_8888 bitmap (e.g. 360x225,
     * bilinear-upscaled cleanly by GPU) so API < 33 tablets share 100% identical art direction
     * and night luminance with Android 13+ AGSL phones at 0.00ms per-frame shader cost.
     */
    internal fun renderSilkMeshBitmapOrNull(
        widthPx: Int,
        heightPx: Int,
        spec: SilkMeshPaletteSpec,
    ): Bitmap? {
        if (widthPx < 2 || heightPx < 2) return null
        return runCatching {
            val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(widthPx * heightPx)
            val wf = widthPx.toFloat()
            val hf = heightPx.toFloat()
            var idx = 0
            for (y in 0 until heightPx) {
                val fy = y + 0.5f
                for (x in 0 until widthPx) {
                    pixels[idx++] = evalPixelArgb(x + 0.5f, fy, wf, hf, spec)
                }
            }
            bmp.setPixels(pixels, 0, widthPx, 0, 0, widthPx, heightPx)
            bmp
        }.getOrNull()
    }
}
