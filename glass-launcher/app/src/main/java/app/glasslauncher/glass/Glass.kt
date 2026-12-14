package app.glasslauncher.glass

import android.graphics.BitmapShader
import android.graphics.Bitmap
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
import app.glasslauncher.data.GlassIntensity

/** How glass is drawn right now. */
enum class GlassMode {
    /** AGSL refraction shader. */
    SHADER,
    /** Battery Saver (or no shader support): static frosted bitmap, no shader. */
    FROSTED,
    /** Glass intensity "Off": plain translucent fill. */
    PLAIN,
}

@Immutable
data class GlassParams(
    val refractDp: Float,
    val bevelDp: Float,
    val dispersion: Float,
    val saturation: Float,
    val highlight: Float,
    val edgeShade: Float,
    /** Blur radius applied to the 1/4-resolution source, in source pixels. */
    val blurRadius: Int,
) {
    companion object {
        fun of(intensity: GlassIntensity) = when (intensity) {
            GlassIntensity.HIGH -> GlassParams(12f, 18f, 0.25f, 1.4f, 0.5f, 0.10f, 4)
            GlassIntensity.LOW -> GlassParams(6f, 12f, 0.10f, 1.2f, 0.35f, 0.06f, 3)
            GlassIntensity.OFF -> GlassParams(0f, 1f, 0f, 1f, 0f, 0f, 4)
        }
    }
}

/**
 * The blurred, quarter-resolution wallpaper, mapped into root pixel space.
 * Immutable: a new instance is made when the wallpaper, blur or root size
 * changes, so the shader can be shared by every glass surface.
 */
class GlassBackdrop(val source: Bitmap, val rootSize: IntSize) {
    val scaleX = rootSize.width / source.width.toFloat()
    val scaleY = rootSize.height / source.height.toFloat()
    val shader: BitmapShader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        filterMode = BitmapShader.FILTER_MODE_LINEAR
        setLocalMatrix(Matrix().apply { setScale(scaleX, scaleY) })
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
    val Light = Color(1f, 1f, 1f, 0.10f)
    val Clear = Color(1f, 1f, 1f, 0.05f)
    val Dark = Color(0.03f, 0.03f, 0.07f, 0.42f)
    val Card = Color(0.04f, 0.04f, 0.08f, 0.32f)
}

/**
 * A glass panel. The glass itself is drawn in its own layer with an offscreen
 * compositing strategy, so the GPU renders the shader once into a texture and
 * reuses that texture on every later frame. The shader only runs again when
 * this layer is invalidated: when its size or [origin] changes (it moved), or
 * the glass settings change. While idle, nothing is redrawn at all.
 *
 * [origin] is read during draw only, so movement never triggers recomposition.
 */
@Composable
fun GlassSurface(
    modifier: Modifier,
    cornerRadius: Dp,
    origin: () -> Offset,
    tint: Color = GlassTint.Light,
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
                    drawer.draw(this, env, origin(), cornerRadius.toPx(), tint)
                }
        )
        content()
    }
}

/** For glass that is placed by normal layout (settings cards, etc.). */
@Composable
fun GlassSurfaceAuto(
    modifier: Modifier,
    cornerRadius: Dp,
    tint: Color = GlassTint.Card,
    content: @Composable BoxScope.() -> Unit = {},
) {
    var pos by remember { mutableStateOf(Offset.Zero) }
    GlassSurface(
        modifier = modifier.onGloballyPositioned { pos = it.positionInRoot() },
        cornerRadius = cornerRadius,
        origin = { pos },
        tint = tint,
        content = content,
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

    fun draw(scope: DrawScope, env: GlassEnv, origin: Offset, radius: Float, tint: Color) {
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
        scope.drawIntoCanvas { c ->
            val canvas = c.nativeCanvas
            when (mode) {
                GlassMode.SHADER -> {
                    val p = env.params
                    val d = env.density
                    val rs = runtime!!
                    rs.setInputShader("wallpaper", backdrop!!.shader)
                    rs.setFloatUniform("uSize", w, h)
                    rs.setFloatUniform("uOrigin", origin.x, origin.y)
                    rs.setFloatUniform("uRadius", r)
                    rs.setFloatUniform("uBevel", (p.bevelDp * d).coerceAtMost(minOf(w, h) / 2f).coerceAtLeast(1f))
                    rs.setFloatUniform("uRefract", p.refractDp * d)
                    rs.setFloatUniform("uDispersion", p.dispersion)
                    rs.setFloatUniform("uSaturation", p.saturation)
                    rs.setFloatUniform("uHighlight", p.highlight)
                    rs.setFloatUniform("uEdgeShade", p.edgeShade)
                    rs.setFloatUniform("uTint", tint.red, tint.green, tint.blue, tint.alpha)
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
                    tintPaint.color = tint.copy(alpha = (tint.alpha + 0.08f).coerceAtMost(1f)).toArgb()
                    canvas.drawRoundRect(0f, 0f, w, h, r, r, tintPaint)
                    drawRim(canvas, w, h, r, env.density)
                }
                GlassMode.PLAIN -> {
                    tintPaint.color = if (tint.luminance() > 0.5f) {
                        Color.White.copy(alpha = 0.16f).toArgb()
                    } else {
                        tint.copy(alpha = (tint.alpha + 0.2f).coerceAtMost(0.75f)).toArgb()
                    }
                    canvas.drawRoundRect(0f, 0f, w, h, r, r, tintPaint)
                    drawRim(canvas, w, h, r, env.density)
                }
            }
        }
    }

    private fun drawRim(canvas: android.graphics.Canvas, w: Float, h: Float, r: Float, density: Float) {
        val sw = density.coerceAtLeast(1f)
        strokePaint.strokeWidth = sw
        strokePaint.color = Color.White.copy(alpha = 0.28f).toArgb()
        val inset = sw / 2f
        canvas.drawRoundRect(inset, inset, w - inset, h - inset, r - inset, r - inset, strokePaint)
    }

    private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue
}
