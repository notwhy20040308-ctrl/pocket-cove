#version 300 es
precision highp float;

in vec2 vUv;
uniform vec2 uSize;
uniform vec2 uTilt;
uniform vec4 uRadii;
uniform vec3 uBaseColor;
uniform vec3 uAccentColor;
uniform vec4 uParams; // x=isNight, y=sheenGain, z=grainStrength, w=rimIntensity
uniform vec4 uMode;   // x=isRecessed, y=hasAccentEdge, z=roughness, w=rimWidthPx

out vec4 fragColor;

float hash12(vec2 p) {
    return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);
}

float sdRoundBox(vec2 p, vec2 b, vec4 r) {
    vec2 rx = (p.x > 0.0) ? vec2(r.y, r.z) : vec2(r.x, r.w);
    float rad = (p.y > 0.0) ? rx.y : rx.x;
    vec2 q = abs(p) - b + vec2(rad);
    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - rad;
}

void main() {
    vec2 uv = vec2(vUv.x, 1.0 - vUv.y);
    vec2 fragCoord = uv * max(uSize, vec2(1.0));
    float isNight = uParams.x;
    float sheenGain = uParams.y;
    float grainStrength = uParams.z;
    float rimIntensity = uParams.w;
    float isRecessed = uMode.x;
    float hasAccent = uMode.y;
    float rimW = max(uMode.w, 1.5);

    vec2 halfSize = max(uSize * 0.5, vec2(1.0));
    vec2 p = fragCoord - halfSize;
    float maxR = min(halfSize.x, halfSize.y);
    vec4 rads = min(uRadii, vec4(maxR));
    float sd = sdRoundBox(p, halfSize, rads);
    float depth = max(-sd, 0.0);

    float eps = 0.75;
    float gx = sdRoundBox(p + vec2(eps, 0.0), halfSize, rads) - sdRoundBox(p - vec2(eps, 0.0), halfSize, rads);
    float gy = sdRoundBox(p + vec2(0.0, eps), halfSize, rads) - sdRoundBox(p - vec2(0.0, eps), halfSize, rads);
    vec2 gRaw = vec2(gx, gy);
    vec2 g = gRaw / max(length(gRaw), 1e-5);

    float effRimW = clamp(rimW, 1.5, max(maxR * 0.42, 1.5));
    float chamferT = clamp(depth / effRimW, 0.0, 1.0);
    float bevelSlope = 1.0 - smoothstep(0.42, 1.0, chamferT);
    float ridgeD = (depth - effRimW * 0.88) / max(effRimW * 0.22, 0.9);
    float ridgeMask = exp(-(ridgeD * ridgeD));

    vec2 lightDir = normalize(vec2(0.46 + uTilt.x * 0.30, -0.72 - uTilt.y * 0.24));
    float grain = (sin(fragCoord.y * 2.10) * 0.5 + (hash12(floor(vec2(fragCoord.x * 0.05, fragCoord.y * 0.7))) - 0.5)) * 0.015 * grainStrength;
    float envGrad = clamp(0.5 + (uv.y * 0.5 - uv.x * 0.3) * 0.45, 0.0, 1.0);

    vec3 col = uBaseColor * (0.94 + 0.12 * (1.0 - envGrad) * sheenGain) + vec3(grain);
    if (isRecessed > 0.5) {
        col *= mix(0.90, 0.84, isNight);
        float topLeftAo = exp(-depth / max(effRimW * 3.5, 4.0)) * clamp(-g.y * 0.8 - g.x * 0.35 + 0.2, 0.0, 1.0) * 0.34;
        col *= (1.0 - topLeftAo);
        vec3 lipColor = (hasAccent > 0.5) ? mix(uAccentColor, vec3(1.0), 0.4) : mix(uBaseColor, vec3(1.0), 0.7);
        col = mix(col, lipColor, clamp(ridgeMask * clamp(g.y * 0.8 + g.x * 0.35 + 0.15, 0.0, 1.0) * rimIntensity * 0.5, 0.0, 0.72));
    } else {
        float darkFace = clamp(-dot(g, lightDir) + 0.12, 0.0, 1.0);
        col *= (1.0 - bevelSlope * darkFace * mix(0.16, 0.34, isNight));
        float ridgeCatch = clamp(dot(g, lightDir) + 0.28, 0.0, 1.2);
        vec3 ridgeColor = (hasAccent > 0.5) ? mix(uAccentColor, vec3(1.0), 0.35) : mix(uBaseColor, vec3(1.0), 0.76);
        col = mix(col, ridgeColor, clamp(ridgeMask * ridgeCatch * rimIntensity * mix(0.62, 0.44, isNight), 0.0, 0.82));
    }

    fragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
