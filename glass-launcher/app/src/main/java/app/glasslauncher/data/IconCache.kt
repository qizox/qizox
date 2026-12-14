package app.glasslauncher.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class IconKind {
    /** A single-colour glyph that the glass shader renders as frosted glass. */
    GLYPH,
    /** Colour artwork sitting on a glass body (Dark style, or a fallback). */
    ART_IN_GLASS,
    /** Full-colour icon that *is* the glass body (Default style). */
    FULL,
}

/**
 * One rendered icon. [glyph] packs the glyph mask in R and a blurred copy
 * (a height map, for lighting) in G, opaque, so premultiplication never
 * touches it. [art] is premultiplied colour. [inset] scales the artwork
 * inside the glass body (1 = edge to edge).
 */
@Immutable
class AppIcon(
    val kind: IconKind,
    val glyph: Bitmap?,
    val art: Bitmap?,
    val inset: Float,
    val size: Int,
)

/**
 * Icons are rendered once at one size and kept in a memory-bounded LRU.
 * Glyph sourcing for Clear and Tinted, in order:
 *  1. the adaptive icon's monochrome (themed icon) layer;
 *  2. the foreground layer's alpha, or, when the foreground is a full
 *     square, the subject separated from its background colour;
 *  3. if that mask is poor, the full-colour icon inside clear glass.
 */
class IconCache(context: Context, private val apps: AppRepository) {
    private val dpi = context.resources.displayMetrics.densityDpi
    val sizePx = (MAX_ICON_DP * context.resources.displayMetrics.density).roundToInt()

    private val cache = object : LruCache<String, AppIcon>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: AppIcon) =
            (value.glyph?.byteCount ?: 0) + (value.art?.byteCount ?: 0) + 64
    }

    private fun cacheKey(appKey: String, style: IconStyle) = "${style.ordinal}|$appKey"

    fun peek(app: AppInfo, style: IconStyle): AppIcon? = cache.get(cacheKey(app.key, style))

    suspend fun load(app: AppInfo, style: IconStyle): AppIcon? {
        peek(app, style)?.let { return it }
        return withContext(Dispatchers.Default) {
            val info = apps.activityInfo(app.key) ?: return@withContext null
            val icon = runCatching {
                val drawable = if (apps.isMainUser(app)) info.getIcon(dpi) else info.getBadgedIcon(dpi)
                render(drawable, style)
            }.getOrNull() ?: return@withContext null
            icon.glyph?.prepareToDraw()
            icon.art?.prepareToDraw()
            cache.put(cacheKey(app.key, style), icon)
            icon
        }
    }

    fun evictPackage(packageName: String) {
        cache.snapshot().keys
            .filter { it.substringAfter('|').startsWith("$packageName/") }
            .forEach { cache.remove(it) }
    }

    fun clear() = cache.evictAll()

    private fun render(drawable: Drawable, style: IconStyle): AppIcon {
        val s = sizePx
        val adaptive = drawable as? AdaptiveIconDrawable
        if (adaptive == null) {
            // Legacy icon with its own shape: show it inside the glass.
            val art = drawable.toBitmap(s, s, Bitmap.Config.ARGB_8888)
            return AppIcon(IconKind.ART_IN_GLASS, packAlpha(alphaOf(art)), art, 0.74f, s)
        }
        return when (style) {
            IconStyle.DEFAULT -> AppIcon(IconKind.FULL, null, layers(adaptive.background, adaptive.foreground), 1f, s)
            IconStyle.DARK -> {
                val fg = layers(adaptive.foreground)
                val a = alphaOf(fg)
                if (coverage(a) < 0.62f) {
                    AppIcon(IconKind.ART_IN_GLASS, packAlpha(a), fg, 1f, s)
                } else {
                    val full = layers(adaptive.background, adaptive.foreground)
                    AppIcon(IconKind.ART_IN_GLASS, packAlpha(alphaOf(full)), full, 0.74f, s)
                }
            }
            IconStyle.CLEAR, IconStyle.TINTED -> {
                adaptive.monochrome?.let { mono ->
                    return AppIcon(IconKind.GLYPH, packAlpha(alphaOf(layers(mono))), null, 1f, s)
                }
                val fg = layers(adaptive.foreground)
                val a = alphaOf(fg)
                val cov = coverage(a)
                if (cov in 0.015f..0.62f) {
                    return AppIcon(IconKind.GLYPH, packAlpha(a), null, 1f, s)
                }
                val full = layers(adaptive.background, adaptive.foreground)
                val separated = separateSubject(full)
                val cov2 = coverage(separated)
                if (cov2 in 0.03f..0.6f) {
                    AppIcon(IconKind.GLYPH, packAlpha(separated), null, 1f, s)
                } else {
                    AppIcon(IconKind.ART_IN_GLASS, packAlpha(alphaOf(full)), full, 0.74f, s)
                }
            }
        }
    }

    /** Adaptive layers are 108 units with the visible 72 in the middle. */
    private fun layers(vararg ds: Drawable?): Bitmap {
        val s = sizePx
        return Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888).also { bmp ->
            val canvas = Canvas(bmp)
            for (layer in ds) {
                val d = layer?.mutate() ?: continue
                d.setBounds(-s / 4, -s / 4, s + s / 4, s + s / 4)
                d.draw(canvas)
            }
        }
    }

    private fun alphaOf(b: Bitmap): FloatArray {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return FloatArray(px.size) { (px[it] ushr 24) / 255f }
    }

    /** Fraction of the icon covered by the mask. */
    private fun coverage(a: FloatArray): Float {
        var sum = 0f
        for (v in a) sum += v
        return sum / a.size
    }

    /**
     * For foregrounds that fill the whole square: find the background colour
     * from the border and keep what differs from it (alpha and luminance).
     */
    private fun separateSubject(full: Bitmap): FloatArray {
        val w = full.width
        val h = full.height
        val px = IntArray(w * h)
        full.getPixels(px, 0, w, 0, 0, w, h)
        var r = 0f; var g = 0f; var b = 0f; var n = 0
        val m = max(2, w / 12)
        for (y in 0 until h) for (x in 0 until w) {
            if (x in m until w - m && y in m until h - m) continue
            val c = px[y * w + x]
            r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++
        }
        r /= n; g /= n; b /= n
        return FloatArray(px.size) { i ->
            val c = px[i]
            val dr = (Color.red(c) - r) / 255f
            val dg = (Color.green(c) - g) / 255f
            val db = (Color.blue(c) - b) / 255f
            val dist = sqrt(dr * dr + dg * dg + db * db)
            val t = ((dist - 0.10f) / 0.18f).coerceIn(0f, 1f)
            t * t * (3 - 2 * t) * (Color.alpha(c) / 255f)
        }
    }

    /** R = mask, G = blurred mask (height for glyph lighting), opaque. */
    private fun packAlpha(a: FloatArray): Bitmap {
        val s = sizePx
        val h = blur(a, s, s, max(2, s / 40))
        val out = IntArray(a.size) { i ->
            val m = (a[i] * 255f).roundToInt().coerceIn(0, 255)
            val hh = (h[i] * 255f).roundToInt().coerceIn(0, 255)
            (0xFF shl 24) or (m shl 16) or (hh shl 8)
        }
        return Bitmap.createBitmap(out, s, s, Bitmap.Config.ARGB_8888)
    }

    private fun blur(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        var a = src.copyOf()
        val b = FloatArray(a.size)
        repeat(2) {
            boxPass(a, b, w, h, r, true)
            boxPass(b, a, w, h, r, false)
        }
        return a
    }

    private fun boxPass(src: FloatArray, dst: FloatArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val len = if (horizontal) w else h
        val lines = if (horizontal) h else w
        val stride = if (horizontal) 1 else w
        val div = 2f * r + 1f
        val last = len - 1
        for (line in 0 until lines) {
            val start = if (horizontal) line * w else line
            var sum = 0f
            for (i in -r..r) sum += src[start + i.coerceIn(0, last) * stride]
            for (i in 0 until len) {
                dst[start + i * stride] = sum / div
                sum += src[start + min(i + r + 1, last) * stride] - src[start + max(i - r, 0) * stride]
            }
        }
    }
}
