package app.glasslauncher.glass

import android.graphics.RuntimeShader
import android.util.Log

/**
 * AGSL sources. Both are compiled lazily and wrapped in try/catch so a driver
 * that rejects them can never crash the launcher: it just falls back to the
 * static frosted look.
 */
object GlassShaders {

    /**
     * Liquid glass: a rounded-rect lens over the (1/4 resolution, pre-blurred)
     * wallpaper. Near the rim the surface bends like a convex bevel, so the
     * rim shows background squeezed in from just outside the shape (refraction;
     * possible because we sample the whole wallpaper, not a clipped layer), the
     * three colour channels are
     * pulled by slightly different amounts (chromatic aberration), and a thin
     * specular rim catches the light.
     *
     * Coordinates: `xy` is local to the surface; `uOrigin` is the surface's
     * top-left in root/window pixels, which is the space the wallpaper child
     * shader is mapped into.
     */
    const val GLASS = """
uniform shader wallpaper;
uniform float2 uSize;
uniform float2 uOrigin;
uniform float uRadius;
uniform float uBevel;
uniform float uRefract;
uniform float uDispersion;
uniform float uSaturation;
uniform float uHighlight;
uniform float uEdgeShade;
uniform float4 uTint;

float sdRoundRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
}

float2 roundRectNormal(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    float2 s = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
    if (q.x > 0.0 && q.y > 0.0) {
        return s * normalize(q);
    }
    return q.x > q.y ? float2(s.x, 0.0) : float2(0.0, s.y);
}

half4 main(float2 xy) {
    float2 halfSize = uSize * 0.5;
    float2 p = xy - halfSize;
    float d = sdRoundRect(p, halfSize, uRadius);
    float coverage = clamp(0.5 - d, 0.0, 1.0);
    if (coverage <= 0.0) {
        return half4(0.0);
    }
    float2 n = roundRectNormal(p, halfSize, uRadius);

    // 0 at the rim, 1 where the flat top of the glass starts.
    float depth = clamp(-d / uBevel, 0.0, 1.0);
    float k = 1.0 - depth;
    // Circular bevel profile: steep at the rim, flat in the middle.
    float bend = 1.0 - sqrt(max(1.0 - k * k, 0.0));

    float2 base = uOrigin + xy;
    float2 disp = n * bend * uRefract;
    float3 c;
    if (uDispersion > 0.001) {
        float2 spread = disp * uDispersion;
        half4 sr = wallpaper.eval(base + disp + spread);
        half4 sg = wallpaper.eval(base + disp);
        half4 sb = wallpaper.eval(base + disp - spread);
        c = float3(float(sr.r), float(sg.g), float(sb.b));
    } else {
        half4 s0 = wallpaper.eval(base + disp);
        c = float3(s0.rgb);
    }

    // Vibrancy + tint.
    float luma = dot(c, float3(0.2126, 0.7152, 0.0722));
    c = mix(float3(luma), c, uSaturation);
    c = mix(c, uTint.rgb, uTint.a);

    // Lighting from the top-left. The rim lights up on both the lit side and the
    // opposite side (light travelling through the glass), like iOS.
    float2 lightDir = normalize(float2(-0.55, -0.85));
    float facing = dot(n, lightDir);
    float rim = 1.0 - smoothstep(0.0, 2.2, -d);
    float spec = rim * (0.2 + 0.8 * pow(abs(facing), 1.5));
    float innerGlow = bend * bend * max(facing, 0.0) * 0.45;
    // Soft sheen across the top of the surface.
    float sheen = 0.1 * (1.0 - smoothstep(0.0, uSize.y * 0.55, xy.y));
    c += float3(uHighlight * (spec + innerGlow + sheen));
    c *= 1.0 - uEdgeShade * bend * (0.4 + 0.6 * max(-facing, 0.0));

    c = clamp(c, 0.0, 1.0);
    return half4(half3(c * coverage), half(coverage));
}
"""

    /**
     * Jelly wobble applied as a RenderEffect to an icon tile while it springs
     * back after a press. `uAmp` is in pixels and oscillates around zero.
     */
    const val WOBBLE = """
uniform shader content;
uniform float2 uSize;
uniform float uAmp;

half4 main(float2 xy) {
    float2 c = uSize * 0.5;
    float2 p = xy - c;
    float radius = max(min(c.x, c.y), 1.0);
    float r = length(p) / radius;
    float2 dir = r > 0.0001 ? p / (r * radius) : float2(0.0);
    float k = sin(clamp(r, 0.0, 1.0) * 3.14159265);
    return content.eval(xy - dir * k * uAmp);
}
"""

    private const val TAG = "GlassShaders"

    @Volatile private var glassBroken = false
    @Volatile private var wobbleBroken = false

    fun newGlass(): RuntimeShader? {
        if (glassBroken) return null
        return try {
            RuntimeShader(GLASS)
        } catch (t: Throwable) {
            Log.w(TAG, "Glass shader unavailable, using frosted fallback", t)
            glassBroken = true
            null
        }
    }

    fun newWobble(): RuntimeShader? {
        if (wobbleBroken) return null
        return try {
            RuntimeShader(WOBBLE)
        } catch (t: Throwable) {
            Log.w(TAG, "Wobble shader unavailable", t)
            wobbleBroken = true
            null
        }
    }
}
