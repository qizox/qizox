package app.glasslauncher.data

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import android.util.Log
import android.view.WindowManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class Wallpaper(
    /** Screen-resolution image that is drawn as the home background. */
    val display: Bitmap,
    /** 1/4-resolution, unblurred copy: the source for the glass. */
    val quarter: Bitmap,
)

/**
 * The launcher draws its own wallpaper, because apps cannot read the system
 * wallpaper pixels on Android 13+, and the glass needs pixels to refract.
 *
 * Everything is done once and cached on disk: the picked photo is decoded
 * straight to screen size, center-cropped, saved; the 1/4 resolution copy is
 * saved next to it. Startup only decodes the two cached files.
 */
class WallpaperRepository(private val context: Context) {
    private val dir = File(context.filesDir, "wallpaper").apply { mkdirs() }
    private val fullFile = File(dir, "full.webp")
    private val quarterFile = File(dir, "quarter.png")

    fun screenSize(): Pair<Int, Int> {
        val b = runCatching {
            context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        }.getOrNull()
        var w = b?.let { min(it.width(), it.height()) } ?: 0
        var h = b?.let { max(it.width(), it.height()) } ?: 0
        if (w <= 0 || h <= 0) {
            val dm = context.resources.displayMetrics
            w = min(dm.widthPixels, dm.heightPixels)
            h = max(dm.widthPixels, dm.heightPixels)
        }
        // Never let a bad metric leave the launcher without a wallpaper (and glass).
        if (w <= 0 || h <= 0) return 1080 to 2340
        return w to h
    }

    suspend fun load(): Wallpaper = withContext(Dispatchers.IO) {
        val (w, h) = screenSize()
        val cached = runCatching { if (fullFile.exists()) decodeFile(fullFile) else null }.getOrNull()
        if (cached != null && cached.width == w && cached.height == h) {
            val quarter = runCatching { if (quarterFile.exists()) decodeFile(quarterFile) else null }.getOrNull()
                ?: makeQuarter(cached).also { saveQuarter(it) }
            return@withContext Wallpaper(cached, quarter)
        }
        // First run, or the screen resolution changed: (re)build both files once.
        val full = cached?.let { centerCrop(it, w, h) } ?: generateDefault(w, h)
        val quarter = makeQuarter(full)
        save(full, quarter)
        Wallpaper(full, quarter)
    }

    suspend fun import(uri: Uri, alsoLockScreen: Boolean): Wallpaper = withContext(Dispatchers.IO) {
        val (w, h) = screenSize()
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // Decode directly at (just above) screen size instead of full 50MP.
            val scale = max(w / info.size.width.toFloat(), h / info.size.height.toFloat())
            if (scale < 1f) {
                decoder.setTargetSize(
                    (info.size.width * scale).roundToInt().coerceAtLeast(w),
                    (info.size.height * scale).roundToInt().coerceAtLeast(h),
                )
            }
        }
        val full = centerCrop(decoded, w, h)
        if (full !== decoded) decoded.recycle()
        val quarter = makeQuarter(full)
        save(full, quarter)
        if (alsoLockScreen) setLockScreen(full)
        Wallpaper(full, quarter)
    }

    suspend fun resetToDefault(): Wallpaper = withContext(Dispatchers.IO) {
        val (w, h) = screenSize()
        val full = generateDefault(w, h)
        val quarter = makeQuarter(full)
        save(full, quarter)
        Wallpaper(full, quarter)
    }

    private fun setLockScreen(bitmap: Bitmap) {
        runCatching {
            WallpaperManager.getInstance(context).setBitmap(bitmap, null, true, WallpaperManager.FLAG_LOCK)
        }.onFailure { Log.w("Wallpaper", "lock screen wallpaper failed", it) }
    }

    private fun decodeFile(f: File): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { d, _, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }

    private fun save(full: Bitmap, quarter: Bitmap?) {
        fullFile.outputStream().use { full.compress(Bitmap.CompressFormat.WEBP_LOSSY, 92, it) }
        if (quarter != null) saveQuarter(quarter) else quarterFile.delete()
    }

    private fun saveQuarter(q: Bitmap) {
        quarterFile.outputStream().use { q.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun makeQuarter(full: Bitmap): Bitmap =
        Bitmap.createScaledBitmap(full, max(1, full.width / 4), max(1, full.height / 4), true)

    private fun centerCrop(src: Bitmap, w: Int, h: Int): Bitmap {
        if (src.width == w && src.height == h) return src
        val scale = max(w / src.width.toFloat(), h / src.height.toFloat())
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val m = Matrix().apply {
            setScale(scale, scale)
            postTranslate((w - src.width * scale) / 2f, (h - src.height * scale) / 2f)
        }
        Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /** A colourful aurora, so the glass has something to refract out of the box. */
    private fun generateDefault(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xFF0B1026.toInt(), 0xFF1B1446.toInt(), 0xFF2A0E3A.toInt()), null, Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        val blobs = listOf(
            floatArrayOf(0.15f, 0.18f, 0.75f) to 0xFF6A5C,
            floatArrayOf(0.90f, 0.32f, 0.70f) to 0x7B61FF,
            floatArrayOf(0.25f, 0.62f, 0.85f) to 0x00C2FF,
            floatArrayOf(0.85f, 0.82f, 0.70f) to 0xFFB347,
            floatArrayOf(0.55f, 0.45f, 0.50f) to 0xFF4FD8,
        )
        for ((f, rgb) in blobs) {
            val cx = f[0] * w
            val cy = f[1] * h
            val r = f[2] * w
            p.shader = RadialGradient(
                cx, cy, r,
                intArrayOf(0xCC000000.toInt() or rgb, 0x55000000 or rgb, rgb),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawCircle(cx, cy, r, p)
        }
        // A few soft light orbs give the glass edges something to bend.
        p.shader = null
        val orbs = listOf(
            floatArrayOf(0.78f, 0.12f, 0.09f), floatArrayOf(0.12f, 0.44f, 0.06f),
            floatArrayOf(0.62f, 0.58f, 0.05f), floatArrayOf(0.30f, 0.86f, 0.08f),
            floatArrayOf(0.88f, 0.66f, 0.04f),
        )
        for (o in orbs) {
            val r = o[2] * w
            p.shader = RadialGradient(
                o[0] * w, o[1] * h, r,
                intArrayOf(0x99FFFFFF.toInt(), 0x33FFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.7f, 1f),
                Shader.TileMode.CLAMP,
            )
            c.drawCircle(o[0] * w, o[1] * h, r, p)
        }
        return bmp
    }

    /**
     * Diagnostics test card: a white grid with coloured bands and text.
     * Straight lines make refraction obvious (they must bend only at rims).
     * Never saved; it replaces the wallpaper only while the toggle is on.
     */
    suspend fun testGrid(): Wallpaper = withContext(Dispatchers.Default) {
        val (w, h) = screenSize()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFF1C2030.toInt())
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val step = w / 20f
        p.strokeWidth = max(2f, w / 360f)
        p.color = 0xFFFFFFFF.toInt()
        var x = 0f
        while (x <= w) { c.drawLine(x, 0f, x, h.toFloat(), p); x += step }
        var y = 0f
        while (y <= h) { c.drawLine(0f, y, w.toFloat(), y, p); y += step }
        val bands = intArrayOf(0xFFFF453A.toInt(), 0xFF30D158.toInt(), 0xFF0A84FF.toInt(), 0xFFFF9F0A.toInt())
        for ((i, col) in bands.withIndex()) {
            p.color = col
            val top = h * (0.12f + i * 0.22f)
            c.drawRect(0f, top, w.toFloat(), top + step * 0.6f, p)
        }
        p.color = 0xFFFFFFFF.toInt()
        p.textSize = w / 14f
        for (i in 0 until 6) c.drawText("Glass test card", w * 0.08f, h * (0.08f + i * 0.17f), p)
        Wallpaper(bmp, makeQuarter(bmp))
    }
}

/** Separable box blur, three passes (close to Gaussian). Runs on the 1/4-size copy only. */
object BoxBlur {
    fun blur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        val a = IntArray(w * h)
        src.getPixels(a, 0, w, 0, 0, w, h)
        if (radius > 0) {
            val b = IntArray(w * h)
            repeat(3) {
                pass(a, b, w, h, radius, horizontal = true)
                pass(b, a, w, h, radius, horizontal = false)
            }
        }
        return Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun pass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val len = if (horizontal) w else h
        val lines = if (horizontal) h else w
        val stride = if (horizontal) 1 else w
        val div = 2 * r + 1
        val last = len - 1
        for (line in 0 until lines) {
            val start = if (horizontal) line * w else line
            var sr = 0
            var sg = 0
            var sb = 0
            for (i in -r..r) {
                val px = src[start + i.coerceIn(0, last) * stride]
                sr += (px shr 16) and 0xFF
                sg += (px shr 8) and 0xFF
                sb += px and 0xFF
            }
            for (i in 0 until len) {
                dst[start + i * stride] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val add = src[start + min(i + r + 1, last) * stride]
                val rem = src[start + max(i - r, 0) * stride]
                sr += ((add shr 16) and 0xFF) - ((rem shr 16) and 0xFF)
                sg += ((add shr 8) and 0xFF) - ((rem shr 8) and 0xFF)
                sb += (add and 0xFF) - (rem and 0xFF)
            }
        }
    }
}
