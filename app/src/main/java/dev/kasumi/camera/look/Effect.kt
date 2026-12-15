package dev.kasumi.camera.look

enum class EffectGroup(val label: String) {
    Color("Color"),
    Tone("Tone"),
    Light("Light"),
    Dream("Dream"),
}

/** When an effect runs: on linear light, on display values before the LUT, or after the LUT. */
enum class Stage { Light, Tone, Finish }

/**
 * One effect. [glsl] edits `vec3 c` with the amount `float a`, which is 0..1, or -1..1 if [bipolar].
 * It can use `uv` and the helpers in `LookShader`: light, soft, wide, glow, streak, luma, screen,
 * hueWeight, grain. An effect with no [glsl] changes how the helpers or the glow work.
 *
 * To add an effect, add one entry to [Effects.all]. The shader, the panel, photos and video follow.
 */
class Effect(
    val id: String,
    val label: String,
    val group: EffectGroup,
    val stage: Stage,
    val initial: Float,
    val bipolar: Boolean = false,
    /** The amount that changes nothing. The shader uses it while the effect is off. */
    val neutral: Float = 0f,
    val glsl: String = "",
)

object Effects {

    const val EXPOSURE = "exposure"

    /** Bends straight lines outwards. The shader uses it wherever it reads the picture. */
    const val BARREL = "barrel"

    /** How bright a pixel must be to glow. The renderer uses it when it finds the highlights. */
    const val GLOW_THRESHOLD = "glowThreshold"

    /** The renderer only builds the streak texture while this is on. */
    const val STREAK = "streak"

    /** Effects run by stage, and in this order inside a stage. */
    val all = listOf(
        Effect(
            id = BARREL,
            label = "Barrel",
            group = EffectGroup.Dream,
            stage = Stage.Light,
            initial = 0.12f,
        ),
        Effect(
            id = GLOW_THRESHOLD,
            label = "Glow from",
            group = EffectGroup.Dream,
            stage = Stage.Light,
            initial = 0.8f,
            neutral = 0.63f,
        ),
        Effect(
            id = "chroma",
            label = "Chroma",
            group = EffectGroup.Color,
            stage = Stage.Light,
            initial = 0.5f,
            glsl = """
                vec2 shift = ((uv - 0.5) * 0.022 + vec2(0.0018, 0.0)) * a;
                c = vec3(light(uv + shift).r, c.g, light(uv - shift).b);
            """,
        ),
        Effect(
            id = "sharpness",
            label = "Sharpness",
            group = EffectGroup.Light,
            stage = Stage.Light,
            initial = 0.4f,
            glsl = """
                vec2 d = 1.2 * min(uOutSize.x, uOutSize.y) / (1080.0 * uOutSize);
                float near = luma(light(uv + vec2(d.x, 0.0)) + light(uv - vec2(d.x, 0.0)) +
                    light(uv + vec2(0.0, d.y)) + light(uv - vec2(0.0, d.y))) * 0.25;
                float edge = (luma(c) + 0.01) / (near + 0.01);
                c = min(c * clamp(pow(edge, 1.6 * a), 0.4, 2.5), 1.0);
            """,
        ),
        Effect(
            id = "clarity",
            label = "Clarity",
            group = EffectGroup.Light,
            stage = Stage.Light,
            initial = 0.4f,
            bipolar = true,
            glsl = """
                float base = luma(mix(soft(uv), wide(uv), 0.35));
                float detail = (luma(c) + 0.02) / (base + 0.02);
                c = min(c * clamp(pow(detail, 0.5 * a), 0.5, 2.0), 1.0);
            """,
        ),
        Effect(
            id = "softFocus",
            label = "Soft focus",
            group = EffectGroup.Dream,
            stage = Stage.Light,
            initial = 0.5f,
            glsl = """
                vec3 blur = soft(uv);
                float edge = abs(luma(c) - luma(blur));
                float diffusion = 0.32 * a / (1.0 + 8.0 * edge);
                // Let the glow spread without diffusing fine selfie detail into the background.
                c = diffuse(mix(c, blur, diffusion * (1.0 - 0.75 * uSelfie)), blur * 0.20 * a);
            """,
        ),
        Effect(
            id = "haze",
            label = "Haze",
            group = EffectGroup.Dream,
            stage = Stage.Light,
            initial = 0.5f,
            glsl = """
                // Add a veil without replacing the sharp image with the low-resolution blur.
                vec3 veil = wide(uv);
                c = diffuse(c, (veil * 0.30 + 0.014) * a);
            """,
        ),
        Effect(
            id = "bloom",
            label = "Bloom",
            group = EffectGroup.Dream,
            stage = Stage.Light,
            initial = 0.5f,
            glsl = """
                vec3 bloom = glow(uv) * 1.5 * a;
                c = diffuse(c, bloom / (1.0 + bloom));
            """,
        ),
        Effect(
            id = "halation",
            label = "Halation 1",
            group = EffectGroup.Dream,
            stage = Stage.Light,
            initial = 0.5f,
            glsl = """
                vec3 ring = vec3(1.0, 0.26, 0.07) * luma(glow(uv)) * 2.2 * a;
                c = diffuse(c, min(ring, 1.0) * (1.0 - 0.6 * luma(c)));
            """,
        ),
        Effect(
            id = "whiteHalation",
            label = "Halation 2",
            group = EffectGroup.Dream,
            stage = Stage.Light,
            initial = 0.3f,
            glsl = """
                float ring = min(luma(glow(uv)) * 2.2 * a, 1.0);
                c = diffuse(c, vec3(ring * (1.0 - 0.6 * luma(c))));
            """,
        ),
        Effect(
            id = STREAK,
            label = "Streak",
            group = EffectGroup.Dream,
            stage = Stage.Light,
            initial = 0.4f,
            glsl = """
                c = screen(c, min(vec3(0.16, 0.42, 1.0) * luma(streak(uv)) * 7.0 * a, 1.0));
            """,
        ),
        Effect(
            id = EXPOSURE,
            label = "Exposure",
            group = EffectGroup.Light,
            stage = Stage.Light,
            initial = 0.25f,
            bipolar = true,
            glsl = """
                float gain = exp2(2.0 * a);
                c = a > 0.0 ? 1.0 - pow(1.0 - c, vec3(gain)) : c * gain;
            """,
        ),
        Effect(
            id = "warmth",
            label = "Warmth",
            group = EffectGroup.Tone,
            stage = Stage.Light,
            initial = 0.3f,
            bipolar = true,
            glsl = """
                vec3 gain = vec3(1.0 + 0.28 * a, 1.0 + 0.03 * a, 1.0 - 0.28 * a);
                c = min(c * gain / luma(gain), 1.0);
            """,
        ),
        Effect(
            id = "tint",
            label = "Tint",
            group = EffectGroup.Tone,
            stage = Stage.Light,
            initial = 0.3f,
            bipolar = true,
            glsl = """
                vec3 gain = vec3(1.0 + 0.14 * a, 1.0 - 0.14 * a, 1.0 + 0.14 * a);
                c = min(c * gain / luma(gain), 1.0);
            """,
        ),
        Effect(
            id = "brightness",
            label = "Brightness",
            group = EffectGroup.Light,
            stage = Stage.Tone,
            initial = 0.25f,
            bipolar = true,
            glsl = """
                c = pow(c, vec3(exp2(-0.9 * a)));
            """,
        ),
        Effect(
            id = "contrast",
            label = "Contrast",
            group = EffectGroup.Tone,
            stage = Stage.Tone,
            initial = 0.3f,
            bipolar = true,
            glsl = """
                vec3 steep = c * c * (3.0 - 2.0 * c);
                vec3 flatter = 0.5 + (c - 0.5) * 0.5;
                c = a > 0.0 ? mix(c, steep, a) : mix(c, flatter, -a);
            """,
        ),
        Effect(
            id = "highlights",
            label = "Highlights",
            group = EffectGroup.Tone,
            stage = Stage.Tone,
            initial = -0.4f,
            bipolar = true,
            glsl = """
                c = clamp(c * (1.0 + 0.32 * a * smoothstep(0.4, 1.0, luma(c))), 0.0, 1.0);
            """,
        ),
        Effect(
            id = "shadows",
            label = "Shadows",
            group = EffectGroup.Tone,
            stage = Stage.Tone,
            initial = 0.4f,
            bipolar = true,
            glsl = """
                float mask = 1.0 - smoothstep(0.0, 0.55, luma(c));
                c = clamp(c + c * (1.0 - c) * mask * 0.95 * a, 0.0, 1.0);
            """,
        ),
        Effect(
            id = "blacks",
            label = "Blacks",
            group = EffectGroup.Tone,
            stage = Stage.Tone,
            initial = -0.2f,
            bipolar = true,
            glsl = """
                // 100% moves the black point by 15%: down crushes the shadows, and up lifts them.
                float point = 0.15 * abs(a);
                c = a < 0.0 ? max((c - point) / (1.0 - point), 0.0) : mix(vec3(point), vec3(1.0), c);
            """,
        ),
        Effect(
            id = "redSaturation",
            label = "Reds",
            group = EffectGroup.Color,
            stage = Stage.Tone,
            initial = 0.3f,
            bipolar = true,
            glsl = """
                c = clamp(mix(vec3(luma(c)), c, 1.0 + a * hueWeight(c.r, c.g, c.b)), 0.0, 1.0);
            """,
        ),
        Effect(
            id = "greenSaturation",
            label = "Greens",
            group = EffectGroup.Color,
            stage = Stage.Tone,
            initial = 0.3f,
            bipolar = true,
            glsl = """
                c = clamp(mix(vec3(luma(c)), c, 1.0 + a * hueWeight(c.g, c.r, c.b)), 0.0, 1.0);
            """,
        ),
        Effect(
            id = "blueSaturation",
            label = "Blues",
            group = EffectGroup.Color,
            stage = Stage.Tone,
            initial = 0.3f,
            bipolar = true,
            glsl = """
                c = clamp(mix(vec3(luma(c)), c, 1.0 + a * hueWeight(c.b, c.r, c.g)), 0.0, 1.0);
            """,
        ),
        Effect(
            id = "vibrance",
            label = "Vibrance",
            group = EffectGroup.Light,
            stage = Stage.Tone,
            initial = 0.4f,
            bipolar = true,
            glsl = """
                float spread = max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b));
                c = clamp(mix(vec3(luma(c)), c, 1.0 + a * (1.0 - spread)), 0.0, 1.0);
            """,
        ),
        Effect(
            id = "saturation",
            label = "Saturation",
            group = EffectGroup.Light,
            stage = Stage.Tone,
            initial = 0.25f,
            bipolar = true,
            glsl = """
                c = clamp(mix(vec3(luma(c)), c, 1.0 + a), 0.0, 1.0);
            """,
        ),
        Effect(
            id = "mono",
            label = "B&W 1",
            group = EffectGroup.Color,
            stage = Stage.Finish,
            initial = 1f,
            glsl = """
                c = mix(c, vec3(dot(c, vec3(0.36, 0.5, 0.14))), a);
            """,
        ),
        Effect(
            id = "redMono",
            label = "B&W 2",
            group = EffectGroup.Color,
            stage = Stage.Finish,
            initial = 1f,
            glsl = """
                c = mix(c, vec3(dot(c, vec3(0.6, 0.3, 0.1))), a);
            """,
        ),
        Effect(
            id = "negative",
            label = "Negative",
            group = EffectGroup.Color,
            stage = Stage.Finish,
            initial = 1f,
            glsl = """
                c = mix(c, 1.0 - c, a);
            """,
        ),
        Effect(
            id = "teal",
            label = "Teal",
            group = EffectGroup.Dream,
            stage = Stage.Finish,
            initial = 0.5f,
            glsl = """
                vec3 teal = c * vec3(0.7, 1.01, 1.08) + vec3(0.0, 0.022, 0.04);
                float warm = smoothstep(0.0, 0.4, c.r - c.b);
                c = min(mix(c, teal, a * (1.0 - 0.55 * warm)), 1.0);
            """,
        ),
        Effect(
            id = "pastel",
            label = "Pastel",
            group = EffectGroup.Dream,
            stage = Stage.Finish,
            initial = 0.5f,
            glsl = """
                vec3 milk = mix(vec3(luma(c)), c, 0.64);
                milk = 0.2 + 0.76 * pow(milk, vec3(0.84));
                milk += mix(vec3(-0.012, 0.004, 0.02), vec3(0.018, -0.002, 0.012), luma(c));
                c = mix(c, milk, a);
            """,
        ),
        Effect(
            id = "fade",
            label = "Fade",
            group = EffectGroup.Tone,
            stage = Stage.Finish,
            initial = 0.5f,
            glsl = """
                c = mix(vec3(0.15, 0.155, 0.17) * a, vec3(1.0 - 0.05 * a), c);
            """,
        ),
        Effect(
            id = "vignette",
            label = "Vignette 1",
            group = EffectGroup.Light,
            stage = Stage.Finish,
            initial = 0.5f,
            glsl = """
                float radius = length(uv - 0.5) * 1.4142;
                c *= 1.0 - 0.8 * a * smoothstep(0.3, 1.1, radius);
            """,
        ),
        Effect(
            id = "roundVignette",
            label = "Vignette 2",
            group = EffectGroup.Light,
            stage = Stage.Finish,
            initial = 0.35f,
            glsl = """
                float radius = length((uv - 0.5) * uOutSize) * 2.0 / length(uOutSize);
                c *= 1.0 - 0.95 * a * smoothstep(0.15, 1.0, radius);
            """,
        ),
        Effect(
            id = "grain",
            label = "Grain 1",
            group = EffectGroup.Light,
            stage = Stage.Finish,
            initial = 0.4f,
            glsl = """
                c += grain(1.3).r * grainWeight(c) * 0.18 * a;
            """,
        ),
        Effect(
            id = "filmGrain",
            label = "Grain 2",
            group = EffectGroup.Dream,
            stage = Stage.Finish,
            initial = 0.6f,
            glsl = """
                vec3 clumps = grain(1.7) * 0.6 + grain(3.4) * 0.55;
                c += mix(vec3(clumps.g), clumps, 0.15) * grainWeight(c) * 0.26 * a;
            """,
        ),
        Effect(
            id = "coarseGrain",
            label = "Grain 3",
            group = EffectGroup.Dream,
            stage = Stage.Finish,
            initial = 0.3f,
            glsl = """
                float clumps = grain(2.4).g * 0.7 + grain(4.6).g * 0.5;
                c += clumps * grainWeight(c) * 0.36 * a;
            """,
        ),
    )

    val ids = all.map { it.id }

    /**
     * The effects that live in Pro Adjust, as sliders. The Effects panel shows every other effect, so each
     * effect has exactly one place. Modes set these through Pro Adjust too.
     */
    val adjustable = listOf(
        EXPOSURE, "contrast", "highlights", "shadows", "saturation", "warmth", "tint",
        "clarity", "sharpness", "bloom", "halation", "grain", "vignette",
    ).map { id -> all.first { it.id == id } }

    /** The effects in the Effects panel: all but [adjustable]. */
    val panel = all - adjustable.toSet()
}
