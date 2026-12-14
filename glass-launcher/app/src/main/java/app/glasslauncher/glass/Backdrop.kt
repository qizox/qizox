package app.glasslauncher.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Shader
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.IntSize
import app.glasslauncher.data.BoxBlur
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The wallpaper mirror plus its blur pyramid, built once per wallpaper.
 * Large blurs are computed at 1/4 resolution: they look identical to a
 * full-resolution blur and cost nothing at runtime.
 */
class BlurPyramid(val quarter: Bitmap) {
    val small: Bitmap = BoxBlur.blur(quarter, SMALL_R)
    val large: Bitmap = BoxBlur.blur(quarter, LARGE_R)
    /** Average luminance of the top strip (status bar contrast). */
    val topLuma: Float = luma(quarter, 0f, 0.06f)
    /** Colour swatches picked from the wallpaper (icon tint "eyedropper"). */
    val swatches: List<Int> = pickSwatches(quarter)

    companion object {
        const val SMALL_R = 2
        const val LARGE_R = 14
        /** Gaussian sigma of a 3-pass box blur of radius r, in source pixels. */
        fun sigma(r: Int) = sqrt((r * r + r).toFloat())
    }
}

/**
 * What the glass refracts, mapped into root pixel space: the full-resolution
 * wallpaper (it is what is drawn behind everything, so alignment is exact by
 * construction) and two blur levels. Immutable and shared by every surface.
 */
@Immutable
class GlassBackdrop(val sharp: Bitmap, val pyramid: BlurPyramid, val rootSize: IntSize, density: Float) {
    private val qScaleX = rootSize.width / pyramid.quarter.width.toFloat()
    private val qScaleY = rootSize.height / pyramid.quarter.height.toFloat()

    /** Blur sigmas of the two levels, in dp. */
    val sigmaSmallDp = BlurPyramid.sigma(BlurPyramid.SMALL_R) * qScaleX / density
    val sigmaLargeDp = BlurPyramid.sigma(BlurPyramid.LARGE_R) * qScaleX / density

    val sharpShader = BitmapShader(sharp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        filterMode = BitmapShader.FILTER_MODE_LINEAR
        setLocalMatrix(Matrix().apply {
            setScale(rootSize.width / sharp.width.toFloat(), rootSize.height / sharp.height.toFloat())
        })
    }
    val smallShader = quarterShader(pyramid.small)
    val largeShader = quarterShader(pyramid.large)
    val largeBitmap get() = pyramid.large

    private fun quarterShader(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        filterMode = BitmapShader.FILTER_MODE_LINEAR
        setLocalMatrix(Matrix().apply { setScale(qScaleX, qScaleY) })
    }

    /** Matrix mapping the large blur to an element whose top-left is at [x],[y] (fallback path). */
    fun largeMatrixAt(m: Matrix, x: Float, y: Float): Matrix = m.apply {
        setScale(qScaleX, qScaleY)
        postTranslate(-x, -y)
    }
}

private fun luma(b: Bitmap, top: Float, bottom: Float): Float {
    val y0 = (b.height * top).toInt().coerceIn(0, b.height - 1)
    val y1 = (b.height * bottom).toInt().coerceIn(y0 + 1, b.height)
    var sum = 0.0
    var n = 0
    val row = IntArray(b.width)
    for (y in y0 until y1) {
        b.getPixels(row, 0, b.width, 0, y, b.width, 1)
        for (c in row) {
            sum += (0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)) / 255.0
            n++
        }
    }
    return if (n == 0) 0f else (sum / n).toFloat()
}

/** Dominant saturated colours, by hue bucket. */
private fun pickSwatches(b: Bitmap): List<Int> {
    val buckets = 12
    val count = IntArray(buckets)
    val r = FloatArray(buckets)
    val g = FloatArray(buckets)
    val bl = FloatArray(buckets)
    val hsv = FloatArray(3)
    val step = max(1, b.width / 48)
    var y = 0
    while (y < b.height) {
        var x = 0
        while (x < b.width) {
            val c = b.getPixel(x, y)
            Color.colorToHSV(c, hsv)
            if (hsv[1] > 0.25f && hsv[2] > 0.2f) {
                val k = ((hsv[0] / 360f) * buckets).toInt().coerceIn(0, buckets - 1)
                count[k]++
                r[k] += Color.red(c).toFloat(); g[k] += Color.green(c).toFloat(); bl[k] += Color.blue(c).toFloat()
            }
            x += step
        }
        y += step
    }
    return (0 until buckets).filter { count[it] > 6 }.sortedByDescending { count[it] }.take(5).map { k ->
        val c = Color.rgb((r[k] / count[k]).toInt(), (g[k] / count[k]).toInt(), (bl[k] / count[k]).toInt())
        Color.colorToHSV(c, hsv)
        hsv[1] = hsv[1].coerceAtLeast(0.55f)
        hsv[2] = hsv[2].coerceAtLeast(0.8f)
        Color.HSVToColor(hsv)
    }
}
