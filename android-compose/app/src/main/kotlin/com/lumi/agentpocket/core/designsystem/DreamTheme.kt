package com.lumi.agentpocket

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import com.lumi.agentpocket.R
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import org.intellij.lang.annotations.Language

/**
 * Sculpted light-lobe descriptor rendered onto the static zero-idle-GPU [DreamyStaticBackdrop]
 * Canvas fallback path (API < 33 / JVM tests / GPU shader fallback).
 */
internal data class BackdropOrbSpec(
    val color: Color,
    val xFraction: Float,
    val yFraction: Float,
    val radiusFraction: Float
)

/**
 * Curved silk light-ribbon descriptor rendered on the Canvas fallback path so Liquid Glass
 * lenses visibly bend, split, and refract real light filaments even below Android 13.
 */
internal data class BackdropSilkRibbonSpec(
    val haloColors: List<Color>,
    val coreColors: List<Color>,
    val haloWidthDp: Float,
    val innerGlowWidthDp: Float,
    val coreWidthDp: Float,
    val startX: Float,
    val startY: Float,
    val c1X: Float,
    val c1Y: Float,
    val c2X: Float,
    val c2Y: Float,
    val endX: Float,
    val endY: Float
)

/**
 * Full optical palette specification for [DreamyStaticBackdrop] and edge atmosphere feathering.
 */
internal data class BackdropPaletteSpec(
    val key: String,
    val nightMode: Boolean,
    val baseGradient: List<Color>,
    val orbs: List<BackdropOrbSpec>,
    val ribbons: List<BackdropSilkRibbonSpec>,
    val edgeAtmosphereTop: Color,
    val edgeAtmosphereBottom: Color
)

/**
 * Authoritative static Backdrop Light Rig descriptor (P-RV / ISS-155):
 * Models an oblique top-left key skylight, a diagonal lower-right depth/theme glow,
 * and a restrained cool/warm accent fill so foreground Liquid Glass islands and gems
 * refract nuanced optical luminance depth with zero idle frame loop (0% standby GPU).
 */
internal data class BackdropLightRigSpec(
    val key: String,
    val nightMode: Boolean,
    val keyLightColor: Color,
    val keyLightCenterX: Float,
    val keyLightCenterY: Float,
    val keyLightRadiusFraction: Float,
    val keyLightIntensity: Float,
    val fillLightColor: Color,
    val fillLightCenterX: Float,
    val fillLightCenterY: Float,
    val fillLightRadiusFraction: Float,
    val fillLightIntensity: Float,
    val diagonalAccentColor: Color,
    val diagonalAccentCenterX: Float,
    val diagonalAccentCenterY: Float,
    val diagonalAccentRadiusFraction: Float,
    val diagonalAccentIntensity: Float
)

/**
 * Authoritative 4-anchor silk light-field specification for the static Android 13+ AGSL
 * domain-warped organic silk-fold mesh shader ([SilkMeshBackdropShader]).
 */
internal data class SilkMeshPaletteSpec(
    val key: String,
    val nightMode: Boolean,
    val baseColor: Color,
    val anchorPrimary: Color,
    val anchorSecondary: Color,
    val anchorWarmAccent: Color,
    val anchorDeepAccent: Color,
    val silkSheenColor: Color,
    val glowScale: Float = 1.0f
) {
    /** Representative blended gamut extremes for worst-case WCAG contrast verification. */
    fun worstCaseBackdropSamples(): List<Color> {
        val anchors = listOf(baseColor, anchorPrimary, anchorSecondary, anchorWarmAccent, anchorDeepAccent, silkSheenColor)
        if (nightMode) {
            val scale = (0.34f * glowScale).coerceIn(0.08f, 0.44f)
            return buildList {
                add(baseColor)
                for (a in anchors) {
                    add(blendRgb(a, baseColor, scale))
                }
            }
        }
        return buildList {
            add(baseColor)
            for (a in anchors) {
                add(blendRgb(a, baseColor, 0.72f))
                add(blendRgb(a, silkSheenColor, 0.35f))
            }
        }
    }

    private fun blendRgb(fg: Color, bg: Color, t: Float): Color {
        val k = t.coerceIn(0f, 1f)
        val inv = 1f - k
        return Color(
            red = (fg.red * k + bg.red * inv).coerceIn(0f, 1f),
            green = (fg.green * k + bg.green * inv).coerceIn(0f, 1f),
            blue = (fg.blue * k + bg.blue * inv).coerceIn(0f, 1f),
            alpha = 1f
        )
    }
}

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

            // Flowing satin fold ridges (two sweeping silk caustics for floating Liquid Glass refraction)
            float ridge1Field = (uv.y - 0.27) + 0.11 * sin(uv.x * 4.2 + s.x * 1.7 + 0.4) + 0.05 * w2.y;
            float ridge1 = exp(-abs(ridge1Field) * 9.5);
            float ridge1Halo = exp(-abs(ridge1Field) * 3.6);

            float ridge2Field = (uv.y - 0.75) - 0.10 * cos(uv.x * 3.8 - s.y * 1.6 + 0.9) + 0.045 * w1.x;
            float ridge2 = exp(-abs(ridge2Field) * 10.5);
            float ridge2Halo = exp(-abs(ridge2Field) * 4.0);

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
                // Deep OLED obsidian carbon base with serene sapphire-cyan-emerald aurora silk drapery
                float nScale = 0.28 * glow;
                col = mix(col, uColor0.rgb, clamp(m0 * nScale * 1.12, 0.0, 0.42));
                col = mix(col, uColor1.rgb, clamp(m1 * nScale * 0.96, 0.0, 0.36));
                col = mix(col, uColor2.rgb, clamp(m2 * nScale * 0.82, 0.0, 0.30));
                col = mix(col, uColor3.rgb, clamp(m3 * nScale * 0.90, 0.0, 0.34));

                // Luminous nebula silk filaments (subtle, crisp, zero murky purple)
                float haloAmt = clamp((ridge1Halo * 0.16 + ridge2Halo * 0.12) * glow, 0.0, 0.32);
                float coreAmt = clamp((ridge1 * 0.18 + ridge2 * 0.13) * glow, 0.0, 0.34);
                col = mix(col, mix(uColor1.rgb, uColor0.rgb, 0.45), haloAmt);
                col = mix(col, uSheen.rgb, coreAmt);

                // Night Backdrop Light Rig: restrained top-left starlight sapphire + lower-right polar emerald depth
                float nightKeyAmt = clamp(keyLight * 0.16 * glow, 0.0, 0.22);
                float nightDepthAmt = clamp(diagDepth * 0.14 * glow, 0.0, 0.19);
                float nightFillAmt = clamp(counterFill * 0.10 * glow, 0.0, 0.15);
                col = mix(col, mix(uColor0.rgb, uSheen.rgb, 0.32), nightKeyAmt);
                col = mix(col, mix(uColor2.rgb, uColor1.rgb, 0.42), nightDepthAmt);
                col = mix(col, uColor1.rgb, nightFillAmt);

                // Subtle edge vignette preserving pure deep OLED dark frame
                float edgeDepth = smoothstep(0.32, 1.05, length(centered * float2(1.15, 0.95)));
                col = mix(col, uBase.rgb * 0.85, edgeDepth * 0.24);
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

                // Silky diagonal satin caustics that bend beautifully behind floating Liquid Glass lenses
                col = mix(col, mix(uColor1.rgb, uSheen.rgb, 0.55), ridge1Halo * 0.24);
                col = mix(col, uSheen.rgb, ridge1 * 0.34);
                col = mix(col, mix(uColor0.rgb, uSheen.rgb, 0.60), ridge2Halo * 0.18);
                col = mix(col, uSheen.rgb, ridge2 * 0.26);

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
}

/**
 * AgentPocket Full-Glass Optical Palette System (ISS-110 + ISS-112):
 * - 3 Sculpted Luminous Silk-Fluid Day Palettes ("mint" 晨雾翡翠 / "sky" 晴空丝绸 / "cream" 暖瓷杏光)
 * - 1 True Carbon OLED Obsidian Aurora Night Palette ("night" 极夜深蓝 — zero murky purple!)
 * - Static zero-idle-GPU AGSL domain-warped organic silk-fold mesh (Android 13+) with IGN micro-dithering
 *   and seamless Canvas fallback below API 33.
 */
object DreamColors {
    val BubbleHues = listOf(
        Color(0xFF188668), // Glacier Mint
        Color(0xFF1A6CF0), // Apple Azure
        Color(0xFFD66884), // Soft Rose
        Color(0xFF3E689B), // Slate Blue
        Color(0xFFC86442), // Warm Terracotta
        Color(0xFF6B65B8), // Clean Indigo
    )

    val Codex = Color(0xFF28344B)
    val Antigravity = Color(0xFF2B72E8)
    val Apm = Color(0xFFC47A2C)
    val Live = Color(0xFF1E9B72)
    val Warn = Color(0xFFD9822B)
    val Danger = Color(0xFFD94A54)

    // Official E5 "Glass Lens" 3-Ribbon Presence Palette (ISS-268, Liquid Glass skin only)
    fun presenceMint(nightMode: Boolean): Color =
        if (nightMode) Color(0xFF4EF6B8) else Color(0xFF14B88A)

    fun presenceSky(nightMode: Boolean): Color =
        if (nightMode) Color(0xFF3294FF) else Color(0xFF2684F0)

    fun presenceAmber(nightMode: Boolean): Color =
        if (nightMode) Color(0xFFF2A650) else Color(0xFFE58D2E)

    fun paletteLabel(palette: String, nightMode: Boolean): String = when {
        nightMode -> "暗夜琉璃"
        palette == "sky" -> "晴空琉璃"
        palette == "cream" -> "暖阳琥珀"
        else -> "薄荷琉璃"
    }

    @StringRes
    fun paletteLabelRes(palette: String, nightMode: Boolean): Int = when {
        nightMode -> R.string.settings_theme_night
        palette == "sky" -> R.string.settings_theme_sky
        palette == "cream" -> R.string.settings_theme_cream
        else -> R.string.settings_theme_mint
    }

    @StringRes
    fun paletteShortLabelRes(palette: String): Int = when (palette) {
        "sky" -> R.string.settings_palette_sky
        "cream" -> R.string.settings_palette_cream
        else -> R.string.settings_palette_mint
    }

    fun nextDayPalette(current: String): String = when (current) {
        "mint" -> "sky"
        "sky" -> "cream"
        else -> "mint"
    }

    fun themeAccent(palette: String, nightMode: Boolean): Color = when {
        nightMode -> Color(0xFF3B82F6)
        palette == "sky" -> Color(0xFF1A6CF0)
        palette == "cream" -> Color(0xFFC86442)
        else -> Color(0xFF188668)
    }

    fun inkPrimary(nightMode: Boolean, palette: String = "mint"): Color = when {
        nightMode -> Color(0xFFF5F8FC)
        palette == "cream" -> Color(0xFF1E130B)
        palette == "sky" -> Color(0xFF0B1522)
        else -> Color(0xFF0A1F1A)
    }

    fun inkSecondary(nightMode: Boolean, palette: String = "mint"): Color =
        inkPrimary(nightMode, palette).copy(alpha = if (nightMode) 0.72f else 0.70f)

    // Full-Glass Optical Translucent Crystal Surfaces (smoked obsidian crystal at night, clear sculpted crystal by day)
    fun chatActionFill(accent: Color, night: Boolean): Color =
        accent.copy(alpha = if (night) 0.32f else 0.26f)

    fun chatPanelCore(night: Boolean, tint: Color): Color {
        val base = if (night) Color(0xFF080D18).copy(alpha = 0.84f) else Color.White.copy(alpha = 0.76f)
        return tint.copy(alpha = if (night) 0.085f else 0.075f).compositeOver(base)
    }

    fun chatSecondary(night: Boolean, palette: String): Color =
        inkPrimary(night, palette).copy(alpha = 0.84f)

    fun chatWell(night: Boolean, palette: String = "mint"): Color =
        if (night) Color.White.copy(alpha = 0.085f) else inkPrimary(false, palette).copy(alpha = 0.075f)

    fun glassCard(nightMode: Boolean): Color =
        if (nightMode) Color(0xFF0A101D).copy(alpha = 0.48f) else Color.White.copy(alpha = 0.42f)

    fun glassPillIdle(nightMode: Boolean): Color =
        if (nightMode) Color(0xFF0D1422).copy(alpha = 0.46f) else Color.White.copy(alpha = 0.36f)

    fun glassPillActive(nightMode: Boolean): Color =
        if (nightMode) Color(0xFF1A2538).copy(alpha = 0.78f) else Color.White.copy(alpha = 0.78f)

    fun glassInset(nightMode: Boolean): Color =
        if (nightMode) Color(0xFF050810).copy(alpha = 0.54f) else Color.White.copy(alpha = 0.32f)

    fun glassBorder(nightMode: Boolean): Color =
        if (nightMode) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.90f)

    fun glassSheet(nightMode: Boolean, palette: String = "mint"): Color = when {
        nightMode -> Color(0xFF080D17).copy(alpha = 0.86f)
        palette == "cream" -> Color(0xFFFFF8EE).copy(alpha = 0.82f)
        palette == "sky" -> Color(0xFFF0F8FF).copy(alpha = 0.82f)
        else -> Color(0xFFEDFCF7).copy(alpha = 0.82f)
    }

    /**
     * Theme-aware translucent frosted veil for high-radius GPU blurred sheets (e.g. Session Outline v2).
     * Combined with a 28-30dp backdrop Gaussian blur, melts underlying chat text into soft theme-colored mist
     * while guaranteeing >= 7.0:1 primary and >= 4.5:1 secondary readability across all palettes.
     */
    fun frostedSheetTop(nightMode: Boolean, palette: String = "mint"): Color = when {
        nightMode -> Color(0xFF0B1324).copy(alpha = 0.82f)
        palette == "cream" -> Color(0xFFFFF7EC).copy(alpha = 0.81f)
        palette == "sky" -> Color(0xFFEDF6FF).copy(alpha = 0.81f)
        else -> Color(0xFFEAFBF5).copy(alpha = 0.81f)
    }

    fun frostedSheetMid(nightMode: Boolean, palette: String = "mint"): Color = when {
        nightMode -> Color(0xFF070C17).copy(alpha = 0.79f)
        palette == "cream" -> Color(0xFFFDF0DF).copy(alpha = 0.79f)
        palette == "sky" -> Color(0xFFE2F0FF).copy(alpha = 0.79f)
        else -> Color(0xFFDDF7EE).copy(alpha = 0.79f)
    }

    fun frostedSheetBottom(nightMode: Boolean, palette: String = "mint"): Color = when {
        nightMode -> Color(0xFF090F1D).copy(alpha = 0.84f)
        palette == "cream" -> Color(0xFFFFF4E6).copy(alpha = 0.83f)
        palette == "sky" -> Color(0xFFE9F4FF).copy(alpha = 0.83f)
        else -> Color(0xFFE7F9F3).copy(alpha = 0.83f)
    }

    /**
     * Authoritative AGSL organic silk-fold mesh palette specification for all 4 Liquid Glass themes.
     */
    internal fun agslSpec(
        palette: String,
        nightMode: Boolean,
        nightGlowScale: Float = 1.0f
    ): SilkMeshPaletteSpec {
        if (nightMode) {
            return SilkMeshPaletteSpec(
                key = "night",
                nightMode = true,
                baseColor = Color(0xFF02040A),
                anchorPrimary = Color(0xFF1D54C8),     // Deep Cobalt Aurora
                anchorSecondary = Color(0xFF0B8CA6),   // Glacial Cyan
                anchorWarmAccent = Color(0xFF0E7A5C),  // Polar Emerald
                anchorDeepAccent = Color(0xFF2F66D6),  // Starlight Sapphire
                silkSheenColor = Color(0xFF9BD9F8),    // Pale Aurora Filament
                glowScale = nightGlowScale.coerceIn(0.25f, 2.0f)
            )
        }
        return when (palette) {
            "sky" -> SilkMeshPaletteSpec(
                key = "sky",
                nightMode = false,
                baseColor = Color(0xFFC5E1FC),         // Clear Sky Silk
                anchorPrimary = Color(0xFF5EA4FF),     // Luminous Azure
                anchorSecondary = Color(0xFF5ADAF0),   // Glacier Cyan
                anchorWarmAccent = Color(0xFFFFB997),  // Dreamy Apricot-Peach Sunlight
                anchorDeepAccent = Color(0xFF7CA7F5),  // Soft Periwinkle Horizon
                silkSheenColor = Color(0xFFF6FAFF)     // Skylight Pearl
            )
            "cream" -> SilkMeshPaletteSpec(
                key = "cream",
                nightMode = false,
                baseColor = Color(0xFFF8E0C5),         // Warm Porcelain Silk
                anchorPrimary = Color(0xFFFBA55D),     // Sunlit Apricot
                anchorSecondary = Color(0xFFF89BA9),   // Soft Rose Blush
                anchorWarmAccent = Color(0xFFFCD26A),  // Golden Honey Glow
                anchorDeepAccent = Color(0xFFEDAD84),  // Warm Sand Terracotta
                silkSheenColor = Color(0xFFFFFCF6)     // Ivory Porcelain Sheen
            )
            else -> SilkMeshPaletteSpec(
                key = "mint",
                nightMode = false,
                baseColor = Color(0xFFBBEEDC),         // Morning Dew Mint
                anchorPrimary = Color(0xFF42C799),     // Glacial Emerald
                anchorSecondary = Color(0xFF4AD2E4),   // Aqua Mist
                anchorWarmAccent = Color(0xFF9CF3C2),  // Spring Celadon
                anchorDeepAccent = Color(0xFF6BBEE2),  // Soft Lagoon Blue
                silkSheenColor = Color(0xFFF3FDF9)     // Dew Pearl
            )
        }
    }

    /**
     * Authoritative sculpted fluid light-field specification for Canvas fallback & edge atmosphere feathering.
     */
    internal fun backdropSpec(
        palette: String,
        nightMode: Boolean,
        nightGlowScale: Float = 1.0f
    ): BackdropPaletteSpec {
        if (nightMode) {
            fun g(alpha: Float) = (alpha * nightGlowScale).coerceIn(0f, 0.82f)
            return BackdropPaletteSpec(
                key = "night",
                nightMode = true,
                baseGradient = listOf(
                    Color(0xFF02040A),
                    Color(0xFF070F20),
                    Color(0xFF02050B)
                ),
                orbs = listOf(
                    BackdropOrbSpec(Color(0xFF2563EB).copy(alpha = g(0.30f)), 0.12f, 0.14f, 0.50f),
                    BackdropOrbSpec(Color(0xFF06B6D4).copy(alpha = g(0.26f)), 0.92f, 0.36f, 0.46f),
                    BackdropOrbSpec(Color(0xFF10B981).copy(alpha = g(0.20f)), 0.82f, 0.80f, 0.44f),
                    BackdropOrbSpec(Color(0xFF3B82F6).copy(alpha = g(0.24f)), 0.16f, 0.84f, 0.48f)
                ),
                ribbons = listOf(
                    BackdropSilkRibbonSpec(
                        haloColors = listOf(
                            Color.Transparent,
                            Color(0xFF2563EB).copy(alpha = g(0.24f)),
                            Color(0xFF22D3EE).copy(alpha = g(0.28f)),
                            Color(0xFF38BDF8).copy(alpha = g(0.18f)),
                            Color.Transparent
                        ),
                        coreColors = listOf(
                            Color.Transparent,
                            Color(0xFF93C5FD).copy(alpha = g(0.36f)),
                            Color(0xFFE0F9FF).copy(alpha = g(0.52f)),
                            Color(0xFF67E8F9).copy(alpha = g(0.32f)),
                            Color.Transparent
                        ),
                        haloWidthDp = 46f,
                        innerGlowWidthDp = 16f,
                        coreWidthDp = 3.2f,
                        startX = -0.14f, startY = 0.24f,
                        c1X = 0.26f, c1Y = 0.08f,
                        c2X = 0.70f, c2Y = 0.40f,
                        endX = 1.14f, endY = 0.18f
                    ),
                    BackdropSilkRibbonSpec(
                        haloColors = listOf(
                            Color.Transparent,
                            Color(0xFF3B82F6).copy(alpha = g(0.20f)),
                            Color(0xFF10B981).copy(alpha = g(0.22f)),
                            Color(0xFF38BDF8).copy(alpha = g(0.20f)),
                            Color.Transparent
                        ),
                        coreColors = listOf(
                            Color.Transparent,
                            Color(0xFF93C5FD).copy(alpha = g(0.28f)),
                            Color(0xFFA7F3D0).copy(alpha = g(0.42f)),
                            Color(0xFFA5F3FC).copy(alpha = g(0.28f)),
                            Color.Transparent
                        ),
                        haloWidthDp = 40f,
                        innerGlowWidthDp = 14f,
                        coreWidthDp = 2.6f,
                        startX = -0.10f, startY = 0.76f,
                        c1X = 0.34f, c1Y = 0.56f,
                        c2X = 0.72f, c2Y = 0.88f,
                        endX = 1.12f, endY = 0.62f
                    )
                ),
                edgeAtmosphereTop = Color(0xFF030712),
                edgeAtmosphereBottom = Color(0xFF02050C)
            )
        }

        return when (palette) {
            "sky" -> BackdropPaletteSpec(
                key = "sky",
                nightMode = false,
                baseGradient = listOf(
                    Color(0xFF9ECBF8),
                    Color(0xFFDCEEFF),
                    Color(0xFF8EB9F2)
                ),
                orbs = listOf(
                    BackdropOrbSpec(Color(0xFF2B84FF).copy(alpha = 0.48f), 0.12f, 0.12f, 0.56f),
                    BackdropOrbSpec(Color(0xFF22D3EE).copy(alpha = 0.44f), 0.90f, 0.28f, 0.50f),
                    BackdropOrbSpec(Color(0xFFFF9E6D).copy(alpha = 0.48f), 0.86f, 0.56f, 0.46f),
                    BackdropOrbSpec(Color(0xFF3B6CE8).copy(alpha = 0.38f), 0.16f, 0.80f, 0.54f),
                    BackdropOrbSpec(Color(0xFFFFFFFF).copy(alpha = 0.50f), 0.44f, 0.34f, 0.36f)
                ),
                ribbons = listOf(
                    BackdropSilkRibbonSpec(
                        haloColors = listOf(
                            Color.Transparent,
                            Color(0xFF2563EB).copy(alpha = 0.34f),
                            Color(0xFF22D3EE).copy(alpha = 0.42f),
                            Color(0xFFFF9E6D).copy(alpha = 0.32f),
                            Color.Transparent
                        ),
                        coreColors = listOf(
                            Color.Transparent,
                            Color(0xFFE0F2FE).copy(alpha = 0.68f),
                            Color.White.copy(alpha = 0.86f),
                            Color(0xFFFFEDD5).copy(alpha = 0.64f),
                            Color.Transparent
                        ),
                        haloWidthDp = 62f,
                        innerGlowWidthDp = 24f,
                        coreWidthDp = 4.2f,
                        startX = -0.12f, startY = 0.28f,
                        c1X = 0.28f, c1Y = 0.08f,
                        c2X = 0.68f, c2Y = 0.46f,
                        endX = 1.14f, endY = 0.20f
                    ),
                    BackdropSilkRibbonSpec(
                        haloColors = listOf(
                            Color.Transparent,
                            Color(0xFF3B82F6).copy(alpha = 0.30f),
                            Color(0xFF38BDF8).copy(alpha = 0.38f),
                            Color(0xFF67E8F9).copy(alpha = 0.32f),
                            Color.Transparent
                        ),
                        coreColors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = 0.56f),
                            Color.White.copy(alpha = 0.78f),
                            Color(0xFFE0F2FE).copy(alpha = 0.54f),
                            Color.Transparent
                        ),
                        haloWidthDp = 50f,
                        innerGlowWidthDp = 18f,
                        coreWidthDp = 3.2f,
                        startX = -0.10f, startY = 0.78f,
                        c1X = 0.34f, c1Y = 0.58f,
                        c2X = 0.72f, c2Y = 0.90f,
                        endX = 1.12f, endY = 0.64f
                    )
                ),
                edgeAtmosphereTop = Color(0xFFB1D6FA),
                edgeAtmosphereBottom = Color(0xFFA4CCF5)
            )
            "cream" -> BackdropPaletteSpec(
                key = "cream",
                nightMode = false,
                baseGradient = listOf(
                    Color(0xFFF3CA9F),
                    Color(0xFFFDECD6),
                    Color(0xFFE7B28A)
                ),
                orbs = listOf(
                    BackdropOrbSpec(Color(0xFFFB923C).copy(alpha = 0.46f), 0.84f, 0.16f, 0.54f),
                    BackdropOrbSpec(Color(0xFFFB7185).copy(alpha = 0.38f), 0.12f, 0.44f, 0.50f),
                    BackdropOrbSpec(Color(0xFFFBBF24).copy(alpha = 0.48f), 0.78f, 0.80f, 0.52f),
                    BackdropOrbSpec(Color(0xFFEA7A47).copy(alpha = 0.36f), 0.18f, 0.84f, 0.48f),
                    BackdropOrbSpec(Color(0xFFFFFCF5).copy(alpha = 0.54f), 0.46f, 0.34f, 0.38f)
                ),
                ribbons = listOf(
                    BackdropSilkRibbonSpec(
                        haloColors = listOf(
                            Color.Transparent,
                            Color(0xFFF97316).copy(alpha = 0.30f),
                            Color(0xFFFBBF24).copy(alpha = 0.40f),
                            Color(0xFFF472B6).copy(alpha = 0.28f),
                            Color.Transparent
                        ),
                        coreColors = listOf(
                            Color.Transparent,
                            Color(0xFFFFF7ED).copy(alpha = 0.68f),
                            Color.White.copy(alpha = 0.86f),
                            Color(0xFFFFE4E6).copy(alpha = 0.62f),
                            Color.Transparent
                        ),
                        haloWidthDp = 60f,
                        innerGlowWidthDp = 22f,
                        coreWidthDp = 4.0f,
                        startX = -0.12f, startY = 0.26f,
                        c1X = 0.30f, c1Y = 0.10f,
                        c2X = 0.68f, c2Y = 0.46f,
                        endX = 1.14f, endY = 0.22f
                    ),
                    BackdropSilkRibbonSpec(
                        haloColors = listOf(
                            Color.Transparent,
                            Color(0xFFFB7185).copy(alpha = 0.26f),
                            Color(0xFFF59E0B).copy(alpha = 0.34f),
                            Color(0xFFFDBA74).copy(alpha = 0.34f),
                            Color.Transparent
                        ),
                        coreColors = listOf(
                            Color.Transparent,
                            Color(0xFFFFFBEB).copy(alpha = 0.56f),
                            Color.White.copy(alpha = 0.76f),
                            Color(0xFFFFEDD5).copy(alpha = 0.52f),
                            Color.Transparent
                        ),
                        haloWidthDp = 48f,
                        innerGlowWidthDp = 18f,
                        coreWidthDp = 3.0f,
                        startX = -0.10f, startY = 0.76f,
                        c1X = 0.32f, c1Y = 0.56f,
                        c2X = 0.72f, c2Y = 0.88f,
                        endX = 1.12f, endY = 0.64f
                    )
                ),
                edgeAtmosphereTop = Color(0xFFF6D7B5),
                edgeAtmosphereBottom = Color(0xFFEDC19B)
            )
            else -> BackdropPaletteSpec(
                key = "mint",
                nightMode = false,
                baseGradient = listOf(
                    Color(0xFF95DFC8),
                    Color(0xFFD6F6EB),
                    Color(0xFF83C8DC)
                ),
                orbs = listOf(
                    BackdropOrbSpec(Color(0xFF10B981).copy(alpha = 0.44f), 0.14f, 0.14f, 0.54f),
                    BackdropOrbSpec(Color(0xFF06B6D4).copy(alpha = 0.44f), 0.90f, 0.32f, 0.50f),
                    BackdropOrbSpec(Color(0xFF86EFAC).copy(alpha = 0.50f), 0.78f, 0.62f, 0.44f),
                    BackdropOrbSpec(Color(0xFF259CEB).copy(alpha = 0.38f), 0.16f, 0.80f, 0.52f),
                    BackdropOrbSpec(Color(0xFFFFFFFF).copy(alpha = 0.48f), 0.44f, 0.36f, 0.36f)
                ),
                ribbons = listOf(
                    BackdropSilkRibbonSpec(
                        haloColors = listOf(
                            Color.Transparent,
                            Color(0xFF0D9488).copy(alpha = 0.32f),
                            Color(0xFF22D3EE).copy(alpha = 0.40f),
                            Color(0xFF34D399).copy(alpha = 0.34f),
                            Color.Transparent
                        ),
                        coreColors = listOf(
                            Color.Transparent,
                            Color(0xFFD1FAE5).copy(alpha = 0.66f),
                            Color.White.copy(alpha = 0.84f),
                            Color(0xFFCFFAFE).copy(alpha = 0.64f),
                            Color.Transparent
                        ),
                        haloWidthDp = 60f,
                        innerGlowWidthDp = 22f,
                        coreWidthDp = 4.0f,
                        startX = -0.12f, startY = 0.28f,
                        c1X = 0.28f, c1Y = 0.10f,
                        c2X = 0.68f, c2Y = 0.46f,
                        endX = 1.14f, endY = 0.22f
                    ),
                    BackdropSilkRibbonSpec(
                        haloColors = listOf(
                            Color.Transparent,
                            Color(0xFF0284C7).copy(alpha = 0.28f),
                            Color(0xFF14B8A6).copy(alpha = 0.36f),
                            Color(0xFF38BDF8).copy(alpha = 0.32f),
                            Color.Transparent
                        ),
                        coreColors = listOf(
                            Color.Transparent,
                            Color(0xFFE0F2FE).copy(alpha = 0.56f),
                            Color.White.copy(alpha = 0.76f),
                            Color(0xFFD1FAE5).copy(alpha = 0.54f),
                            Color.Transparent
                        ),
                        haloWidthDp = 48f,
                        innerGlowWidthDp = 18f,
                        coreWidthDp = 3.0f,
                        startX = -0.10f, startY = 0.78f,
                        c1X = 0.34f, c1Y = 0.58f,
                        c2X = 0.72f, c2Y = 0.90f,
                        endX = 1.12f, endY = 0.64f
                    )
                ),
                edgeAtmosphereTop = Color(0xFFA4E5D0),
                edgeAtmosphereBottom = Color(0xFF93D4E4)
            )
        }
    }

    /**
     * Authoritative static Backdrop Light Rig specification for all 4 themes (mint / sky / cream / night).
     * Pairs an oblique top-left key skylight with a restrained lower-right diagonal theme depth glow
     * and upper-right counter-fill so foreground Liquid Glass islands and gems refract rich optical depth.
     */
    internal fun lightRigSpec(
        palette: String,
        nightMode: Boolean,
        nightGlowScale: Float = 1.0f
    ): BackdropLightRigSpec {
        if (nightMode) {
            val g = nightGlowScale.coerceIn(0.25f, 2.0f)
            return BackdropLightRigSpec(
                key = "night",
                nightMode = true,
                keyLightColor = Color(0xFF4B89FF),
                keyLightCenterX = 0.14f,
                keyLightCenterY = 0.12f,
                keyLightRadiusFraction = 0.62f,
                keyLightIntensity = (0.16f * g).coerceIn(0.04f, 0.22f),
                fillLightColor = Color(0xFF06B6D4),
                fillLightCenterX = 0.84f,
                fillLightCenterY = 0.28f,
                fillLightRadiusFraction = 0.50f,
                fillLightIntensity = (0.11f * g).coerceIn(0.03f, 0.16f),
                diagonalAccentColor = Color(0xFF10B981),
                diagonalAccentCenterX = 0.86f,
                diagonalAccentCenterY = 0.84f,
                diagonalAccentRadiusFraction = 0.56f,
                diagonalAccentIntensity = (0.14f * g).coerceIn(0.04f, 0.20f)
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

    // Legacy alias methods retained so all existing dialogs & tests stay 100% source-compatible
    fun paperCard(nightMode: Boolean): Color = glassCard(nightMode)
    fun paperSubtle(nightMode: Boolean): Color = glassInset(nightMode)
    fun paperBorder(nightMode: Boolean): Color = glassBorder(nightMode)

    fun pastelWash(accent: Color, nightMode: Boolean): Color =
        if (nightMode) Color(0xFF171A24).lerpToward(accent, 0.14f)
        else Color.White.copy(alpha = 0.76f).lerpToward(accent, 0.06f)

    private fun Color.lerpToward(other: Color, t: Float): Color = Color(
        red = red + (other.red - red) * t,
        green = green + (other.green - green) * t,
        blue = blue + (other.blue - blue) * t,
        alpha = alpha
    )

    fun hueForKey(key: String): Color {
        val k = key.lowercase()
        return when {
            "agent-pocket" in k -> Color(0xFF1A6CF0)
            "agy" in k || "antigravity" in k -> Antigravity
            "codex" in k -> Codex
            else -> BubbleHues[kotlin.math.abs(k.hashCode()) % BubbleHues.size]
        }
    }

    fun agentColor(agent: String): Color = when (agent) {
        "antigravity" -> Antigravity
        "aistudio" -> Color(0xFF3B82F6)
        "apm" -> Apm
        else -> Codex
    }

    fun agentLabel(agent: String): String = when (agent) {
        "antigravity" -> "Antigravity"
        "aistudio" -> "AI Studio"
        "apm" -> "APM"
        else -> "Codex"
    }

    @StringRes
    fun agentLabelRes(agent: String): Int = when (agent) {
        "antigravity" -> R.string.settings_agent_antigravity
        "aistudio" -> R.string.settings_agent_aistudio
        "apm" -> R.string.settings_agent_apm
        else -> R.string.settings_agent_codex
    }

    fun statusLabel(s: String): String = when (s) {
        "running" -> "运行中"
        "unknown" -> "状态待同步"
        "waiting" -> "等待中"
        "accepted" -> "已到 PC"
        "queued" -> "等待发送"
        "applied" -> "窗口接手"
        "uncertain" -> "结果待核对"
        "cancelled" -> "已撤回"
        "rejected", "error" -> "异常"
        "done", "verified", "completed" -> "已完成"
        else -> "空闲"
    }

    @StringRes
    fun statusLabelRes(s: String): Int = when (s) {
        "running" -> R.string.status_running
        "unknown" -> R.string.settings_status_syncing
        "waiting" -> R.string.status_waiting
        "accepted" -> R.string.settings_status_accepted
        "queued" -> R.string.settings_status_queued
        "applied" -> R.string.settings_status_applied
        "uncertain" -> R.string.settings_status_uncertain
        "cancelled" -> R.string.settings_status_cancelled
        "rejected", "error" -> R.string.status_error
        "done", "verified", "completed" -> R.string.settings_status_completed
        else -> R.string.status_idle
    }
}

private fun buildLightScheme(palette: String) = lightColorScheme(
    primary = DreamColors.themeAccent(palette, false),
    onPrimary = Color.White,
    primaryContainer = when (palette) {
        "sky" -> Color(0xFFDCEBFF)
        "cream" -> Color(0xFFFCE5D8)
        else -> Color(0xFFD6F2E8)
    },
    onPrimaryContainer = DreamColors.inkPrimary(false, palette),
    secondary = Color(0xFF475569),
    secondaryContainer = Color(0xFFEDF2F7),
    onSecondaryContainer = DreamColors.inkPrimary(false, palette),
    background = when (palette) {
        "sky" -> Color(0xFFBBD9FA)
        "cream" -> Color(0xFFF6DFC3)
        else -> Color(0xFFB3E8D8)
    },
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFF1F5F9),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF8FAFC),
    surfaceContainer = Color(0xFFF1F5F9),
    surfaceContainerHigh = Color(0xFFE9EFF5),
    surfaceContainerHighest = Color(0xFFE2E8F0),
    outline = Color(0xFF94A3B8),
    outlineVariant = Color(0xFFCBD5E1),
    onBackground = DreamColors.inkPrimary(false, palette),
    onSurface = DreamColors.inkPrimary(false, palette),
    onSurfaceVariant = DreamColors.inkSecondary(false, palette),
)

private val DarkCarbonScheme = darkColorScheme(
    primary = Color(0xFF60A5FA),
    onPrimary = Color(0xFF040D1A),
    primaryContainer = Color(0xFF132238),
    onPrimaryContainer = Color(0xFFEFF6FF),
    secondary = Color(0xFF8A96AA),
    onSecondary = Color(0xFF080C12),
    secondaryContainer = Color(0xFF141822),
    onSecondaryContainer = Color(0xFFF1F5F9),
    background = Color(0xFF020305),
    surface = Color(0xFF090B10),
    surfaceVariant = Color(0xFF121620),
    surfaceContainerLowest = Color(0xFF030407),
    surfaceContainerLow = Color(0xFF080A0F),
    surfaceContainer = Color(0xFF0D1017),
    surfaceContainerHigh = Color(0xFF141822),
    surfaceContainerHighest = Color(0xFF1C212E),
    outline = Color(0xFF475063),
    outlineVariant = Color(0xFF1F2533),
    onBackground = Color(0xFFF3F6FA),
    onSurface = Color(0xFFF3F6FA),
    onSurfaceVariant = Color(0xFFA6B1C4),
)

val LocalThemePalette = androidx.compose.runtime.staticCompositionLocalOf { "mint" }

@Composable
fun AgentPocketTheme(
    nightMode: Boolean,
    palette: String = "mint",
    content: @Composable () -> Unit
) {
    val target = if (nightMode) DarkCarbonScheme else buildLightScheme(palette)
    val spec = tween<Color>(durationMillis = 220, easing = FastOutSlowInEasing)
    val scheme = target.copy(
        primary = animateColorAsState(target.primary, spec, label = "scheme_primary").value,
        background = animateColorAsState(target.background, spec, label = "scheme_bg").value,
        surface = animateColorAsState(target.surface, spec, label = "scheme_surface").value,
        surfaceVariant = animateColorAsState(target.surfaceVariant, spec, label = "scheme_surface_var").value,
        onBackground = animateColorAsState(target.onBackground, spec, label = "scheme_on_bg").value,
        onSurface = animateColorAsState(target.onSurface, spec, label = "scheme_on_surface").value,
        onSurfaceVariant = animateColorAsState(target.onSurfaceVariant, spec, label = "scheme_on_surface_var").value
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalContentColor provides scheme.onBackground,
            LocalThemePalette provides palette
        ) {
            content()
        }
    }
}

/**
 * Zero-Idle-GPU Static Organic Silk-Fold Backdrop (ISS-112):
 * - Android 13+ (API >= 33): single-frame cached AGSL [RuntimeShader] domain-warped organic silk-fold
 *   mesh with 4 luminous anchors, dual satin caustic folds, and TPDF IGN micro-dithering (`±1.5 / 255.0`).
 * - Pre-Android 13 / JVM tests / shader fallback: seamless high-precision Canvas fluid + silk ribbon renderer.
 */
@Composable
fun DreamyStaticBackdrop(
    nightMode: Boolean,
    palette: String = "mint",
    modifier: Modifier = Modifier
) {
    val glowScale = LocalUiConfig.current.nightGlowScale
    val fallbackSpec = remember(palette, nightMode, glowScale) {
        DreamColors.backdropSpec(palette = palette, nightMode = nightMode, nightGlowScale = glowScale)
    }
    val lightRig = remember(palette, nightMode, glowScale) {
        DreamColors.lightRigSpec(palette = palette, nightMode = nightMode, nightGlowScale = glowScale)
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val agslSpec = remember(palette, nightMode, glowScale) {
            DreamColors.agslSpec(palette = palette, nightMode = nightMode, nightGlowScale = glowScale)
        }
        val shader = remember { SilkMeshBackdropShader.createShaderOrNull() }
        if (shader != null) {
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val brush = SilkMeshBackdropShader.buildBrushOrNull(
                            shader = shader,
                            widthPx = size.width,
                            heightPx = size.height,
                            spec = agslSpec
                        )
                        onDrawBehind {
                            if (brush != null) {
                                drawRect(brush = brush)
                            } else {
                                drawFallbackCanvasBackdrop(fallbackSpec, lightRig)
                            }
                        }
                    }
            )
            return
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        drawFallbackCanvasBackdrop(fallbackSpec, lightRig)
    }
}

private fun DrawScope.drawFallbackCanvasBackdrop(
    spec: BackdropPaletteSpec,
    lightRig: BackdropLightRigSpec
) {
    val w = size.width
    val h = size.height
    val maxDim = maxOf(w, h)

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
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    orb.color,
                    orb.color.copy(alpha = orb.color.alpha * 0.36f),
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
            lightRig.fillLightColor.copy(alpha = lightRig.fillLightIntensity)
        ),
        Triple(
            Offset(w * lightRig.diagonalAccentCenterX, h * lightRig.diagonalAccentCenterY),
            maxDim * lightRig.diagonalAccentRadiusFraction,
            lightRig.diagonalAccentColor.copy(alpha = lightRig.diagonalAccentIntensity)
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

    // 3. Sculpted curved silk light ribbons
    spec.ribbons.forEach { ribbon ->
        val ribbonPath = Path().apply {
            moveTo(w * ribbon.startX, h * ribbon.startY)
            cubicTo(
                w * ribbon.c1X, h * ribbon.c1Y,
                w * ribbon.c2X, h * ribbon.c2Y,
                w * ribbon.endX, h * ribbon.endY
            )
        }
        val haloBrush = Brush.horizontalGradient(colors = ribbon.haloColors)
        val coreBrush = Brush.horizontalGradient(colors = ribbon.coreColors)

        drawPath(
            path = ribbonPath,
            brush = haloBrush,
            style = Stroke(width = ribbon.haloWidthDp.dp.toPx(), cap = StrokeCap.Round)
        )
        drawPath(
            path = ribbonPath,
            brush = haloBrush,
            style = Stroke(width = ribbon.innerGlowWidthDp.dp.toPx(), cap = StrokeCap.Round)
        )
        drawPath(
            path = ribbonPath,
            brush = coreBrush,
            style = Stroke(width = ribbon.coreWidthDp.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}
