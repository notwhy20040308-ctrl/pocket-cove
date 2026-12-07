package com.lumi.agentpocket.core.designsystem.glass.v2

/**
 * Pure GLSL ES 3.00 shader sources for GlassRendererV2:
 * Pass 0: Base SilkMesh + batched SDF proxy color-field quads
 * Pass 1-5: Dual-Kawase 3-down / 2-up pyramid with highlight soft-knee + vibrancy boost
 * Pass 6: Batched packed Atlas islands (SDF bezel lens refraction, Beer-Lambert glaze, meniscus,
 *         Fresnel rim, exponential drop shadow, and TPDF IGN dithering).
 */
internal object GlassKawaseShaders {
    const val FULLSCREEN_QUAD_VS = """#version 300 es
precision highp float;
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
out vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    const val OES_COPY_FS = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
in vec2 vUv;
uniform samplerExternalOES uOesTex;
uniform mat4 uStMatrix;
out vec4 FragColor;
void main() {
    vec2 stUv = (uStMatrix * vec4(vUv, 0.0, 1.0)).xy;
    vec4 col = texture(uOesTex, clamp(stUv, vec2(0.002), vec2(0.998)));
    FragColor = vec4(col.rgb, 1.0);
}
"""

    const val OES_COPY_VS_LEGACY = """attribute vec2 aPos;
attribute vec2 aUv;
varying vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    const val OES_COPY_FS_LEGACY = """#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vUv;
uniform samplerExternalOES uOesTex;
uniform mat4 uStMatrix;
void main() {
    vec2 stUv = (uStMatrix * vec4(vUv, 0.0, 1.0)).xy;
    vec4 col = texture2D(uOesTex, clamp(stUv, vec2(0.002), vec2(0.998)));
    gl_FragColor = vec4(col.rgb, 1.0);
}
"""

    const val BASE_COPY_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uBaseTex;
uniform vec4 uFallbackColor;
uniform int uHasBaseTex;
out vec4 FragColor;
void main() {
    if (uHasBaseTex == 1) {
        vec4 col = texture(uBaseTex, clamp(vUv, vec2(0.002), vec2(0.998)));
        FragColor = vec4(col.rgb, 1.0);
    } else {
        FragColor = vec4(uFallbackColor.rgb, 1.0);
    }
}
"""

    const val PROXY_RECT_VS = """#version 300 es
precision highp float;
layout(location = 0) in vec2 aNdcPos;
layout(location = 1) in vec2 aLocalPx;
layout(location = 2) in vec4 aBoxParams; // halfW, halfH, cornerRadius, softness
layout(location = 3) in vec4 aColor;
out vec2 vLocalPx;
out vec4 vBoxParams;
out vec4 vColor;
void main() {
    vLocalPx = aLocalPx;
    vBoxParams = aBoxParams;
    vColor = aColor;
    gl_Position = vec4(aNdcPos, 0.0, 1.0);
}
"""

    const val PROXY_RECT_FS = """#version 300 es
precision mediump float;
in vec2 vLocalPx;
in vec4 vBoxParams;
in vec4 vColor;
out vec4 FragColor;
void main() {
    vec2 halfSize = max(vBoxParams.xy, vec2(1.0));
    float r = clamp(vBoxParams.z, 0.5, min(halfSize.x, halfSize.y));
    float softness = max(vBoxParams.w, 1.0);
    vec2 q = abs(vLocalPx) - (halfSize - vec2(r));
    float dist = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
    float alpha = (1.0 - smoothstep(-softness * 0.35, softness, dist)) * vColor.a;
    if (alpha <= 0.002) {
        discard;
    }
    FragColor = vec4(vColor.rgb * alpha, alpha);
}
"""

    const val KAWASE_FIRST_DOWN_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uSrcTex;
uniform vec2 uHalfPixel;
uniform float uSpread;
uniform float uVibrancy;
uniform float uHighlightKnee;
out vec4 FragColor;

vec3 toneShape(vec3 col) {
    float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
    vec3 boosted = mix(vec3(luma), col, uVibrancy);
    float maxC = max(max(boosted.r, boosted.g), boosted.b);
    if (maxC > uHighlightKnee) {
        float excess = maxC - uHighlightKnee;
        float compressed = uHighlightKnee + (excess / (1.0 + excess * 2.2));
        boosted *= compressed / max(maxC, 0.0001);
    }
    return clamp(boosted, 0.0, 1.0);
}

void main() {
    vec2 lo = uHalfPixel * 0.5;
    vec2 hi = vec2(1.0) - lo;
    vec2 off = uHalfPixel * uSpread;
    vec3 sum = texture(uSrcTex, clamp(vUv, lo, hi)).rgb * 4.0;
    sum += texture(uSrcTex, clamp(vUv - off, lo, hi)).rgb;
    sum += texture(uSrcTex, clamp(vUv + off, lo, hi)).rgb;
    sum += texture(uSrcTex, clamp(vUv + vec2(off.x, -off.y), lo, hi)).rgb;
    sum += texture(uSrcTex, clamp(vUv - vec2(off.x, -off.y), lo, hi)).rgb;
    FragColor = vec4(toneShape(sum * 0.125), 1.0);
}
"""

    const val KAWASE_DOWN_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uSrcTex;
uniform vec2 uHalfPixel;
uniform float uSpread;
out vec4 FragColor;
void main() {
    vec2 lo = uHalfPixel * 0.5;
    vec2 hi = vec2(1.0) - lo;
    vec2 off = uHalfPixel * uSpread;
    vec3 sum = texture(uSrcTex, clamp(vUv, lo, hi)).rgb * 4.0;
    sum += texture(uSrcTex, clamp(vUv - off, lo, hi)).rgb;
    sum += texture(uSrcTex, clamp(vUv + off, lo, hi)).rgb;
    sum += texture(uSrcTex, clamp(vUv + vec2(off.x, -off.y), lo, hi)).rgb;
    sum += texture(uSrcTex, clamp(vUv - vec2(off.x, -off.y), lo, hi)).rgb;
    FragColor = vec4(sum * 0.125, 1.0);
}
"""

    const val KAWASE_UP_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uSrcTex;
uniform vec2 uHalfPixel;
uniform float uSpread;
out vec4 FragColor;
void main() {
    vec2 lo = uHalfPixel * 0.5;
    vec2 hi = vec2(1.0) - lo;
    vec2 hp = uHalfPixel * uSpread;
    vec3 sum = texture(uSrcTex, clamp(vUv + vec2(-hp.x * 2.0, 0.0), lo, hi)).rgb;
    sum += texture(uSrcTex, clamp(vUv + vec2(-hp.x, hp.y), lo, hi)).rgb * 2.0;
    sum += texture(uSrcTex, clamp(vUv + vec2(0.0, hp.y * 2.0), lo, hi)).rgb;
    sum += texture(uSrcTex, clamp(vUv + vec2(hp.x, hp.y), lo, hi)).rgb * 2.0;
    sum += texture(uSrcTex, clamp(vUv + vec2(hp.x * 2.0, 0.0), lo, hi)).rgb;
    sum += texture(uSrcTex, clamp(vUv + vec2(hp.x, -hp.y), lo, hi)).rgb * 2.0;
    sum += texture(uSrcTex, clamp(vUv + vec2(0.0, -hp.y * 2.0), lo, hi)).rgb;
    sum += texture(uSrcTex, clamp(vUv + vec2(-hp.x, -hp.y), lo, hi)).rgb * 2.0;
    FragColor = vec4(sum * (1.0 / 12.0), 1.0);
}
"""

    const val ATLAS_ISLAND_VS = """#version 300 es
precision highp float;
layout(location = 0) in vec2 aAtlasNdc;
layout(location = 1) in vec2 aLocalPx;
layout(location = 2) in vec2 aScreenUv;
layout(location = 3) in vec4 aGeomParams;     // halfW, halfH, cornerRadius, cornerExponent
layout(location = 4) in vec4 aBodyTop;
layout(location = 5) in vec4 aBodyBot;
layout(location = 6) in vec4 aRimTop;
layout(location = 7) in vec4 aRimBot;
layout(location = 8) in vec4 aShadowOptics;   // shadowR, shadowG, shadowB, shadowAlpha
layout(location = 9) in vec4 aOpticsParams;   // padPx, refractionStrength, meniscusBoost, dispersion

out vec2 vLocalPx;
out vec2 vScreenUv;
out vec4 vGeomParams;
out vec4 vBodyTop;
out vec4 vBodyBot;
out vec4 vRimTop;
out vec4 vRimBot;
out vec4 vShadowOptics;
out vec4 vOpticsParams;

void main() {
    vLocalPx = aLocalPx;
    vScreenUv = aScreenUv;
    vGeomParams = aGeomParams;
    vBodyTop = aBodyTop;
    vBodyBot = aBodyBot;
    vRimTop = aRimTop;
    vRimBot = aRimBot;
    vShadowOptics = aShadowOptics;
    vOpticsParams = aOpticsParams;
    gl_Position = vec4(aAtlasNdc, 0.0, 1.0);
}
"""

    const val ATLAS_ISLAND_FS = """#version 300 es
precision highp float;
in vec2 vLocalPx;
in vec2 vScreenUv;
in vec4 vGeomParams;
in vec4 vBodyTop;
in vec4 vBodyBot;
in vec4 vRimTop;
in vec4 vRimBot;
in vec4 vShadowOptics;
in vec4 vOpticsParams;

uniform sampler2D uBlurredTex;
uniform vec2 uBlurTexelSize;
uniform vec2 uRefractScaleUv;

out vec4 FragColor;

float roundedBoxSdf(vec2 p, vec2 halfSize, float radius, float exponent) {
    float r = clamp(radius, 1.0, min(halfSize.x, halfSize.y));
    vec2 q = abs(p) - (halfSize - vec2(r));
    if (q.x > 0.0 && q.y > 0.0 && exponent > 2.05) {
        return pow(pow(q.x, exponent) + pow(q.y, exponent), 1.0 / exponent) - r;
    }
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

vec2 roundedBoxNormal(vec2 p, vec2 halfSize, float radius, float exponent) {
    float eps = 0.65;
    float dx = roundedBoxSdf(p + vec2(eps, 0.0), halfSize, radius, exponent)
             - roundedBoxSdf(p - vec2(eps, 0.0), halfSize, radius, exponent);
    float dy = roundedBoxSdf(p + vec2(0.0, eps), halfSize, radius, exponent)
             - roundedBoxSdf(p - vec2(0.0, eps), halfSize, radius, exponent);
    vec2 g = vec2(dx, dy);
    float len = length(g);
    return len > 0.0001 ? (g / len) : vec2(0.0, -1.0);
}

vec3 toneShapeGlass(vec3 rgb, float isDay) {
    float contrast = mix(0.96, 0.94, isDay);
    float brightness = mix(0.015, 0.025, isDay);
    float sat = mix(1.06, 1.18, isDay);
    vec3 toned = (rgb - vec3(0.5)) * contrast + vec3(0.5 + brightness);
    float tonedLuma = dot(toned, vec3(0.2126, 0.7152, 0.0722));
    return mix(vec3(tonedLuma), toned, sat);
}

float ignDither() {
    return fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715)))) - 0.5;
}

void main() {
    // Compute UV-per-atlas-pixel derivatives in uniform control flow before any early return.
    vec2 uvPerLocalPx = vec2(
        abs(dFdx(vScreenUv.x)) / max(abs(dFdx(vLocalPx.x)), 0.0001),
        abs(dFdy(vScreenUv.y)) / max(abs(dFdy(vLocalPx.y)), 0.0001)
    );

    vec2 halfSize = max(vGeomParams.xy, vec2(2.0));
    float radius = vGeomParams.z;
    float exponent = vGeomParams.w;
    float padPx = max(vOpticsParams.x, 2.0);
    float dispersion = vOpticsParams.w;

    float d = roundedBoxSdf(vLocalPx, halfSize, radius, exponent);

    // Cap bevel width relative to the island's short half-extent so flat pills never collide top/bottom bevels.
    float maxHalfBezel = min(halfSize.x, halfSize.y) * 0.42;
    float bezelWidth = max(min(clamp(radius * 0.56, 7.0, 18.0), maxHalfBezel), 1.0);

    vec2 uvLo = uBlurTexelSize * 0.5;
    vec2 uvHi = vec2(1.0) - uvLo;
    vec2 uvBase = clamp(vScreenUv, uvLo, uvHi);
    float bodyLuma = dot(vBodyTop.rgb, vec3(0.2126, 0.7152, 0.0722));
    float isDay = step(0.50, bodyLuma);

    // Flat interior fast early-out: u == 0 and lensCurve == 0 inside d < -bezelWidth (and edgeAlpha == 1.0),
    // skipping shadow SDF, all 4 normal finite differences, chromatic samples, and bevel trig/pow math.
    if (d < -bezelWidth) {
        vec3 flatBg = texture(uBlurredTex, uvBase).rgb;
        vec3 flatRgb = toneShapeGlass(flatBg, isDay);
        flatRgb = clamp(flatRgb + ignDither() * (1.0 / 255.0), 0.0, 1.0);
        FragColor = vec4(flatRgb, 1.0);
        return;
    }

    // Overhead-lit Gaussian elevation shadow tucked gently below (+Y); only needed near/outside the island edge.
    vec4 shadowPremul = vec4(0.0);
    if (d > -0.65) {
        vec2 shadowP = vLocalPx - vec2(0.0, padPx * 0.22);
        float inset = padPx * 0.22;
        vec2 shadowHalf = max(halfSize - vec2(inset), vec2(1.0));
        float shadowRad = max(radius - inset, 1.0);
        float dShadow = roundedBoxSdf(shadowP, shadowHalf, shadowRad, exponent);
        float t = clamp(max(dShadow, 0.0) / max(padPx * 0.86, 2.0), 0.0, 1.0);
        float gaussian = exp(-t * t * 2.7) * (1.0 - t);
        float topSuppress = smoothstep(-halfSize.y - padPx * 0.15, -halfSize.y + padPx * 0.72, vLocalPx.y);
        float shadowA = clamp(gaussian * topSuppress * vShadowOptics.a, 0.0, 0.52);
        shadowPremul = vec4(vShadowOptics.rgb * shadowA, shadowA);

        if (d > 1.2) {
            FragColor = shadowPremul;
            return;
        }
    }

    // Finite-difference SDF normal + quintic C2 smootherstep bevel roll-off (max slope = 1.875 at u = 0.5,
    // zero 1st & 2nd derivatives at u = 0 and u = 1). Clamping refraction displacement to <= bezelWidth * 0.36
    // preserves d(s_sample)/ds >= 1.0 - 1.875 * 0.36 = +0.325 > 0, guaranteeing strict monotonicity with zero
    // coordinate fold-back on every pill, bar, and modal size.
    vec2 normal = roundedBoxNormal(vLocalPx, halfSize, radius, exponent);
    float u = clamp((d + bezelWidth) / bezelWidth, 0.0, 1.0);
    float lensCurve = u * u * u * (u * (u * 6.0 - 15.0) + 10.0);

    float dispPx = bezelWidth * 0.36;
    vec2 maxShiftUv = uvPerLocalPx * dispPx;
    vec2 refractUvScale = min(uRefractScaleUv, maxShiftUv);
    vec2 shift = normal * refractUvScale * lensCurve;
    vec2 refractUv = clamp(uvBase - shift, uvLo, uvHi);

    vec3 refractedBg;
    if (dispersion > 0.001) {
        vec2 chroma = normal * refractUvScale * (lensCurve * dispersion * 0.15);
        float bgR = texture(uBlurredTex, clamp(refractUv + chroma, uvLo, uvHi)).r;
        float bgG = texture(uBlurredTex, refractUv).g;
        float bgB = texture(uBlurredTex, clamp(refractUv - chroma, uvLo, uvHi)).b;
        refractedBg = vec3(bgR, bgG, bgB);
    } else {
        refractedBg = texture(uBlurredTex, refractUv).rgb;
    }

    // Crisp crystal optical tone shaping matching Phone Path A clarity (zero milky haze on Pad Day, calm obsidian at Night).
    vec3 glassRgb = toneShapeGlass(refractedBg, isDay);

    // Subtle internal meniscus absorption and restrained specular undertone along the finite-difference SDF normal;
    // Compose draws the crisp primary rim so GLES avoids double-bright edge banding.
    vec2 keyLight = normalize(vec2(-0.68, -0.73));
    float ndl = dot(normal, keyLight);
    float topLeftSpec = pow(u, 2.4) * smoothstep(-0.20, 0.95, ndl);
    float botRightBounce = pow(u, 2.8) * smoothstep(0.05, 0.95, -ndl);
    float wallThickness = sin(u * 3.14159265);
    glassRgb *= (1.0 - wallThickness * mix(0.042, 0.010, isDay));
    glassRgb += vRimTop.rgb * (topLeftSpec * mix(0.06, 0.095, isDay) + botRightBounce * mix(0.035, 0.042, isDay));

    // TPDF Interleaved Gradient Noise dither to suppress 8-bit gradient banding
    glassRgb = clamp(glassRgb + ignDither() * (1.0 / 255.0), 0.0, 1.0);

    // Strict edge0 < edge1 per Khronos GLSL ES 3.00 spec (never smoothstep(hi, lo, x))
    float edgeAlpha = 1.0 - smoothstep(-0.65, 0.65, d);
    vec4 glassPremul = vec4(glassRgb, 1.0);
    FragColor = mix(shadowPremul, glassPremul, edgeAlpha);
}
"""

    const val MODAL_QUAD_VS = """#version 300 es
precision highp float;
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
out vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    const val MODAL_FINISH_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uBlurredTex;
uniform vec4 uWashColor;
out vec4 FragColor;
void main() {
    vec3 blur = texture(uBlurredTex, clamp(vUv, vec2(0.002), vec2(0.998))).rgb;
    vec3 outRgb = mix(blur, uWashColor.rgb, clamp(uWashColor.a, 0.0, 0.85));
    float ign = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715)))) - 0.5;
    outRgb = clamp(outRgb + ign * (1.0 / 255.0), 0.0, 1.0);
    FragColor = vec4(outRgb, 1.0);
}
"""
}
