package dev.kasumi.camera.gl

import dev.kasumi.camera.look.Effect
import dev.kasumi.camera.look.Effects
import dev.kasumi.camera.look.Stage

const val FULLSCREEN_VERTEX = """#version 300 es
out vec2 vUv;
void main() {
    vUv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(vUv * 2.0 - 1.0, 0.0, 1.0);
}
"""

private const val FRAGMENT_HEADER = """#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler3D;
in vec2 vUv;
out vec4 outColor;
"""

private const val TRANSFER = """
vec3 toLinear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(0.04045, c));
}
vec3 toDisplay(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, c));
}
"""

/** Copies the camera stream into a normal texture without moving any pixel. */
const val IMPORT_FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 vUv;
out vec4 outColor;
uniform samplerExternalOES uSource;
void main() {
    outColor = vec4(texture(uSource, vUv).rgb, 1.0);
}
"""

const val COPY_FRAGMENT = FRAGMENT_HEADER + """
uniform sampler2D uSource;
void main() {
    outColor = texture(uSource, vUv);
}
"""

const val LINEARIZE_FRAGMENT = FRAGMENT_HEADER + TRANSFER + """
uniform sampler2D uSource;
void main() {
    outColor = vec4(toLinear(texture(uSource, vUv).rgb), 1.0);
}
"""

/** Shows linear light as display values, cropped and rotated by uMatrix. */
const val DISPLAY_FRAGMENT = FRAGMENT_HEADER + TRANSFER + """
uniform sampler2D uSource;
uniform mat4 uMatrix;
void main() {
    vec2 p = (uMatrix * vec4(vUv, 0.0, 1.0)).xy;
    outColor = vec4(toDisplay(texture(uSource, p).rgb), 1.0);
}
"""

/** Keeps only the light that should glow. uThreshold is a display value, like the one in the app. */
const val BRIGHT_FRAGMENT = FRAGMENT_HEADER + TRANSFER + """
uniform sampler2D uSource;
uniform float uThreshold;
void main() {
    vec3 c = texture(uSource, vUv).rgb;
    float peak = max(c.r, max(c.g, c.b));
    float low = min(toLinear(vec3(uThreshold)).r, 0.98); // smoothstep needs a gap between its edges
    outColor = vec4(c * smoothstep(low, min(low + 0.55, 1.0), peak), 1.0);
}
"""

/** One pass of a long, thin blur along uStep. Each pass reaches further than the last. */
const val STREAK_FRAGMENT = FRAGMENT_HEADER + """
uniform sampler2D uSource;
uniform vec2 uStep;
void main() {
    vec3 sum = texture(uSource, vUv).rgb;
    float total = 1.0;
    float weight = 1.0;
    for (int i = 1; i <= 3; i++) {
        weight *= 0.86;
        sum += (texture(uSource, vUv + uStep * float(i)).rgb + texture(uSource, vUv - uStep * float(i)).rgb) * weight;
        total += 2.0 * weight;
    }
    outColor = vec4(sum / total, 1.0);
}
"""

/** Dual-filter blur, downsampling half. uTexel is one source texel. */
const val DOWN_FRAGMENT = FRAGMENT_HEADER + """
uniform sampler2D uSource;
uniform vec2 uTexel;
void main() {
    vec4 sum = texture(uSource, vUv) * 4.0;
    sum += texture(uSource, vUv + uTexel * vec2(-1.0, -1.0));
    sum += texture(uSource, vUv + uTexel * vec2(1.0, -1.0));
    sum += texture(uSource, vUv + uTexel * vec2(-1.0, 1.0));
    sum += texture(uSource, vUv + uTexel * vec2(1.0, 1.0));
    outColor = sum / 8.0;
}
"""

/** Dual-filter blur, upsampling half. uTexel is one source texel. */
const val UP_FRAGMENT = FRAGMENT_HEADER + """
uniform sampler2D uSource;
uniform vec2 uTexel;
void main() {
    vec4 sum = texture(uSource, vUv + uTexel * vec2(-1.0, 0.0));
    sum += texture(uSource, vUv + uTexel * vec2(1.0, 0.0));
    sum += texture(uSource, vUv + uTexel * vec2(0.0, -1.0));
    sum += texture(uSource, vUv + uTexel * vec2(0.0, 1.0));
    sum += texture(uSource, vUv + uTexel * vec2(-0.5, -0.5)) * 2.0;
    sum += texture(uSource, vUv + uTexel * vec2(0.5, -0.5)) * 2.0;
    sum += texture(uSource, vUv + uTexel * vec2(-0.5, 0.5)) * 2.0;
    sum += texture(uSource, vUv + uTexel * vec2(0.5, 0.5)) * 2.0;
    outColor = sum / 12.0;
}
"""

private const val GRADE_HELPERS = """
#define uv vUv

uniform sampler2D uFrame;
uniform sampler2D uSoft;
uniform sampler2D uWide;
uniform sampler2D uGlow;
uniform sampler2D uStreak;
uniform sampler3D uLut;
uniform float uLutSize;
uniform vec3 uLutMin;
uniform vec3 uLutMax;
uniform sampler3D uOldLut; // fades out while uLut fades in
uniform float uOldLutSize;
uniform vec3 uOldLutMin;
uniform vec3 uOldLutMax;
uniform float uLutMix;
uniform mat4 uMatrix;
uniform vec2 uOutSize;
uniform float uDetail; // 1 for real output, 0 for no grain
uniform float uSelfie;
uniform float uBlurred; // 0 is sharp and 1 is fully blurred, while the camera switches
uniform float uPeaking;
uniform int uSeed;

// The barrel effect enlarges the middle and keeps the corners in place.
vec2 toSource(vec2 p) {
    vec2 fromCenter = (p - 0.5) * 2.0 * uOutSize / length(uOutSize);
    float bend = (1.0 + u_barrel * dot(fromCenter, fromCenter)) / (1.0 + u_barrel);
    return (uMatrix * vec4(0.5 + (p - 0.5) * bend, 0.0, 1.0)).xy;
}

// Sharp, small blur, large blur, highlight glow and highlight streaks, all in linear light.
vec3 soft(vec2 p) { return texture(uSoft, toSource(p)).rgb; }
vec3 wide(vec2 p) { return texture(uWide, toSource(p)).rgb; }
vec3 glow(vec2 p) { return texture(uGlow, toSource(p)).rgb; }
vec3 streak(vec2 p) { return texture(uStreak, toSource(p)).rgb; }
vec3 light(vec2 p) {
    if (uBlurred >= 1.0) return wide(p);
    vec3 sharp = toLinear(texture(uFrame, toSource(p)).rgb);
    return uBlurred > 0.0 ? mix(sharp, wide(p), uBlurred) : sharp;
}

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

vec3 screen(vec3 a, vec3 b) {
    return a + b - a * b;
}

// Keep dark detail visible under diffusion on the smaller front sensor.
vec3 diffuse(vec3 c, vec3 veil) {
    float lift = mix(1.0, smoothstep(0.0, 0.24, luma(c)), uSelfie);
    return screen(c, veil * lift);
}

// 1 if the first channel clearly leads the other two, and 0 if it doesn't lead.
float hueWeight(float main, float second, float third) {
    return clamp(1.6 * (main - max(second, third)) / max(main, 0.05), 0.0, 1.0);
}

// PCG3D hash, remapped to -1..1.
vec3 hash(vec2 cell) {
    uvec3 v = uvec3(ivec3(ivec2(cell), uSeed)) * 1664525u + 1013904223u;
    v.x += v.y * v.z;
    v.y += v.z * v.x;
    v.z += v.x * v.y;
    v ^= v >> 16u;
    v.x += v.y * v.z;
    v.y += v.z * v.x;
    v.z += v.x * v.y;
    return vec3(v >> 8u) / 8388607.5 - 1.0;
}

// Keep grain out of clipped blacks and whites where JPEG compression turns it into speckles.
float grainWeight(vec3 c) {
    float tone = clamp(luma(c), 0.0, 1.0);
    return (4.0 - uSelfie) * tone * (1.0 - tone);
}

// Smooth noise. The size is in pixels of a 1080 px wide frame, so every output shows the same grain.
vec3 grain(float size) {
    vec2 p = uv * uOutSize * (1080.0 + 360.0 * uSelfie) / (size * min(uOutSize.x, uOutSize.y));
    vec2 cell = floor(p);
    vec2 f = p - cell;
    f = f * f * (3.0 - 2.0 * f);
    vec3 bottom = mix(hash(cell), hash(cell + vec2(1.0, 0.0)), f.x);
    vec3 top = mix(hash(cell + vec2(0.0, 1.0)), hash(cell + vec2(1.0, 1.0)), f.x);
    return mix(bottom, top, f.y) * uDetail;
}

vec3 lutPosition(vec3 c, vec3 low, vec3 high, float size) {
    return (clamp((c - low) / (high - low), 0.0, 1.0) * (size - 1.0) + 0.5) / size;
}

vec3 applyLuts(vec3 c) {
    vec3 graded = c;
    if (uLutSize > 0.0) graded = texture(uLut, lutPosition(c, uLutMin, uLutMax, uLutSize)).rgb;
    if (uLutMix >= 1.0) return graded;
    vec3 old = c;
    if (uOldLutSize > 0.0) old = texture(uOldLut, lutPosition(c, uOldLutMin, uOldLutMax, uOldLutSize)).rgb;
    return mix(old, graded, uLutMix);
}

// Marks the sharpest edges. It is only drawn on the preview, never in photos or videos.
vec3 markFocus(vec3 c) {
    vec2 d = min(uOutSize.x, uOutSize.y) / (1080.0 * uOutSize);
    float x = luma(light(uv + vec2(d.x, 0.0))) - luma(light(uv - vec2(d.x, 0.0)));
    float y = luma(light(uv + vec2(0.0, d.y))) - luma(light(uv - vec2(0.0, d.y)));
    float edge = length(vec2(x, y)) / (luma(light(uv)) + 0.08);
    return mix(c, vec3(1.0, 0.24, 0.2), uPeaking * smoothstep(0.35, 0.6, edge));
}
"""

/** The full grade. It is generated from [Effects.all], so a new effect needs no change here. */
val GRADE_FRAGMENT = buildString {
    append(FRAGMENT_HEADER)
    append(TRANSFER)
    Effects.all.forEach { append("uniform float ${it.uniform};\n") }
    append(GRADE_HELPERS)
    Effects.all.filter { it.glsl.isNotEmpty() }.forEach { effect ->
        append("vec3 fx_${effect.id}(vec3 c, float a) {\n${effect.glsl}\nreturn c;\n}\n")
    }
    append("void main() {\n")
    append("vec3 c = light(uv);\n")
    appendStage(Stage.Light)
    append("c = toDisplay(c);\n")
    appendStage(Stage.Tone)
    append("c = applyLuts(c);\n")
    appendStage(Stage.Finish)
    append("if (uPeaking > 0.0) c = markFocus(c);\n")
    // Less than one 8-bit step of noise keeps hazy gradients free of banding.
    append("c += hash(gl_FragCoord.xy + 0.5) * uDetail / 510.0;\n")
    append("outColor = vec4(clamp(c, 0.0, 1.0), 1.0);\n")
    append("}\n")
}

val Effect.uniform get() = "u_$id"

private fun StringBuilder.appendStage(stage: Stage) {
    Effects.all.filter { it.stage == stage && it.glsl.isNotEmpty() }.forEach { effect ->
        append("if (${effect.uniform} != 0.0) c = fx_${effect.id}(c, ${effect.uniform});\n")
    }
}
