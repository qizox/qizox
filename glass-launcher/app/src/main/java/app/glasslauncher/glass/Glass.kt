package app.glasslauncher.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.glasslauncher.data.GlassIntensity

/** How glass is drawn right now. */
enum class GlassMode {
    /** AGSL liquid-glass shader. */
    SHADER,
    /** Battery Saver (or no shader support): static frosted bitmap, no shader. */
    FROSTED,
    /** Glass intensity "Off": plain translucent fill. */
    PLAIN,
}

/** Global strength of the effect, from the intensity setting. */
@Immutable
data class GlassParams(
    val refractScale: Float,
    val magnify: Float,
    val dispersion: Float,
    val saturation: Float,
    val highlight: Float,
    /** Blur radius applied to the 1/4-resolution frost source, in source pixels. */
    val blurRadius: Int,
) {
    companion object {
        fun of(intensity: GlassIntensity) = when (intensity) {
            GlassIntensity.HIGH -> GlassParams(1.0f, 0.08f, 0.35f, 1.25f, 0.6f, 4)
            GlassIntensity.LOW -> GlassParams(0.55f, 0.04f, 0.12f, 1.12f, 0.42f, 4)
            GlassIntensity.OFF -> GlassParams(0f, 0f, 0f, 1f, 0f, 4)
        }
    }
}

/**
 * What the glass refracts, mapped into root pixel space. [sharp] is the
 * full-resolution wallpaper (already on the GPU, it is what we draw as the
 * background) and drives the lens; [source] is the 1/4-res blurred copy, used
 * for frost and for the Battery Saver look. Immutable and shared.
 */
class GlassBackdrop(val source: Bitmap, sharp: Bitmap?, val rootSize: IntSize) {
    val scaleX = rootSize.width / source.width.toFloat()
    val scaleY = rootSize.height / source.height.toFloat()

    val frostShader: BitmapShader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        filterMode = BitmapShader.FILTER_MODE_LINEAR
        setLocalMatrix(Matrix().apply { setScale(scaleX, scaleY) })
    }

    val sharpShader: BitmapShader = if (sharp == null) frostShader else
        BitmapShader(sharp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
            setLocalMatrix(Matrix().apply {
                setScale(rootSize.width / sharp.width.toFloat(), rootSize.height / sharp.height.toFloat())
            })
        }
}

@Immutable
data class GlassEnv(
    val backdrop: GlassBackdrop?,
    val mode: GlassMode,
    val params: GlassParams,
    val density: Float,
)

val LocalGlass = compositionLocalOf {
    GlassEnv(null, GlassMode.PLAIN, GlassParams.of(GlassIntensity.OFF), 1f)
}

object GlassTint {
    val Light = Color(1f, 1f, 1f, 0.07f)
    val Clear = Color(1f, 1f, 1f, 0.04f)
    val Dark = Color(0.03f, 0.03f, 0.07f, 0.42f)
    val Card = Color(0.04f, 0.04f, 0.08f, 0.34f)
}

/** Shape of the lens of one surface. */
@Immutable
data class Lens(
    /** Width of the curved rim. Wider = more dome-like. */
    val bevel: Dp,
    /** How far the rim bends the background. */
    val refract: Dp,
    /** 0 = crystal clear, 1 = fully frosted (blurred). */
    val frost: Float,
) {
    companion object {
        val Card = Lens(18.dp, 12.dp, 0.8f)
        val Dock = Lens(26.dp, 16.dp, 0.25f)
        val Sheet = Lens(30.dp, 22.dp, 0.85f)
        fun tile(size: Dp) = Lens(size * 0.42f, size * 0.22f, 0.12f)
    }
}

private val NoFloat: () -> Float = { 0f }
private val NoOffset: () -> Offset = { Offset.Unspecified }

/**
 * A liquid glass panel. The glass is drawn in its own layer with an offscreen
 * compositing strategy, so the GPU renders the shader once into a texture and
 * reuses that texture on every later frame. The shader only runs again when
 * this layer is invalidated: when its size or [origin] changes (it moved),
 * while [press]/[sag] are animating, or when the glass settings change.
 * While idle, nothing is redrawn at all.
 *
 * All the lambdas are read during draw only, so motion never recomposes.
 */
@Composable
fun GlassSurface(
    modifier: Modifier,
    cornerRadius: Dp,
    origin: () -> Offset,
    tint: Color = GlassTint.Light,
    lens: Lens = Lens.Card,
    press: () -> Float = NoFloat,
    touch: () -> Offset = NoOffset,
    sag: () -> Float = NoFloat,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val env = LocalGlass.current
    val drawer = remember { GlassDrawer() }
    Box(modifier) {
        Spacer(
            Modifier
                .matchParentSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawBehind {
                    drawer.draw(this, env, origin(), cornerRadius.toPx(), tint, lens, press(), touch(), sag())
                }
        )
        content()
    }
}

/** For glass that is placed by normal layout (settings cards, banners). */
@Composable
fun GlassSurfaceAuto(
    modifier: Modifier,
    cornerRadius: Dp,
    tint: Color = GlassTint.Card,
    lens: Lens = Lens.Card,
    content: @Composable BoxScope.() -> Unit = {},
) {
    var pos by remember { mutableStateOf(Offset.Zero) }
    GlassSurface(
        modifier = modifier.onGloballyPositioned { pos = it.positionInRoot() },
        cornerRadius = cornerRadius,
        origin = { pos },
        tint = tint,
        lens = lens,
        content = content,
    )
}

/**
 * Glossy glass coating drawn over a full-bleed colour icon: rim light,
 * specular glint, sheen. Cached in its own offscreen layer like the glass.
 */
@Composable
fun GlassCoat(
    modifier: Modifier,
    cornerRadius: Dp,
    press: () -> Float = NoFloat,
    touch: () -> Offset = NoOffset,
) {
    val env = LocalGlass.current
    val coat = remember { CoatDrawer() }
    Spacer(
        modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawBehind { coat.draw(this, env, cornerRadius.toPx(), press(), touch()) }
    )
}

/** Owns the paints and shader of one glass surface; no allocation per frame. */
class GlassDrawer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var runtime: RuntimeShader? = null
    private var runtimeTried = false
    private var frost: BitmapShader? = null
    private var frostSource: Bitmap? = null
    private val matrix = Matrix()

    fun draw(
        scope: DrawScope, env: GlassEnv, origin: Offset, radius: Float, tint: Color,
        lens: Lens, press: Float, touch: Offset, sag: Float,
    ) {
        val w = scope.size.width
        val h = scope.size.height
        if (w <= 0f || h <= 0f) return
        val backdrop = env.backdrop
        var mode = if (backdrop == null) GlassMode.PLAIN else env.mode
        if (mode == GlassMode.SHADER) {
            if (!runtimeTried) {
                runtimeTried = true
                runtime = GlassShaders.newGlass()
            }
            if (runtime == null) mode = GlassMode.FROSTED
        }
        val r = radius.coerceAtMost(minOf(w, h) / 2f)
        val d = env.density
        scope.drawIntoCanvas { c ->
            val canvas = c.nativeCanvas
            when (mode) {
                GlassMode.SHADER -> {
                    val p = env.params
                    val rs = runtime!!
                    val t = if (touch.isSpecified) touch else Offset(w / 2f, h / 2f)
                    rs.setInputShader("sharp", backdrop!!.sharpShader)
                    rs.setInputShader("frost", backdrop.frostShader)
                    rs.setFloatUniform("uSize", w, h)
                    rs.setFloatUniform("uOrigin", origin.x, origin.y)
                    rs.setFloatUniform("uRadius", r)
                    rs.setFloatUniform("uBevel", (lens.bevel.value * d).coerceIn(1f, minOf(w, h) / 2f))
                    rs.setFloatUniform("uRefract", lens.refract.value * d * p.refractScale)
                    rs.setFloatUniform("uMagnify", p.magnify)
                    rs.setFloatUniform("uDispersion", p.dispersion)
                    rs.setFloatUniform("uFrost", lens.frost)
                    rs.setFloatUniform("uSaturation", p.saturation)
                    rs.setFloatUniform("uHighlight", p.highlight)
                    rs.setFloatUniform("uTint", tint.red, tint.green, tint.blue, tint.alpha)
                    rs.setFloatUniform("uPress", press)
                    rs.setFloatUniform("uTouch", t.x, t.y)
                    rs.setFloatUniform("uSag", sag.coerceAtLeast(0f))
                    paint.shader = rs
                    canvas.drawRect(0f, 0f, w, h, paint)
                }
                GlassMode.FROSTED -> {
                    val src = backdrop!!.source
                    if (frostSource !== src) {
                        frostSource = src
                        frost = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                            filterMode = BitmapShader.FILTER_MODE_LINEAR
                        }
                    }
                    matrix.setScale(backdrop.scaleX, backdrop.scaleY)
                    matrix.postTranslate(-origin.x, -origin.y)
                    frost!!.setLocalMatrix(matrix)
                    paint.shader = frost
                    canvas.drawRoundRect(0f, 0f, w, h, r, r, paint)
                    tintPaint.color = tint.copy(alpha = (tint.alpha + 0.1f).coerceAtMost(1f)).toArgb()
                    canvas.drawRoundRect(0f, 0f, w, h, r, r, tintPaint)
                    drawRim(canvas, strokePaint, w, h, r, d)
                }
                GlassMode.PLAIN -> {
                    tintPaint.color = if (tint.red > 0.5f) {
                        Color.White.copy(alpha = 0.16f).toArgb()
                    } else {
                        tint.copy(alpha = (tint.alpha + 0.2f).coerceAtMost(0.75f)).toArgb()
                    }
                    canvas.drawRoundRect(0f, 0f, w, h, r, r, tintPaint)
                    drawRim(canvas, strokePaint, w, h, r, d)
                }
            }
        }
    }
}

class CoatDrawer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var runtime: RuntimeShader? = null
    private var tried = false

    fun draw(scope: DrawScope, env: GlassEnv, radius: Float, press: Float, touch: Offset) {
        val w = scope.size.width
        val h = scope.size.height
        if (w <= 0f || h <= 0f) return
        val r = radius.coerceAtMost(minOf(w, h) / 2f)
        if (env.mode == GlassMode.SHADER && !tried) {
            tried = true
            runtime = GlassShaders.newCoat()
        }
        val rs = runtime
        scope.drawIntoCanvas { c ->
            val canvas = c.nativeCanvas
            if (env.mode == GlassMode.SHADER && rs != null) {
                val t = if (touch.isSpecified) touch else Offset(w / 2f, h / 2f)
                rs.setFloatUniform("uSize", w, h)
                rs.setFloatUniform("uRadius", r)
                rs.setFloatUniform("uHighlight", (env.params.highlight / 0.6f).coerceIn(0.4f, 1f))
                rs.setFloatUniform("uPress", press)
                rs.setFloatUniform("uTouch", t.x, t.y)
                paint.shader = rs
                canvas.drawRect(0f, 0f, w, h, paint)
            } else {
                drawRim(canvas, strokePaint, w, h, r, env.density)
            }
        }
    }
}

private fun drawRim(canvas: android.graphics.Canvas, paint: Paint, w: Float, h: Float, r: Float, density: Float) {
    val sw = density.coerceAtLeast(1f)
    paint.strokeWidth = sw
    paint.color = Color.White.copy(alpha = 0.3f).toArgb()
    val inset = sw / 2f
    canvas.drawRoundRect(inset, inset, w - inset, h - inset, r - inset, r - inset, paint)
}
