package app.glasslauncher.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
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
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.glasslauncher.data.AppIcon
import app.glasslauncher.data.IconKind
import app.glasslauncher.data.IconStyle
import kotlin.math.min
import kotlin.math.roundToInt

/** How glass is drawn. Never chosen from battery state unless the user opts in. */
enum class GlassMode {
    /** AGSL Liquid Glass. */
    SHADER,
    /** Shader rejected by the driver (or opted in for Power Saving): frosted bitmap + tint + rim. */
    FALLBACK,
}

@Immutable
class GlassEnv(
    val backdrop: GlassBackdrop?,
    val tokens: GlassTokens,
    val density: Float,
    val light: GlassLight,
    val mode: GlassMode,
)

val LocalGlass = compositionLocalOf {
    GlassEnv(null, GlassTokens.Default, 1f, GlassLight(), GlassMode.SHADER)
}

/** An app icon rendered as part of a glass body. */
@Immutable
class IconSpec(val icon: AppIcon, val style: IconStyle, val tint: Int)

private val NoFloat: () -> Float = { 0f }
private val NoOffset: () -> Offset = { Offset.Unspecified }

/** Extra room around a glass shape for its ambient shadow. */
fun glassMargin(shadow: Float): Dp = (20f * shadow + 1f).dp

/**
 * A Liquid Glass element. The glass is drawn in its own offscreen layer, so
 * the GPU renders the shader once into a texture and reuses it until the
 * layer is invalidated: when [origin] moves, while [press]/[sag] animate, when
 * the light direction changes or the material changes. Idle = no work.
 * Every lambda is read during draw only, so motion never recomposes.
 *
 * [cornerRadius] is the design radius; corners are continuous (squircle).
 */
@Composable
fun GlassSurface(
    modifier: Modifier,
    cornerRadius: Dp,
    origin: () -> Offset,
    style: GlassStyle = GlassStyle.Regular,
    parent: GlassStyle = GlassStyle.Regular,
    extraTint: Float = 0f,
    shadow: Float = 1f,
    press: () -> Float = NoFloat,
    touch: () -> Offset = NoOffset,
    sag: () -> Float = NoFloat,
    icon: IconSpec? = null,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val env = LocalGlass.current
    val drawer = remember { GlassDrawer() }
    val margin = glassMargin(shadow)
    Box(modifier) {
        Spacer(
            Modifier
                .matchParentSize()
                .layout { m, c ->
                    val pad = margin.roundToPx()
                    val w = c.maxWidth
                    val h = c.maxHeight
                    val p = m.measure(Constraints.fixed(w + 2 * pad, h + 2 * pad))
                    layout(w, h) { p.place(-pad, -pad) }
                }
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawBehind {
                    drawer.draw(
                        this, env, margin.toPx(), origin(), cornerRadius.toPx(), style, parent,
                        extraTint, shadow, press(), touch(), sag(), icon,
                    )
                }
        )
        content()
    }
}

/** For glass placed by normal layout (cards, buttons, banners). */
@Composable
fun GlassSurfaceAuto(
    modifier: Modifier,
    cornerRadius: Dp,
    style: GlassStyle = GlassStyle.Regular,
    parent: GlassStyle = GlassStyle.Regular,
    extraTint: Float = 0f,
    shadow: Float = 1f,
    press: () -> Float = NoFloat,
    touch: () -> Offset = NoOffset,
    content: @Composable BoxScope.() -> Unit = {},
) {
    var pos by remember { mutableStateOf(Offset.Zero) }
    GlassSurface(
        modifier = modifier.onGloballyPositioned { pos = it.positionInRoot() },
        cornerRadius = cornerRadius,
        origin = { pos },
        style = style,
        parent = parent,
        extraTint = extraTint,
        shadow = shadow,
        press = press,
        touch = touch,
        content = content,
    )
}

private val EmptyShader: Shader by lazy {
    BitmapShader(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), Shader.TileMode.DECAL, Shader.TileMode.DECAL)
}

/** Owns the paints and shader of one glass element; no allocation per frame. */
class GlassDrawer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        // Glyph textures carry the mask in R: draw it as white with alpha = R.
        colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            0f, 0f, 0f, 0f, 255f,
            0f, 0f, 0f, 0f, 255f,
            0f, 0f, 0f, 0f, 255f,
            0.92f, 0f, 0f, 0f, 0f,
        )))
    }
    private var runtime: RuntimeShader? = null
    private var tried = false
    private var glyphShader: Shader? = null
    private var glyphFor: Bitmap? = null
    private var artShader: Shader? = null
    private var artFor: Bitmap? = null
    private var fallbackShader: BitmapShader? = null
    private var fallbackFor: Bitmap? = null
    private val matrix = Matrix()
    private val path = androidx.compose.ui.graphics.Path()

    fun draw(
        scope: DrawScope, env: GlassEnv, pad: Float, origin: Offset, designRadius: Float,
        style: GlassStyle, parent: GlassStyle, extraTint: Float, shadowScale: Float,
        press: Float, touch: Offset, sag: Float, icon: IconSpec?,
    ) {
        val w = scope.size.width - 2 * pad
        val h = scope.size.height - 2 * pad
        if (w <= 0f || h <= 0f) return
        val backdrop = env.backdrop
        var shaderOk = env.mode == GlassMode.SHADER && backdrop != null
        if (shaderOk && !tried) {
            tried = true
            runtime = GlassShaders.newGlass()
        }
        if (runtime == null) shaderOk = false
        val corner = continuousCorner(designRadius, w, h)
        val m = env.tokens.material(style, parent)
        val d = env.density
        val light = env.light.direction

        // Icon styles adjust tint and glyph colour.
        var tintColor = m.tintColor
        var tintAmount = (m.tintAmount + extraTint).coerceIn(0f, 1f)
        var glyphColor = Color(1f, 1f, 1f, 0.88f)
        var mode = 0f
        if (icon != null) {
            when (icon.icon.kind) {
                IconKind.GLYPH -> mode = 1f
                IconKind.ART_IN_GLASS -> mode = 2f
                IconKind.FULL -> mode = 3f
            }
            when (icon.style) {
                IconStyle.TINTED -> {
                    val t = Color(icon.tint)
                    tintColor = Color(t.red * 0.32f, t.green * 0.32f, t.blue * 0.32f)
                    tintAmount = maxOf(tintAmount, 0.5f)
                    glyphColor = Color(
                        t.red + (1f - t.red) * 0.45f, t.green + (1f - t.green) * 0.45f,
                        t.blue + (1f - t.blue) * 0.45f, 0.95f,
                    )
                }
                IconStyle.DARK -> {
                    tintColor = Color(0.05f, 0.05f, 0.06f)
                    tintAmount = maxOf(tintAmount, 0.72f)
                }
                else -> Unit
            }
        }

        scope.drawIntoCanvas { c ->
            val canvas = c.nativeCanvas
            if (shaderOk) {
                val rs = runtime!!
                val b = backdrop!!
                val bezel = (0.14f * min(w, h)).coerceIn(6f * d, 22f * d).coerceAtMost(min(w, h) / 2f)
                val blurMix = ((m.blurDp - b.sigmaSmallDp) / (b.sigmaLargeDp - b.sigmaSmallDp)).coerceIn(0f, 1f)
                val frost = m.frost * (m.blurDp / b.sigmaSmallDp).coerceAtMost(1f)
                val sk = (min(w, h) / (80f * d)).coerceIn(0.45f, 1f) * shadowScale
                val t = if (touch.isSpecified) touch else Offset(w / 2f, h / 2f)
                rs.setInputShader("sharp", b.sharpShader)
                rs.setInputShader("blurA", b.smallShader)
                rs.setInputShader("blurB", b.largeShader)
                rs.setInputShader("glyph", glyphShaderFor(icon?.icon?.glyph))
                rs.setInputShader("art", artShaderFor(icon?.icon?.art))
                rs.setFloatUniform("uSize", w, h)
                rs.setFloatUniform("uPad", pad, pad)
                rs.setFloatUniform("uOrigin", origin.x, origin.y)
                rs.setFloatUniform("uRadius", corner.radius)
                rs.setFloatUniform("uCornerExp", corner.exponent)
                rs.setFloatUniform("uDp", d)
                rs.setFloatUniform("uBezel", bezel)
                rs.setFloatUniform("uRefract", m.refractDp * d)
                rs.setFloatUniform("uMagnify", m.magnify)
                rs.setFloatUniform("uDispersion", m.dispersion)
                rs.setFloatUniform("uFrost", frost)
                rs.setFloatUniform("uBlurMix", blurMix)
                rs.setFloatUniform("uSaturation", m.saturation)
                rs.setFloatUniform("uLift", m.lift)
                rs.setFloatUniform("uTint", tintColor.red, tintColor.green, tintColor.blue, tintAmount)
                rs.setFloatUniform("uAdaptive", m.adaptive)
                rs.setFloatUniform("uLight", light.x, light.y)
                rs.setFloatUniform("uSpecular", m.specular)
                rs.setFloatUniform("uEdgeDark", m.edgeDark)
                rs.setFloatUniform("uOutline", m.outline)
                rs.setFloatUniform("uPress", press)
                rs.setFloatUniform("uTouch", t.x, t.y)
                rs.setFloatUniform("uSag", sag.coerceAtLeast(0f))
                rs.setFloatUniform(
                    "uShadow", m.shadowYDp * d * sk, m.shadowBlurDp * d * sk,
                    if (shadowScale > 0f) m.shadowAlpha else 0f, 0f,
                )
                rs.setFloatUniform("uMode", mode)
                rs.setFloatUniform("uGlyphScale", (icon?.icon?.size ?: 1) / w)
                rs.setFloatUniform("uGlyphInset", icon?.icon?.inset ?: 1f)
                rs.setFloatUniform("uGlyphColor", glyphColor.red, glyphColor.green, glyphColor.blue, glyphColor.alpha)
                paint.shader = rs
                canvas.drawRect(0f, 0f, scope.size.width, scope.size.height, paint)
            } else {
                drawFallback(canvas, env, backdrop, pad, w, h, origin, corner, tintColor, tintAmount, icon)
            }
        }
    }

    private fun glyphShaderFor(b: Bitmap?): Shader {
        if (b == null) return EmptyShader
        if (glyphFor !== b) {
            glyphFor = b
            glyphShader = BitmapShader(b, Shader.TileMode.DECAL, Shader.TileMode.DECAL).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
            }
        }
        return glyphShader!!
    }

    private fun artShaderFor(b: Bitmap?): Shader {
        if (b == null) return EmptyShader
        if (artFor !== b) {
            artFor = b
            artShader = BitmapShader(b, Shader.TileMode.DECAL, Shader.TileMode.DECAL).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
            }
        }
        return artShader!!
    }

    private fun drawFallback(
        canvas: android.graphics.Canvas, env: GlassEnv, backdrop: GlassBackdrop?, pad: Float,
        w: Float, h: Float, origin: Offset, corner: Corner, tintColor: Color, tintAmount: Float, icon: IconSpec?,
    ) {
        val p = continuousPath(w, h, corner, path).asAndroidPath()
        canvas.save()
        canvas.translate(pad, pad)
        val kind = icon?.icon?.kind
        if (kind == IconKind.FULL) {
            canvas.clipPath(p)
            icon.icon.art?.let { canvas.drawBitmap(it, null, android.graphics.RectF(0f, 0f, w, h), bitmapPaint) }
        } else {
            if (backdrop != null) {
                val src = backdrop.largeBitmap
                if (fallbackFor !== src) {
                    fallbackFor = src
                    fallbackShader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                        filterMode = BitmapShader.FILTER_MODE_LINEAR
                    }
                }
                fallbackShader!!.setLocalMatrix(backdrop.largeMatrixAt(matrix, origin.x, origin.y))
                fillPaint.shader = fallbackShader
                canvas.drawPath(p, fillPaint)
                fillPaint.shader = null
            }
            fillPaint.color = tintColor.copy(alpha = (tintAmount + 0.1f).coerceAtMost(0.95f)).toArgb()
            canvas.drawPath(p, fillPaint)
            if (icon != null) {
                val inset = icon.icon.inset
                val iw = w * inset
                val ih = h * inset
                val dst = android.graphics.RectF((w - iw) / 2f, (h - ih) / 2f, (w + iw) / 2f, (h + ih) / 2f)
                when (kind) {
                    IconKind.GLYPH -> icon.icon.glyph?.let { canvas.drawBitmap(it, null, dst, glyphPaint) }
                    else -> icon.icon.art?.let { canvas.drawBitmap(it, null, dst, bitmapPaint) }
                }
            }
        }
        strokePaint.strokeWidth = env.density.coerceAtLeast(1f)
        strokePaint.color = Color.White.copy(alpha = 0.28f).toArgb()
        canvas.drawPath(p, strokePaint)
        canvas.restore()
    }
}

/** Pixel size helper for callers that place glass with an offset. */
fun Dp.px(density: Float) = (value * density).roundToInt()
