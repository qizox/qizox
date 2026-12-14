package app.glasslauncher.glass

import android.graphics.RuntimeShader
import android.util.Log

/**
 * AGSL sources. All are compiled lazily and wrapped in try/catch so a driver
 * that rejects them can never crash the launcher: it falls back to the static
 * frosted look, and Settings shows why.
 */
object GlassShaders {

    /**
     * Liquid glass. The surface is modelled as a thick slab whose rim is a
     * rounded dome ([uBevel] wide):
     *  - the flat middle shows the *sharp* wallpaper, slightly magnified;
     *  - over the dome the background is bent hard, pulled in from beyond the
     *    edge, with R/G/B bent by different amounts (dispersion);
     *  - a little of the 1/4-res blurred copy is mixed in ([uFrost]);
     *  - the rim is luminous (Fresnel), with a crisp specular line where it
     *    faces the light and a fainter one opposite;
     *  - [uPress]/[uTouch] add a soft bloom under the finger and thicken the lens;
     *  - [uSag] lets the top edge dip like liquid while the drawer is dragged.
     *
     * `xy` is local to the surface; [uOrigin] is its top-left in root pixels,
     * the space both wallpaper shaders are mapped into.
     */
    const val GLASS = """
uniform shader sharp;
uniform shader frost;
uniform float2 uSize;
uniform float2 uOrigin;
uniform float uRadius;
uniform float uBevel;
uniform float uRefract;
uniform float uMagnify;
uniform float uDispersion;
uniform float uFrost;
uniform float uSaturation;
uniform float uHighlight;
uniform float4 uTint;
uniform float uPress;
uniform float2 uTouch;
uniform float uSag;

float sdRoundRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
}

half4 main(float2 xy) {
    float2 hs = uSize * 0.5;
    float2 p = xy - hs;

    // Liquid sag: the middle of the top edge dips while the sheet moves fast.
    if (uSag > 0.0) {
        float tx = clamp(1.0 - (p.x / hs.x) * (p.x / hs.x), 0.0, 1.0);
        float wy = clamp(-p.y / hs.y, 0.0, 1.0);
        p.y -= uSag * tx * wy;
    }

    float d = sdRoundRect(p, hs, uRadius);
    float coverage = clamp(0.5 - d, 0.0, 1.0);
    if (coverage <= 0.0) {
        return half4(0.0);
    }

    // Outward surface normal (gradient of the rounded-rect distance).
    float2 q = abs(p) - hs + float2(uRadius);
    float2 sgn = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
    float2 n;
    if (q.x > 0.0 && q.y > 0.0) {
        n = sgn * normalize(q);
    } else {
        n = q.x > q.y ? float2(sgn.x, 0.0) : float2(0.0, sgn.y);
    }

    // 0 on the flat top, 1 at the very rim; circular dome profile.
    float depth = clamp(-d / uBevel, 0.0, 1.0);
    float k = 1.0 - depth;
    float bend = 1.0 - sqrt(max(1.0 - k * k, 0.0));
    float edge = k * k;

    // Lens: magnify the middle, bend the dome outward toward the edge.
    float mag = uMagnify * (1.0 + uPress * 0.8);
    float2 center = uOrigin + hs;
    float2 lensP = p * (1.0 - mag);
    float2 disp = n * (bend * uRefract * (1.0 + uPress * 0.35));
    float2 base = center + lensP + disp;

    float3 c;
    if (uDispersion > 0.001) {
        float2 spread = n * (bend * uRefract * uDispersion);
        half4 sr = sharp.eval(base + spread);
        half4 sg = sharp.eval(base);
        half4 sb = sharp.eval(base - spread);
        c = float3(float(sr.r), float(sg.g), float(sb.b));
    } else {
        half4 s0 = sharp.eval(base);
        c = float3(s0.rgb);
    }
    half4 fz = frost.eval(base);
    c = mix(c, float3(fz.rgb), clamp(uFrost + edge * 0.25, 0.0, 1.0));

    // Vibrancy, a touch of lift, then tint.
    float luma = dot(c, float3(0.2126, 0.7152, 0.0722));
    c = mix(float3(luma), c, uSaturation);
    c = c * 1.04 + 0.02;
    c = mix(c, uTint.rgb, uTint.a);

    // Light comes from the top-left.
    float2 L = normalize(float2(-0.55, -0.83));
    float facing = dot(n, L);
    float inward = -d;
    float rimLine = 1.0 - smoothstep(0.0, 1.8, inward);
    float rimSoft = 1.0 - smoothstep(0.0, uBevel * 0.45, inward);
    float spec = rimLine * (0.35 + 0.65 * max(facing, 0.0)) + rimLine * 0.45 * max(-facing, 0.0);
    float fresnel = rimSoft * rimSoft * 0.22;
    float glint = pow(max(facing, 0.0), 6.0) * rimSoft * 0.55;
    float sheen = 0.07 * (1.0 - smoothstep(0.0, uSize.y * 0.6, xy.y));
    float shade = edge * max(-facing, 0.0) * 0.10;

    float2 tp = (xy - uTouch) / max(min(uSize.x, uSize.y) * 0.55, 1.0);
    float bloom = uPress * exp(-dot(tp, tp) * 2.0) * 0.28;

    c += float3(uHighlight * (spec + fresnel + glint + sheen) + bloom);
    c *= 1.0 - shade;
    c = clamp(c, 0.0, 1.0);
    return half4(half3(c * coverage), half(coverage));
}
"""

    /**
     * Glass coating for full-bleed colour icons: no background, only light.
     * Luminous rim, specular line, glint and sheen, drawn over the icon so it
     * reads as a piece of glass (the iOS 26 default icon look).
     */
    const val COAT = """
uniform float2 uSize;
uniform float uRadius;
uniform float uHighlight;
uniform float uPress;
uniform float2 uTouch;

half4 main(float2 xy) {
    float2 hs = uSize * 0.5;
    float2 p = xy - hs;
    float2 q = abs(p) - hs + float2(uRadius);
    float d = min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - uRadius;
    float coverage = clamp(0.5 - d, 0.0, 1.0);
    if (coverage <= 0.0) {
        return half4(0.0);
    }
    float2 sgn = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
    float2 n;
    if (q.x > 0.0 && q.y > 0.0) {
        n = sgn * normalize(q);
    } else {
        n = q.x > q.y ? float2(sgn.x, 0.0) : float2(0.0, sgn.y);
    }
    float2 L = normalize(float2(-0.55, -0.83));
    float facing = dot(n, L);
    float inward = -d;
    float bevel = min(hs.x, hs.y) * 0.5;
    float rimLine = 1.0 - smoothstep(0.0, 1.8, inward);
    float rimSoft = 1.0 - smoothstep(0.0, bevel * 0.5, inward);
    float a = rimLine * (0.45 + 0.55 * max(facing, 0.0)) + rimLine * 0.4 * max(-facing, 0.0);
    a += rimSoft * rimSoft * 0.18;
    a += pow(max(facing, 0.0), 6.0) * rimSoft * 0.5;
    a += 0.16 * (1.0 - smoothstep(0.0, uSize.y * 0.5, xy.y));
    float2 tp = (xy - uTouch) / max(min(uSize.x, uSize.y) * 0.55, 1.0);
    a += uPress * exp(-dot(tp, tp) * 2.0) * 0.3;
    a = clamp(a * uHighlight, 0.0, 1.0) * coverage;
    return half4(half(a), half(a), half(a), half(a));
}
"""

    /**
     * Jelly wobble applied as a RenderEffect to an icon while it springs back
     * after a press. `uAmp` is in pixels and oscillates around zero.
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
    @Volatile private var coatBroken = false
    @Volatile private var wobbleBroken = false

    /** Why the glass shader could not be used on this device, if it failed. */
    @Volatile var glassError: String? = null
        private set

    fun newGlass(): RuntimeShader? {
        if (glassBroken) return null
        return try {
            RuntimeShader(GLASS)
        } catch (t: Throwable) {
            Log.w(TAG, "Glass shader unavailable, using frosted fallback", t)
            glassError = t.message?.lineSequence()?.firstOrNull() ?: t.javaClass.simpleName
            glassBroken = true
            null
        }
    }

    fun newCoat(): RuntimeShader? {
        if (coatBroken) return null
        return try {
            RuntimeShader(COAT)
        } catch (t: Throwable) {
            Log.w(TAG, "Coat shader unavailable", t)
            coatBroken = true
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
