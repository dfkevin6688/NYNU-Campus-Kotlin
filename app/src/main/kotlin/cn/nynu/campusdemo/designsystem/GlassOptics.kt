package cn.nynu.campusdemo.designsystem

import android.graphics.RenderEffect as PlatformEffect
import android.graphics.RuntimeShader
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect

// Isolate API 33 types so older devices can load the navigation and its Canvas fallback.
internal fun interface GlassFilter {
    fun frame(w: Float, h: Float, x: Float, halfWidth: Float, motion: Float): RenderEffect
}

@RequiresApi(33)
internal class GlassOptics(density: Float, dark: Boolean) : GlassFilter {
    private val lens = RuntimeShader(GLASS).apply {
        setFloatUniform("dp", density)
        setFloatUniform("night", if (dark) 1f else 0f)
    }
    override fun frame(w: Float, h: Float, x: Float, halfWidth: Float, motion: Float): RenderEffect {
        lens.setFloatUniform("extent", w, h)
        lens.setFloatUniform("selection", x, halfWidth, motion)
        // Android snapshots uniforms when constructing the effect. Only the small strip is filtered.
        return PlatformEffect.createRuntimeShaderEffect(lens, "page").asComposeRenderEffect()
    }
}

// One optical surface. The selection changes curvature and tint in that same surface.
// Distances below are in dp, independent of screen density.
private const val GLASS = """
uniform shader page;
uniform float dp;
uniform float night;
uniform float2 extent;
uniform float3 selection;

float2 capsule(float2 p, float2 halfSize) {
    float2 segment = max(halfSize - min(halfSize.x, halfSize.y), float2(0.0));
    return p - clamp(p, -segment, segment);
}

float glint(float2 n, float2 light) {
    float a = dot(n, light);
    return 0.18 + 0.82 * pow(abs(a), 3.0);
}

half4 main(float2 pixel) {
    float2 mid = extent * 0.5;
    float2 p = (pixel - mid) / dp;
    float2 outer = mid / dp;
    float2 edge = capsule(p, outer);
    float d = outer.y - length(edge);
    if (d < -1.0) return half4(0.0);
    float2 n = edge / max(length(edge), 0.001);
    float motion = abs(selection.z);
    float2 local = float2((pixel.x - selection.x) / dp, p.y);
    float2 bounds = float2(selection.y / dp, outer.y - 3.5 - motion * 1.2);
    float2 bead = capsule(local, bounds);
    float inset = min(bounds.x, bounds.y) - length(bead);
    float2 bn = bead / max(length(bead), 0.001);
    float inside = smoothstep(-0.45, 0.45, inset);
    float y = p.y / outer.y;
    float edgeRoll = 1.0 - smoothstep(0.0, 12.5, d);
    float innerRoll = inside * (1.0 - smoothstep(0.0, 9.0, inset));
    float2 bend = n * edgeRoll * 10.5 + bn * innerRoll * (4.0 + 2.0 * motion);
    float2 samplePoint = pixel - dp * (bend + local * inside * (0.055 + 0.04 * motion));
    float3 src = float3(page.eval(samplePoint).rgb);
    float3 sky = mix(float3(0.85, 0.94, 1.0), float3(0.076, 0.16, 0.25), night);
    float3 ink = mix(float3(0.22, 0.51, 0.77), float3(0.03, 0.08, 0.16), night);
    float3 light = mix(float3(1.0), float3(0.60, 0.82, 1.0), night);
    float3 base = mix(src, sky, 0.16 + 0.075 * night);
    float2 lamp = normalize(float2(-0.56 + selection.z * 0.32, -0.83));
    float shine = glint(n, lamp);
    float falloff = exp(-abs(d - 4.1) * 0.39);
    base = mix(base, ink, 0.16 * falloff + 0.03 * max(y, 0.0));
    base = mix(base, light, (0.055 + 0.21 * edgeRoll) * shine * (1.0 - 0.48 * night));
    base = mix(base, light, (1.0 - smoothstep(0.7, 1.55, d)) * (0.32 + 0.62 * shine));
    base += float3(0.05,0.08,0.10) * pow(max(0.0, -y), 4.0) * (1.0 - 0.64 * night);

    if (inset < -14.0) return half4(clamp(base, 0.0, 1.0), 1.0);
    // Pool of light at the selected tab, with a bright leading edge and a soft lower caustic.
    float2 q = local / max(bounds, float2(0.001));
    float focus = exp(-1.35 * dot(q - float2(0.18, 0.35), q - float2(0.18, 0.35)));
    float3 blue = mix(float3(0.38,0.72,1.0), float3(0.17,0.50,0.84), night);
    float3 chip = mix(base, blue, 0.17 + focus * 0.28 + motion * 0.10);
    chip = mix(chip, light, (0.08 + 0.43 * max(-q.y, 0.0)) * (1.0 - 0.62 * night));
    float sweep = exp(-2.6 * pow(abs(q.y + 0.6 + q.x * 0.34), 2.0) - 0.85 * q.x * q.x);
    chip = mix(chip, light, sweep * (0.27 + motion * 0.33) * (1.0 - 0.55 * night));
    float shadow = (1.0 - inside) * exp(-abs(inset) * 0.42) * (0.15 + 0.10 * bn.y);
    base = mix(base, ink, shadow);
    base = mix(base, chip, inside);
    float rim = glint(bn, lamp);
    float border = 1.0 - smoothstep(0.18, 1.2, abs(inset - 0.45));
    float gleam = exp(-abs(inset - 1.9) * 0.69);
    base = mix(base, light, clamp(border * (0.49 + 0.55 * rim) + gleam * rim * 0.33, 0.0, 1.0));
    return half4(clamp(base, 0.0, 1.0), 1.0);
}
"""
