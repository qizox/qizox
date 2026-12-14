package app.glasslauncher.glass

import android.graphics.RuntimeShader
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect

/**
 * A glass lens drawn over a layer's own content, as a RenderEffect: the
 * layer content (track, fill, labels) is what the lens refracts. Used by the
 * slider thumb, toggle knob, segmented droplet and the scrubber bubble.
 * Only evaluated while the owning layer redraws (i.e. while it moves).
 */
class LensFx {
    private var shader: RuntimeShader? = null
    private var tried = false

    val available: Boolean
        get() {
            ensure()
            return shader != null
        }

    private fun ensure() {
        if (!tried) {
            tried = true
            shader = GlassShaders.newLens()
        }
    }

    /**
     * @param a main shape (capsule) in layer px; [b] optional second shape
     *   that merges with it like a droplet ([merge] = smooth-min radius).
     * @param lens 0 = solid knob of [knob] colour, 1 = clear magnifying lens.
     */
    fun effect(
        env: GlassEnv,
        a: Rect,
        b: Rect? = null,
        merge: Float = 0f,
        lens: Float,
        knob: Color,
        magnify: Float,
        refractDp: Float = 6f,
        shadowAlpha: Float = 0.22f,
    ): ComposeRenderEffect? {
        ensure()
        val rs = shader ?: return null
        val d = env.density
        val l = env.light.direction
        val t = env.tokens
        rs.setFloatUniform("uShapeA", a.center.x, a.center.y, a.width, a.height)
        if (b != null) {
            rs.setFloatUniform("uShapeB", b.center.x, b.center.y, b.width, b.height)
        } else {
            rs.setFloatUniform("uShapeB", 0f, 0f, 0f, 0f)
        }
        rs.setFloatUniform("uMerge", merge)
        rs.setFloatUniform("uDp", d)
        rs.setFloatUniform("uLens", lens.coerceIn(0f, 1f))
        rs.setFloatUniform("uKnob", knob.red * knob.alpha, knob.green * knob.alpha, knob.blue * knob.alpha, knob.alpha)
        rs.setFloatUniform("uMagnify", magnify)
        rs.setFloatUniform("uRefract", refractDp * d)
        rs.setFloatUniform("uLight", l.x, l.y)
        rs.setFloatUniform("uSpecular", (t.specular + 0.1f).coerceAtMost(0.9f))
        rs.setFloatUniform("uEdgeDark", t.edgeDark * 0.6f)
        rs.setFloatUniform("uShadow", 2f * d, 8f * d, shadowAlpha, 0f)
        val tint = if (t.dark) 0.10f else 0.35f
        rs.setFloatUniform("uTint", 1f, 1f, 1f, tint)
        return GlassShaders.shaderEffect(rs, "content")?.asComposeRenderEffect()
    }
}
