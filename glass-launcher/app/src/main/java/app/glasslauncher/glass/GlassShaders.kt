package app.glasslauncher.glass

import android.content.Context
import android.graphics.RuntimeShader
import android.util.Log
import app.glasslauncher.R

/**
 * AGSL sources live in res/raw (glass_common is prepended to each), so the
 * exact same code can be previewed and tuned off-device. Shaders compile
 * lazily and inside try/catch: a driver that rejects one can never crash the
 * launcher; Diagnostics shows the error and glass falls back to frosted.
 */
object GlassShaders {
    private const val TAG = "GlassShaders"

    private var glassSrc: String? = null
    private var lensSrc: String? = null

    @Volatile var glassError: String? = null
        private set
    @Volatile var lensError: String? = null
        private set
    @Volatile private var glassBroken = false
    @Volatile private var lensBroken = false
    @Volatile private var wobbleBroken = false

    fun init(context: Context) {
        if (glassSrc != null) return
        val res = context.resources
        fun raw(id: Int) = res.openRawResource(id).bufferedReader().use { it.readText() }
        val common = raw(R.raw.glass_common)
        glassSrc = common + "\n" + raw(R.raw.glass)
        lensSrc = common + "\n" + raw(R.raw.lens_fx)
    }

    /** Compiles AGSL (Android 13+ syntax: `child.eval(p)`). */
    fun compile(src: String): RuntimeShader = RuntimeShader(src)

    @Volatile private var effectsBroken = false

    /**
     * A RenderEffect running [shader] over a layer's content, or null where
     * the renderer can't create one (then callers draw their plain version).
     */
    fun shaderEffect(shader: RuntimeShader, child: String): android.graphics.RenderEffect? {
        if (effectsBroken) return null
        return try {
            android.graphics.RenderEffect.createRuntimeShaderEffect(shader, child)
        } catch (t: Throwable) {
            Log.w(TAG, "Runtime shader effects unavailable", t)
            lensError = "This renderer can't run shader effects (${t.javaClass.simpleName})"
            effectsBroken = true
            null
        }
    }

    /** True until the glass shader has failed to compile on this device. */
    val glassAvailable get() = !glassBroken

    fun newGlass(): RuntimeShader? {
        if (glassBroken) return null
        val src = glassSrc ?: return null
        return try {
            compile(src)
        } catch (t: Throwable) {
            Log.w(TAG, "Glass shader unavailable, using frosted fallback", t)
            glassError = t.message?.lineSequence()?.firstOrNull() ?: t.javaClass.simpleName
            glassBroken = true
            null
        }
    }

    fun newLens(): RuntimeShader? {
        if (lensBroken) return null
        val src = lensSrc ?: return null
        return try {
            compile(src).also { if (shaderEffect(it, "content") == null) return null }
        } catch (t: Throwable) {
            Log.w(TAG, "Lens shader unavailable", t)
            lensError = t.message?.lineSequence()?.firstOrNull() ?: t.javaClass.simpleName
            lensBroken = true
            null
        }
    }

    /**
     * Jelly wobble applied as a RenderEffect to an icon while it springs back
     * after a press. `uAmp` is in pixels and oscillates around zero.
     */
    private const val WOBBLE = """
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

    fun newWobble(): RuntimeShader? {
        if (wobbleBroken || effectsBroken) return null
        return try {
            compile(WOBBLE)
        } catch (t: Throwable) {
            Log.w(TAG, "Wobble shader unavailable", t)
            wobbleBroken = true
            null
        }
    }
}
