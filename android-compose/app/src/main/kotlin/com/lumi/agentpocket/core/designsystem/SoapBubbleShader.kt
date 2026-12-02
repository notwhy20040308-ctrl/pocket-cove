package com.lumi.agentpocket

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import org.intellij.lang.annotations.Language

/**
 * Ultra-Pure Airy Blown Soap-Bubble AGSL Shader (Android 13+, v0.8).
 * - Single-pass, zero offscreen buffers, zero Gaussian blur, cached per bubble (<1% GPU).
 * - 98% crystal-clear see-through center so the open sky / starlight flows effortlessly through.
 * - Soft curved crescent skylight reflection hugging the spherical upper-left contour (no blocky window grid).
 * - Delicate pastel pink / baby-cyan / moonlight-lavender thin-film Fresnel interference concentrated on the rim.
 * - Organic surface-tension wobble driven by `uImpulse` on swap / press release.
 */
object SoapBubbleShader {
    @Language("AGSL")
    private const val SOAP_BUBBLE_AGSL = """
        uniform float2 uSize;
        uniform float uTime;
        uniform float uSeed;
        uniform float4 uTint;
        uniform float uNight;
        uniform float uHero;
        uniform float uImpulse;

        // Delicate high-value pastel soap-film interference (soft baby-cyan, rose-pink, pearl-lavender)
        float3 pastelSoapSpectrum(float phase) {
            float3 c = 0.5 + 0.5 * cos(phase + float3(0.0, 2.05, 4.15));
            // Luminous airy pastel iridescence with gentle pink-cyan clarity
            float3 pastel = mix(float3(0.95, 0.98, 1.0), c, 0.68);
            return clamp(pastel, 0.0, 1.0);
        }

        // Smooth angular distance wrapping across [-PI, PI]
        float angDiff(float a, float b) {
            float d = a - b;
            return abs(atan(sin(d), cos(d)));
        }

        half4 main(float2 fragCoord) {
            float2 uv = (fragCoord / uSize) * 2.0 - 1.0;
            float angle = atan(uv.y, uv.x);

            // Delicate living surface-tension wobble (subtle at rest, soft liquid ripple on swap/tap impulse)
            float imp = clamp(uImpulse, 0.0, 1.0);
            float wAmp = mix(0.008, 0.006, uHero) + 0.026 * imp;
            float wobble = 1.0
                + wAmp * sin(2.0 * angle + uTime * (1.25 + 3.2 * imp) + uSeed)
                + (wAmp * 0.45) * cos(3.0 * angle - uTime * (0.95 + 2.4 * imp) + uSeed * 1.7);

            // Leave a clean 6% margin so soft outer meniscus glow never clips
            float2 p = uv / (0.92 * wobble);
            float r2 = dot(p, p);

            if (r2 >= 1.0) {
                float rOut = sqrt(r2);
                float glow = pow(max(0.0, 1.0 - smoothstep(1.0, 1.065, rOut)), 2.2) * mix(0.14, 0.24, uNight);
                if (glow <= 0.001) return half4(0.0);
                float3 gCol = mix(float3(0.92, 0.97, 1.0), uTint.rgb, 0.22);
                return half4(gCol * glow, glow);
            }

            float r = sqrt(r2);
            float edgeAA = 1.0 - smoothstep(0.980, 1.0, r);

            // 3D spherical normal
            float nz = sqrt(max(0.0005, 1.0 - r2));

            // Steep physical Fresnel curves: crystal clear center, luminous gossamer edge
            float fresnelBody = pow(1.0 - nz, 3.6);
            float fresnelEdge = pow(1.0 - nz, 6.8);
            float meniscus = smoothstep(0.925, 0.982, r) * (1.0 - smoothstep(0.988, 1.0, r));

            // Gentle laminar thin-film thickness flow (silky slow drift, never chaotic tie-dye)
            float t = uTime * 0.24;
            float flow = 0.55 * sin(p.x * 2.1 + p.y * 1.4 + t + uSeed)
                + 0.35 * cos(p.y * 2.5 - p.x * 1.3 - t * 0.8 + uSeed * 1.3)
                + 0.25 * (p.y * 0.5 + 0.5);
            float phase = 3.2 + flow * 2.45 + (1.0 - nz) * 2.2;
            float3 irid = pastelSoapSpectrum(phase);

            // Whisper of identity hue harmonized into the pastel pink-cyan film
            float3 pastelTint = mix(float3(0.92, 0.96, 1.0), uTint.rgb, 0.45);
            float3 filmCol = mix(irid, pastelTint, 0.20);

            // === CURVED CRESCENT SKYLIGHT REFLECTIONS (zero square window grid!) ===
            float ang = atan(p.y, p.x);

            // 1. Primary upper-left curved sky crescent hugging the sphere curvature
            float dPrimary = angDiff(ang, -2.32); // -133 deg (upper-left)
            float primaryArc = smoothstep(0.68, 0.14, dPrimary);
            float primaryBand = smoothstep(0.69, 0.80, r) * (1.0 - smoothstep(0.84, 0.93, r));
            // Taper thickness naturally toward arc tips like a real crescent
            float primaryCrescent = primaryArc * primaryBand * (0.45 + 0.55 * primaryArc);

            // 2. Soft broad sky-veil glow gently kissing the upper-left dome
            float upperDomeVeil = smoothstep(0.75, 0.0, length(p - float2(-0.34, -0.36))) * 0.10;

            // 3. Crisp tiny pinpoint specular dewdrop glint beside the crescent
            float dotSpec1 = smoothstep(0.056, 0.012, length(p - float2(-0.56, -0.42)));
            float dotSpec2 = smoothstep(0.030, 0.008, length(p - float2(-0.37, -0.66)));

            // 4. Delicate lower-right inverted secondary crescent (internal sky bounce)
            float dSecondary = angDiff(ang, 0.80); // +46 deg (lower-right)
            float secArc = smoothstep(0.74, 0.18, dSecondary);
            float secBand = smoothstep(0.76, 0.86, r) * (1.0 - smoothstep(0.90, 0.965, r));
            float secCrescent = secArc * secBand;

            // 5. Ultra-faint diagonal iridescence ribbon near rim (keeps center 98% pure air!)
            float rimRibbon = smoothstep(0.45, 0.95, r) * fresnelBody;

            // Compose airy color
            float3 col = filmCol;
            // Pure luminous pearl-white crescent & pinpoint highlights
            float whiteSpec = clamp(primaryCrescent * 0.94 + dotSpec1 * 1.0 + dotSpec2 * 0.88 + upperDomeVeil * 0.7, 0.0, 1.0);
            col = mix(col, float3(1.0, 1.0, 1.0), whiteSpec);

            // Soft pastel bounce on lower-right
            float3 bounceCol = mix(irid, float3(1.0, 0.96, 0.99), 0.52);
            col = mix(col, bounceCol, clamp(secCrescent * 0.72, 0.0, 1.0));

            // Razor-thin pearlescent white-pastel outer meniscus rim
            float3 rimCol = mix(irid, float3(1.0, 1.0, 1.0), 0.62);
            col = mix(col, rimCol, clamp(meniscus * 0.92 + fresnelEdge * 0.55, 0.0, 1.0));

            // Crystal-clear airy transparency: center is ~98% transparent air, rim & crescents gleam cleanly!
            float bodyAlpha = mix(0.012, 0.026, uNight)
                + 0.40 * rimRibbon
                + 0.42 * fresnelEdge
                + 0.48 * meniscus;
            float specAlpha = primaryCrescent * 0.88
                + dotSpec1 * 0.94
                + dotSpec2 * 0.76
                + upperDomeVeil
                + secCrescent * 0.46;

            float alpha = clamp(bodyAlpha + specAlpha, 0.0, 0.96) * edgeAA;
            return half4(col * alpha, alpha);
        }
    """

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun createShader(): RuntimeShader = RuntimeShader(SOAP_BUBBLE_AGSL)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun updateBrush(
        shader: RuntimeShader,
        widthPx: Float,
        heightPx: Float,
        timeSec: Float,
        seed: Float,
        tint: Color,
        nightMode: Boolean,
        isHero: Boolean,
        impulse: Float = 0f
    ): ShaderBrush {
        shader.setFloatUniform("uSize", widthPx.coerceAtLeast(1f), heightPx.coerceAtLeast(1f))
        shader.setFloatUniform("uTime", timeSec)
        shader.setFloatUniform("uSeed", seed)
        shader.setFloatUniform("uTint", tint.red, tint.green, tint.blue, tint.alpha)
        shader.setFloatUniform("uNight", if (nightMode) 1f else 0f)
        shader.setFloatUniform("uHero", if (isHero) 1f else 0f)
        shader.setFloatUniform("uImpulse", impulse.coerceIn(0f, 1f))
        return ShaderBrush(shader)
    }
}
