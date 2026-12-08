#version 300 es
precision highp float;

in vec2 vUv;
uniform vec2 uSize;
uniform vec2 uTilt;
uniform vec3 uBaseColor;
uniform vec4 uParams; // x=isNight, y=sheenGain, z=grainStrength, w=rimIntensity

out vec4 fragColor;

void main() {
    vec2 uv = vec2(vUv.x, 1.0 - vUv.y);
    float isNight = uParams.x;
    float sheenGain = uParams.y;

    // Soft satin porcelain kiln-glaze falloff (broad diffuse studio dome, no metallic stripes)
    vec2 lightPos = vec2(0.72 + uTilt.x * 0.18, 0.18 + uTilt.y * 0.15);
    float dist = length((uv - lightPos) * vec2(0.85, 1.0));
    float glazeDome = exp(-dist * dist * 1.45);
    float edgeSoftShadow = smoothstep(0.55, 1.15, length((uv - 0.5) * 1.65));

    vec3 warmSpec = mix(uBaseColor, vec3(1.0, 0.98, 0.95), mix(0.65, 0.35, isNight));
    vec3 col = uBaseColor * (1.0 - edgeSoftShadow * mix(0.06, 0.16, isNight))
             + warmSpec * (glazeDome * mix(0.075, 0.055, isNight) * sheenGain);

    fragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
