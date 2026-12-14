package app.glasslauncher.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.AdaptiveIconDrawable
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class IconKind {
    /** Adaptive icon drawn edge to edge (no system mask); we clip it to our glass shape. */
    FULL,
    /** Glyph or foreground layer meant to sit directly on a clear glass tile. */
    GLYPH,
    /** Legacy (non-adaptive) icon with its own shape; drawn smaller on a glass tile. */
    INSET,
}

@Immutable
class AppIcon(val image: ImageBitmap, val kind: IconKind)

/**
 * Icons are rendered once to a bitmap at a single size and kept in a
 * memory-bounded LRU. Lookups are synchronous so a cached icon is on screen in
 * the very first frame.
 */
class IconCache(context: Context, private val apps: AppRepository) {
    private val dpi = context.resources.displayMetrics.densityDpi
    val sizePx = (MAX_ICON_DP * context.resources.displayMetrics.density).roundToInt()

    private val cache = object : LruCache<String, AppIcon>(28 * 1024 * 1024) {
        override fun sizeOf(key: String, value: AppIcon) = value.image.width * value.image.height * 4
    }

    private fun cacheKey(appKey: String, style: IconStyle) = "${style.ordinal}|$appKey"

    fun peek(app: AppInfo, style: IconStyle): AppIcon? = cache.get(cacheKey(app.key, style))

    suspend fun load(app: AppInfo, style: IconStyle): AppIcon? {
        peek(app, style)?.let { return it }
        return withContext(Dispatchers.IO) {
            val info = apps.activityInfo(app.key) ?: return@withContext null
            var kind = IconKind.INSET
            val bitmap = runCatching {
                val drawable = if (apps.isMainUser(app)) info.getIcon(dpi) else info.getBadgedIcon(dpi)
                val s = sizePx
                // Adaptive layers are 108 units with the visible 72 in the middle:
                // drawing them at 1.5x, offset by -0.25, maps the visible area to the bitmap.
                fun layers(vararg ds: android.graphics.drawable.Drawable?, white: Boolean = false) =
                    Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888).also { bmp ->
                        val canvas = Canvas(bmp)
                        for (layer in ds) {
                            val d = layer?.mutate() ?: continue
                            d.setBounds(-s / 4, -s / 4, s + s / 4, s + s / 4)
                            if (white) d.colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
                            d.draw(canvas)
                        }
                    }
                val adaptive = drawable as? AdaptiveIconDrawable
                when {
                    adaptive == null -> drawable.toBitmap(s, s, Bitmap.Config.ARGB_8888)
                    style == IconStyle.CLEAR && adaptive.monochrome != null -> {
                        kind = IconKind.GLYPH
                        layers(adaptive.monochrome, white = true)
                    }
                    style == IconStyle.CLEAR && adaptive.foreground != null -> {
                        kind = IconKind.GLYPH
                        layers(adaptive.foreground)
                    }
                    else -> {
                        kind = IconKind.FULL
                        layers(adaptive.background, adaptive.foreground)
                    }
                }
            }.getOrNull() ?: return@withContext null
            bitmap.prepareToDraw()
            AppIcon(bitmap.asImageBitmap(), kind).also { cache.put(cacheKey(app.key, style), it) }
        }
    }

    fun evictPackage(packageName: String) {
        cache.snapshot().keys
            .filter { it.substringAfter('|').startsWith("$packageName/") }
            .forEach { cache.remove(it) }
    }
}
