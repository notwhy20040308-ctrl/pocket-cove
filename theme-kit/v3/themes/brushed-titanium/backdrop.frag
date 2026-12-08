#version 300 es
precision highp float;

in vec2 vUv;
uniform vec2 uSize;
uniform vec2 uViewport;
uniform vec2 uTilt;
uniform vec3 uBaseColor;
uniform vec4 uParams; // x=isNight, y=sheenGain, z=grainStrength, w=rimIntensity

out vec4 fragColor;

float hash12(vec2 p) {
    return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);
}

float brushedGrain(vec2 coord) {
    vec2 g1 = vec2(coord.x * 0.042, coord.y * 0.62);
    vec2 i1 = floor(g1);
    float f1x = fract(g1.x);
    float s1x = f1x * f1x * (3.0 - 2.0 * f1x);
    float n1 = mix(hash12(i1), hash12(i1 + vec2(1.0, 0.0)), s1x) - 0.5;

    vec2 g2 = vec2(coord.x * 0.088, coord.y * 1.48);
    vec2 i2 = floor(g2);
    float f2x = fract(g2.x);
    float s2x = f2x * f2x * (3.0 - 2.0 * f2x);
    float n2 = mix(hash12(i2), hash12(i2 + vec2(1.0, 0.0)), s2x) - 0.5;

    float fine = sin(coord.y * 2.15) * 0.50
               + sin(coord.y * 5.20 + 0.9) * 0.30
               + sin(coord.y * 10.60) * 0.20;
    return n1 * 0.55 + n2 * 0.30 + fine * 0.15;
}

void main() {
    vec2 uv = vec2(vUv.x, 1.0 - vUv.y);
    vec2 fragCoord = uv * max(uSize, vec2(1.0));
    float isNight = uParams.x;
    float sheenGain = uParams.y;
    float grainStrength = uParams.z;

    vec2 c = uv * 2.0 - vec2(1.0);
    float edgeX = smoothstep(0.58, 1.08, abs(c.x));
    float edgeY = smoothstep(0.68, 1.12, abs(c.y));
    float chassisEdge = clamp(edgeX * 0.65 + edgeY * 0.55, 0.0, 1.0);
    float corridorMask = (1.0 - smoothstep(0.10, 0.72, abs(c.x)))
                       * (1.0 - smoothstep(0.20, 0.80, abs(c.y)));

    vec2 lightPos = vec2(0.86 + uTilt.x * 0.24, -0.06 + uTilt.y * 0.18);
    vec2 dCone = (uv - lightPos) * vec2(0.92, 0.76);
    float lightCone = exp(-dot(dCone, dCone) * 1.85);

    float axis = (uv.y * 0.76 - uv.x * 0.44 + 0.24) + uTilt.x * 0.24 - uTilt.y * 0.20;
    float dSoft = (axis - 0.14) / 0.34;
    float softboxBand = exp(-(dSoft * dSoft));
    float dHoriz = (axis - 0.58) / 0.29;
    float horizonDip = exp(-(dHoriz * dHoriz));
    float dBounce = (axis - 0.94) / 0.31;
    float floorBounce = exp(-(dBounce * dBounce));
    float bandDamp = 1.0 - 0.34 * corridorMask;

    float grain = brushedGrain(fragCoord);
    float bead = (hash12(floor(fragCoord)) - 0.5) * mix(0.014, 0.011, isNight);
    float micro = grain * (0.014 + 0.018 * (softboxBand * 0.6 + lightCone * 0.4))
                * grainStrength * mix(1.0, 0.84, isNight);

    float trayVignette = 1.0 - chassisEdge * mix(0.085, 0.22, isNight);
    vec3 col;
    if (isNight < 0.5) {
        float lit = (0.85 + (0.19 * lightCone + 0.12 * softboxBand - 0.11 * horizonDip + 0.06 * floorBounce) * bandDamp * sheenGain) * trayVignette;
        vec3 specTint = mix(uBaseColor, vec3(0.97, 0.99, 1.02), 0.55);
        col = uBaseColor * lit + specTint * ((lightCone * 0.055 + softboxBand * 0.032) * bandDamp * sheenGain);
    } else {
        float lit = (0.72 + (0.42 * lightCone + 0.26 * softboxBand - 0.18 * horizonDip + 0.12 * floorBounce) * bandDamp * sheenGain) * trayVignette;
        vec3 specTint = mix(uBaseColor, vec3(0.76, 0.84, 0.96), 0.52);
        col = uBaseColor * lit + specTint * ((lightCone * 0.052 + softboxBand * 0.030) * bandDamp * sheenGain);
    }

    fragColor = vec4(clamp(col + vec3(bead + micro), 0.0, 1.0), 1.0);
}
