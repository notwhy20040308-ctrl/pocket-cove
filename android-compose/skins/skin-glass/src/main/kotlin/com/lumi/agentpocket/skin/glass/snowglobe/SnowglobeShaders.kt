package com.lumi.agentpocket.skin.glass.snowglobe
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ShaderBrush
import com.lumi.agentpocket.skin.glass.surface.BoundedGlassShaderPool

/**
 * Pure-code AGSL GPU shaders for the seasonal Crystal Snowglobe Glass theme (`palette == "snowglobe"`):
 * 1. [SnowglobeAtmosphereShader]: Living winter crystal dome paired with real volumetric warm
 *    Christmas light sources (candlelight hearth glow, cranberry lantern warmth, sunlit golden rays).
 * 2. [FrozenGlassIceShader]: Asymmetric directional Voronoi frost creep (freezing naturally from
 *    1-2 windward sides/corners per card instead of a uniform 4-edge box) paired with warm golden
 *    Christmas candlelight kissing the opposite clear glass rim.
 */
public class CompiledAgslShader(
    val shader: Any,
    val hasSize: Boolean,
    val hasTime: Boolean,
    val hasNight: Boolean,
    val hasRadius: Boolean,
    val hasDensity: Boolean,
    val hasIntensity: Boolean,
    val hasSeed: Boolean,
    val hasMode: Boolean,
    val hasSnowLip: Boolean,
    val hasParam0: Boolean,
    val hasParam1: Boolean,
    val hasSurfaceRole: Boolean = false,
    val hasInteraction: Boolean = false,
    val hasResizeVel: Boolean = false,
    internal val cachedBrush: ShaderBrush? = null,
) {
    companion object {
        fun compileOrNull(source: String): CompiledAgslShader? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
            val runtimeShader = runCatching { RuntimeShader(source) }.getOrNull() ?: return null
            fun hasUniform(name: String): Boolean = Regex("\\buniform\\s+\\w+\\s+$name\\b").containsMatchIn(source)
            return CompiledAgslShader(
                shader = runtimeShader,
                hasSize = hasUniform("uSize"),
                hasTime = hasUniform("uTime"),
                hasNight = hasUniform("uNight"),
                hasRadius = hasUniform("uRadius"),
                hasDensity = hasUniform("uDensity"),
                hasIntensity = hasUniform("uIntensity"),
                hasSeed = hasUniform("uSeed"),
                hasMode = hasUniform("uMode"),
                hasSnowLip = hasUniform("uSnowLip"),
                hasParam0 = hasUniform("uParam0"),
                hasParam1 = hasUniform("uParam1"),
                hasSurfaceRole = hasUniform("uSurfaceRole"),
                hasInteraction = hasUniform("uInteraction"),
                hasResizeVel = hasUniform("uResizeVel"),
                cachedBrush = ShaderBrush(runtimeShader),
            )
        }
    }
}

public object SnowglobeAtmosphereShader {
    public const val SOURCE: String = """
        uniform float2 uSize;
        uniform float uTime;
        uniform float uNight;

        float ign(float2 p) {
            return fract(52.9829189 * fract(dot(p, float2(0.06711056, 0.00583715))));
        }

        half4 main(float2 fragCoord) {
            float2 safeSize = max(uSize, float2(1.0, 1.0));
            float2 uv = fragCoord / safeSize;
            float aspect = clamp(safeSize.x / safeSize.y, 0.48, 1.85);
            float2 p = float2((uv.x - 0.5) * aspect, uv.y - 0.5);

            float t = uTime * 0.13;
            float2 w1 = float2(
                sin(p.y * 3.0 + p.x * 1.15 + t),
                cos(p.x * 2.75 - p.y * 1.35 - t * 0.80)
            );
            float2 q = p + 0.22 * w1;
            float2 w2 = float2(
                sin(q.y * 4.0 - q.x * 2.0 + t * 1.15 + 1.05),
                cos(q.x * 3.6 + q.y * 1.85 - t * 0.90 + 0.62)
            );
            float2 s = q + 0.13 * w2;

            float foldA = 0.5 + 0.5 * sin(s.x * 2.85 + s.y * 2.10 + t * 0.65);
            float foldB = 0.5 + 0.5 * cos(s.y * 3.25 - s.x * 1.95 - t * 0.55 + 1.10);

            float wideDamp = mix(1.0, 0.68, smoothstep(0.75, 1.40, aspect));
            float r1 = (uv.y - 0.25) + 0.075 * wideDamp * sin(p.x * 3.1 + s.x * 1.0 + t * 0.9);
            float aurora1 = exp(-(r1 * r1) * 16.0) * wideDamp;

            // Optical crystal-snowglobe spherical glass-dome upper reflection arc
            float2 dome = float2(uv.x - 0.5, (uv.y - 0.50) * 1.06);
            float sr = length(dome);
            float ang = atan(dome.y, dome.x);
            float crescentBroad = exp(-pow((sr - 0.56) / 0.052, 2.0))
                * exp(-pow((ang + 2.12) / 0.60, 2.0))
                * smoothstep(0.46, 0.02, uv.y);
            float crescentCrisp = exp(-pow((sr - 0.565) / 0.015, 2.0))
                * exp(-pow((ang + 2.08) / 0.42, 2.0))
                * smoothstep(0.40, 0.02, uv.y);

            float3 col;
            if (uNight > 0.5) {
                // Airy luminous alpine sapphire crystal-snowglobe twilight (light, clear, festive — never muddy charcoal)
                float3 cTop = float3(0.055, 0.125, 0.255);
                float3 cMid = float3(0.095, 0.205, 0.375);
                float3 cBot = float3(0.115, 0.165, 0.285);
                float t1 = smoothstep(0.0, 0.48, uv.y);
                float t2 = smoothstep(0.48, 1.0, uv.y);
                col = mix(mix(cTop, cMid, t1), cBot, t2);

                // Crisp glacial sky-cyan northern aurora ribbon across upper dome
                col += (aurora1 * foldA * 0.24) * float3(0.32, 0.74, 1.00);
                col += (foldB * smoothstep(0.65, 0.05, uv.y) * 0.08) * float3(0.42, 0.68, 0.98);

                // Clean luminous champagne-gold & rose-pearl Christmas light sources (avoid muddy brown mix)
                float flicker1 = 0.92 + 0.08 * sin(uTime * 1.45) * cos(uTime * 0.63);
                float flicker2 = 0.93 + 0.07 * sin(uTime * 1.12 + 1.8);

                // 1. Bright champagne-gold candlelight glow from lower-right hearth
                float2 hv = (uv - float2(0.76, 0.90)) / float2(0.56, 0.26);
                float2 hc = (uv - float2(0.80, 0.92)) / float2(0.24, 0.13);
                col += (exp(-dot(hv, hv)) * 0.34 * flicker1) * float3(1.00, 0.84, 0.56);
                col += (exp(-dot(hc, hc)) * 0.30 * flicker1) * float3(1.00, 0.94, 0.78);

                // 2. Delicate festive berry-rose lantern shimmer on lower-left
                float2 bv = (uv - float2(0.16, 0.85)) / float2(0.42, 0.22);
                col += (exp(-dot(bv, bv)) * 0.20 * flicker2) * float3(0.98, 0.56, 0.64);

                // 3. Soft sparkling golden wreath aura near upper-right rim
                float2 cv = (uv - float2(0.86, 0.12)) / float2(0.36, 0.17);
                col += (exp(-dot(cv, cv)) * 0.22 * flicker2) * float3(1.00, 0.88, 0.62);

                // Gentle crystal dome specular crescent (minimal vignette so edges stay airy)
                float vig = smoothstep(0.56, 0.94, sr) * 0.14;
                col *= (1.0 - vig);
                col += (crescentBroad * 0.18 + crescentCrisp * 0.28) * float3(0.88, 0.96, 1.00);
            } else {
                // Radiant Nordic crystal-snowglobe winter morning: crisp glacier azure, prism sunbeams & champagne pearl snowlight
                float3 cTop = float3(0.42, 0.72, 0.95);
                float3 cMid = float3(0.74, 0.89, 0.98);
                float3 cBot = float3(0.98, 0.88, 0.78);
                float t1 = smoothstep(0.0, 0.48, uv.y);
                float t2 = smoothstep(0.46, 1.0, uv.y);
                col = mix(mix(cTop, cMid, t1), cBot, t2);

                // Silk-like icy-turquoise & prismatic frost refraction bands across sky
                col = mix(col, float3(0.36, 0.76, 0.96), clamp(aurora1 * foldA * 0.30, 0.0, 0.30));
                col = mix(col, float3(0.86, 0.80, 0.98), clamp(foldB * smoothstep(0.2, 0.85, uv.y) * 0.16, 0.0, 0.18));

                // Cozy lower-right champagne sunrise glow & lower-left festive rose-pearl blush
                float2 wv = (uv - float2(0.80, 0.88)) / float2(0.54, 0.28);
                col = mix(col, float3(1.00, 0.82, 0.64), clamp(exp(-dot(wv, wv)) * 0.42, 0.0, 0.42));
                float2 rv = (uv - float2(0.16, 0.82)) / float2(0.42, 0.24);
                col = mix(col, float3(0.98, 0.74, 0.80), clamp(exp(-dot(rv, rv)) * 0.24, 0.0, 0.26));

                // Radiant golden winter sun orb + dual swaying crystal prism sunbeams
                float2 sv = (uv - float2(0.15, 0.10)) / float2(0.44, 0.22);
                float sunOrb = exp(-dot(sv, sv)) * 0.48;
                float beam1 = exp(-pow((uv.x * 1.10 - uv.y * 0.55 + 0.04 + 0.03 * sin(t * 0.75)) / 0.14, 2.0))
                    * smoothstep(0.88, 0.02, uv.y) * 0.28;
                float beam2 = exp(-pow((uv.x * 0.92 - uv.y * 0.68 - 0.18 + 0.025 * cos(t * 0.62)) / 0.11, 2.0))
                    * smoothstep(0.82, 0.04, uv.y) * 0.18;
                float3 warmAdd = clamp((sunOrb + beam1) * float3(1.00, 0.96, 0.84)
                    + beam2 * float3(0.86, 0.96, 1.00)
                    + (crescentBroad * 0.20 + crescentCrisp * 0.24) * float3(0.98, 1.00, 1.00), 0.0, 0.68);
                col = 1.0 - (1.0 - clamp(col, 0.0, 1.0)) * (1.0 - warmAdd);
            }

            float dither = (ign(fragCoord) - ign(fragCoord + float2(17.0, 31.0))) * (1.4 / 255.0);
            return half4(half3(clamp(col + dither, 0.0, 1.0)), half(1.0));
        }
    """

    private val defaultShaderPool = BoundedGlassShaderPool<CompiledAgslShader>(maxSize = 48)

    fun createShaderOrNull(customSource: String? = null): CompiledAgslShader? {
        if (!customSource.isNullOrBlank()) {
            CompiledAgslShader.compileOrNull(customSource)?.let { return it }
        }
        return CompiledAgslShader.compileOrNull(SOURCE)
    }

    internal fun acquireShaderOrNull(customSource: String? = null): Pair<CompiledAgslShader, Boolean>? {
        if (!customSource.isNullOrBlank()) {
            CompiledAgslShader.compileOrNull(customSource)?.let { return it to false }
        }
        val pooled = defaultShaderPool.acquire() ?: CompiledAgslShader.compileOrNull(SOURCE) ?: return null
        return pooled to true
    }

    internal fun releaseShader(compiled: CompiledAgslShader?, isPooled: Boolean) {
        if (compiled != null && isPooled) {
            defaultShaderPool.release(compiled)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun buildBrushOrNull(
        compiled: CompiledAgslShader?,
        widthPx: Float,
        heightPx: Float,
        timeSec: Float,
        nightMode: Boolean,
        param0: List<Float>? = null,
        param1: List<Float>? = null,
    ): ShaderBrush? {
        if (compiled == null || widthPx < 2f || heightPx < 2f) return null
        val shader = compiled.shader as? RuntimeShader ?: return null
        return runCatching {
            if (compiled.hasSize) shader.setFloatUniform("uSize", widthPx, heightPx)
            if (compiled.hasTime) shader.setFloatUniform("uTime", timeSec)
            if (compiled.hasNight) shader.setFloatUniform("uNight", if (nightMode) 1f else 0f)
            if (compiled.hasParam0) {
                shader.setFloatUniform(
                    "uParam0",
                    param0?.getOrNull(0) ?: 0f,
                    param0?.getOrNull(1) ?: 0f,
                    param0?.getOrNull(2) ?: 0f,
                    param0?.getOrNull(3) ?: 0f,
                )
            }
            if (compiled.hasParam1) {
                shader.setFloatUniform(
                    "uParam1",
                    param1?.getOrNull(0) ?: 0f,
                    param1?.getOrNull(1) ?: 0f,
                    param1?.getOrNull(2) ?: 0f,
                    param1?.getOrNull(3) ?: 0f,
                )
            }
            ShaderBrush(shader)
        }.getOrNull()
    }
}

/**
 * Pure-code Physical Frozen-Condensation & Carved Ice-Block Glass Shader (Android 13+, Option C):
 * Replaces polygonal Voronoi cracks with authentic winter-glass optics:
 * - Soft FBM cold-window breath condensation mist + microscopic pinpoint ice-crystal dust,
 *   anchored cleanly to the right/lower-right shoulders (never cluttering top-left card icons).
 * - Sculpted glacial-cyan thick Beer-Lambert ice bevel + 4 tiny glossy micro-bubbles trapped in the rim.
 * - Opposite warm golden Christmas candlelight bounce along the clear melted glass edge.
 * - Optional sculpted soft snow-dust top lip (`uSnowLip > 0.5`) for floating Chrome top/bottom bars.
 */
public object FrozenGlassIceShader {
    public const val SOURCE: String = """
        uniform float2 uSize;
        uniform float uRadius;
        uniform float uDensity;
        uniform float uNight;
        uniform float uIntensity;
        uniform float uSeed;
        uniform float uMode;
        uniform float uSnowLip;
        uniform float uSurfaceRole;
        uniform float4 uInteraction;
        uniform float uResizeVel;

        float hash21(float2 p) {
            float3 p3 = fract(float3(p.xyx) * 0.1031);
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.x + p3.y) * p3.z);
        }

        float valueNoise(float2 p) {
            float2 i = floor(p);
            float2 f = fract(p);
            float2 u = f * f * (3.0 - 2.0 * f);
            float a = mix(hash21(i), hash21(i + float2(1.0, 0.0)), u.x);
            float b = mix(hash21(i + float2(0.0, 1.0)), hash21(i + float2(1.0, 1.0)), u.x);
            return mix(a, b, u.y);
        }

        float fbmFrost(float2 p) {
            float v = 0.50 * valueNoise(p);
            v += 0.25 * valueNoise(p * 2.03 + float2(7.1, 3.4));
            v += 0.14 * valueNoise(p * 4.11 + float2(13.7, 9.2));
            return v / 0.89;
        }

        float microBubble(float2 pDp, float2 centerDp, float radiusDp) {
            float2 dv = pDp - centerDp;
            float bd = length(dv) / radiusDp;
            if (bd > 1.35) return 0.0;
            float ring = exp(-pow((bd - 0.82) / 0.24, 2.0)) * 0.52;
            float hl = exp(-dot(dv + float2(radiusDp * 0.28, radiusDp * 0.28), dv + float2(radiusDp * 0.28, radiusDp * 0.28)) / (radiusDp * radiusDp * 0.14)) * 0.85;
            float body = (1.0 - smoothstep(0.75, 1.05, bd)) * 0.14;
            return ring + hl + body;
        }

        half4 main(float2 fragCoord) {
            float2 safeSize = max(uSize, float2(1.0, 1.0));
            float dp = max(uDensity, 1.0);
            float2 halfS = safeSize * 0.5;
            float rad = clamp(uRadius, 4.0, min(halfS.x, halfS.y));

            float2 q = abs(fragCoord - halfS) - (halfS - float2(rad, rad));
            float sd = length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - rad;
            if (sd > 1.0) return half4(0.0);
            float shapeAA = 1.0 - smoothstep(-0.75, 0.75, sd);
            float edgeDepthDp = max(0.0, -sd) / dp;

            float2 pDp = fragCoord / dp;
            float2 sDp = safeSize / dp;
            float k = clamp(uIntensity, 0.12, 1.25);

            // Smooth interaction state: focused/IME gently relaxes frost creep and warms opposite edge
            float calmMix = clamp(max(uInteraction.w, uInteraction.x * 0.65), 0.0, 1.0);

            // Anchor cold frost strictly in physical dp to the chosen stable corner (zero height-driven teleport)
            bool lowerMode = uMode > 0.5 && uSnowLip < 0.5 && uSurfaceRole < 2.5;
            float2 frostCoord = float2(sDp.x - pDp.x, lowerMode ? (sDp.y - pDp.y) : pDp.y);
            float2 warmAnchor = lowerMode
                ? float2(min(sDp.x * 0.18, 56.0), min(sDp.y * 0.16, 44.0))
                : float2(min(sDp.x * 0.14, 52.0), max(sDp.y - min(sDp.y * 0.16, 48.0), 0.0));

            // Height-invariant physical reach for tall cards/editors; only tapers smoothly for short pills
            float shortTaper = smoothstep(28.0, 110.0, sDp.y);
            float baseReach = clamp(sDp.x * 0.52, 52.0, 140.0) * mix(0.68, 1.0, shortTaper);
            float reach = baseReach * (1.0 - calmMix * 0.14);

            float2 c1 = float2(0.0, 0.0);
            float2 c2 = float2(min(sDp.x * 0.28, 108.0), 0.0);
            float d1 = length((frostCoord - c1) / float2(reach * 1.22, reach * 0.86));
            float d2 = length((frostCoord - c2) / float2(reach * 0.94, reach * 0.72));

            float warmReachX = clamp(sDp.x * 0.54, 42.0, 175.0);
            float warmReachY = clamp(sDp.y * 0.58, 36.0, 160.0);
            float dWarm = length((pDp - warmAnchor) / float2(warmReachX, warmReachY));
            bool inSnowLip = uSnowLip > 0.5 && pDp.y < 14.0 && sDp.x >= 110.0 && sDp.y >= 32.0;
            bool inFrost = d1 <= 1.32 || d2 <= 1.22;

            // Fast early-out: skip ALL noise/bubble math outside active frost & snow-lip zones,
            // and exit immediately when also outside warm candlelight support (P-40E).
            if (!inFrost && !inSnowLip && (dWarm > 1.08 || edgeDepthDp > 42.0)) {
                return half4(0.0);
            }

            // Corner-anchored physical-dp FBM noise: resizing height NEVER stretches or slides ice crystals
            float nSoft = 0.0;
            float frostAlpha = 0.0;
            float bubbles = 0.0;
            if (inFrost || inSnowLip) {
                float2 seedOff = float2(uSeed * 2.1, uSeed * 1.7);
                nSoft = fbmFrost(frostCoord / 19.0 + seedOff);
                if (inFrost) {
                    float nMicro = valueNoise(frostCoord / 1.7 + seedOff * 2.4);
                    float sparkle = smoothstep(0.86, 0.985, nMicro) * smoothstep(0.35, 0.78, nSoft);

                    float mist1 = 1.0 - smoothstep(0.08, 1.05, d1 + (nSoft - 0.5) * 0.42);
                    float mist2 = (1.0 - smoothstep(0.06, 0.92, d2 + (nSoft - 0.5) * 0.36)) * 0.65;
                    float edgeSoft = 1.0 - smoothstep(3.5, 18.0 + nSoft * 12.0, edgeDepthDp);
                    float frostMist = clamp(max(mist1, mist2) * (0.42 + 0.58 * edgeSoft), 0.0, 1.0);
                    // Pure frost crystals, micro-bubbles, warm candlelight kiss, and chrome top snow-lip only.
                    // Omit duplicate full-perimeter iceBevel & outerRim strokes so snowglobe never double-frames
                    // pure colorless crystal glass (ISS-428).
                    frostAlpha = clamp((frostMist * (0.11 + 0.20 * nSoft + 0.05 * nMicro) + frostMist * sparkle * 0.34) * k, 0.0, 0.32);

                    // 4 delicate glossy frozen micro-bubbles anchored in physical dp from the frozen corner
                    if (sDp.x >= 90.0 && sDp.y >= 34.0 && frostCoord.x < 32.0 && frostCoord.y < 25.0) {
                        bubbles = max(bubbles, microBubble(frostCoord, float2(11.0, 11.0), 2.1));
                        bubbles = max(bubbles, microBubble(frostCoord, float2(19.5, 7.5), 1.4));
                        bubbles = max(bubbles, microBubble(frostCoord, float2(7.8, 20.0), 1.25));
                        bubbles = max(bubbles, microBubble(frostCoord, float2(28.0, 9.5), 1.05));
                        bubbles *= 0.58 * k * (1.0 - calmMix * 0.20);
                    }
                }
            }

            // Soft warm Christmas candlelight ambient kiss at opposite corner (no duplicate hard rim)
            float warmGlow = 0.0;
            if (dWarm <= 1.08 && edgeDepthDp <= 42.0) {
                float warmMask = 1.0 - smoothstep(0.0, 1.05, dWarm);
                float warmLift = 1.0 + calmMix * 0.16;
                warmGlow = warmMask * exp(-edgeDepthDp / 14.0) * (uNight > 0.5 ? 0.11 : 0.065) * k * warmLift;
            }

            // Sculpted soft snow-dust top lip exclusively on floating Chrome bars
            float snowLip = 0.0;
            float snowShadow = 0.0;
            if (inSnowLip) {
                float ux = clamp(pDp.x / sDp.x, 0.0, 1.0);
                float arch = smoothstep(0.54, 0.68, ux) * (1.0 - smoothstep(0.84, 0.96, ux));
                if (arch > 0.001) {
                    float driftDp = arch * (4.6 + 1.5 * sin(ux * 26.0 + 0.5) + 1.1 * nSoft);
                    snowLip = (1.0 - smoothstep(driftDp - 1.5, driftDp + 1.2, pDp.y)) * arch * 0.78 * k;
                    snowShadow = exp(-pow((pDp.y - (driftDp + 1.1)) / 1.6, 2.0)) * arch * 0.20 * k;
                }
            }

            float3 frostCol = uNight > 0.5 ? float3(0.80, 0.93, 1.00) : float3(0.76, 0.91, 0.99);
            float3 pearl = float3(0.97, 0.99, 1.00);
            float3 warmGold = uNight > 0.5 ? float3(1.00, 0.82, 0.48) : float3(1.00, 0.80, 0.54);
            float3 snowShadowCol = uNight > 0.5 ? float3(0.35, 0.64, 0.88) : float3(0.60, 0.80, 0.95);

            // Compose premultiplied alpha output with sub-pixel SDF edge anti-aliasing (zero duplicate border!)
            float3 premul = frostCol * frostAlpha
                + pearl * bubbles
                + warmGold * warmGlow * (1.0 - frostAlpha * 0.6)
                + snowShadowCol * snowShadow
                + pearl * snowLip;
            float outAlpha = clamp(
                max(max(frostAlpha, bubbles), snowLip) + warmGlow * 0.55 + snowShadow * 0.40,
                0.0,
                0.82
            );
            return half4(half3(clamp(premul * shapeAA, 0.0, 1.0)), half(outAlpha * shapeAA));
        }
    """

    private val defaultShaderPool = BoundedGlassShaderPool<CompiledAgslShader>(maxSize = 48)

    fun createShaderOrNull(customSource: String? = null): CompiledAgslShader? {
        if (!customSource.isNullOrBlank()) {
            CompiledAgslShader.compileOrNull(customSource)?.let { return it }
        }
        return CompiledAgslShader.compileOrNull(SOURCE)
    }

    internal fun acquireShaderOrNull(customSource: String? = null): Pair<CompiledAgslShader, Boolean>? {
        if (!customSource.isNullOrBlank()) {
            CompiledAgslShader.compileOrNull(customSource)?.let { return it to false }
        }
        val pooled = defaultShaderPool.acquire() ?: CompiledAgslShader.compileOrNull(SOURCE) ?: return null
        return pooled to true
    }

    internal fun releaseShader(compiled: CompiledAgslShader?, isPooled: Boolean) {
        if (compiled != null && isPooled) {
            defaultShaderPool.release(compiled)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun buildBrushOrNull(
        compiled: CompiledAgslShader?,
        widthPx: Float,
        heightPx: Float,
        cornerRadiusPx: Float,
        density: Float,
        night: Boolean,
        intensity: Float,
        seed: Float,
        mode: Int,
        snowLip: Boolean = false,
        param0: List<Float>? = null,
        param1: List<Float>? = null,
        surfaceRole: Float = 0f,
        focused: Float = 0f,
        pressed: Float = 0f,
        scrolling: Float = 0f,
        imeOpen: Float = 0f,
        resizeVel: Float = 0f,
    ): ShaderBrush? {
        if (compiled == null || widthPx < 24f || heightPx < 16f) return null
        val shader = compiled.shader as? RuntimeShader ?: return null
        return runCatching {
            if (compiled.hasSize) shader.setFloatUniform("uSize", widthPx, heightPx)
            if (compiled.hasRadius) shader.setFloatUniform("uRadius", cornerRadiusPx)
            if (compiled.hasDensity) shader.setFloatUniform("uDensity", density)
            if (compiled.hasNight) shader.setFloatUniform("uNight", if (night) 1f else 0f)
            if (compiled.hasIntensity) shader.setFloatUniform("uIntensity", intensity)
            if (compiled.hasSeed) shader.setFloatUniform("uSeed", seed)
            if (compiled.hasMode) shader.setFloatUniform("uMode", (mode % 2).toFloat())
            if (compiled.hasSnowLip) shader.setFloatUniform("uSnowLip", if (snowLip) 1f else 0f)
            if (compiled.hasSurfaceRole) shader.setFloatUniform("uSurfaceRole", surfaceRole)
            if (compiled.hasInteraction) shader.setFloatUniform("uInteraction", focused, pressed, scrolling, imeOpen)
            if (compiled.hasResizeVel) shader.setFloatUniform("uResizeVel", resizeVel)
            if (compiled.hasParam0) {
                shader.setFloatUniform(
                    "uParam0",
                    param0?.getOrNull(0) ?: 0f,
                    param0?.getOrNull(1) ?: 0f,
                    param0?.getOrNull(2) ?: 0f,
                    param0?.getOrNull(3) ?: 0f,
                )
            }
            if (compiled.hasParam1) {
                shader.setFloatUniform(
                    "uParam1",
                    param1?.getOrNull(0) ?: 0f,
                    param1?.getOrNull(1) ?: 0f,
                    param1?.getOrNull(2) ?: 0f,
                    param1?.getOrNull(3) ?: 0f,
                )
            }
            ShaderBrush(shader)
        }.getOrNull()
    }
}
