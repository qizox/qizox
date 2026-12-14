package app.glasslauncher.glass

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/**
 * Continuous-curvature corners. A design radius (what iOS calls the corner
 * radius) becomes a superellipse corner of exponent 4 spanning 1.84x as far,
 * which has the same inset at 45 degrees but meets the straight edge with
 * zero curvature. Shapes as round as their short side stay true capsules.
 * The shader's sdShape() uses exactly the same (radius, exponent).
 */
@Immutable
data class Corner(val radius: Float, val exponent: Float)

fun continuousCorner(designRadius: Float, w: Float, h: Float): Corner {
    val half = min(w, h) / 2f
    if (half <= 0f) return Corner(0f, 2f)
    val r = designRadius * 1.84f
    if (r <= half) return Corner(r, 4f)
    val t = ((designRadius - half / 1.84f) / (half - half / 1.84f)).coerceIn(0f, 1f)
    return Corner(half, 4f + (2f - 4f) * t)
}

/** Compose [Shape] matching the glass shader's outline exactly. */
@Immutable
class ContinuousShape(private val radius: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val c = continuousCorner(with(density) { radius.toPx() }, size.width, size.height)
        return Outline.Generic(continuousPath(size.width, size.height, c))
    }

    override fun equals(other: Any?) = other is ContinuousShape && other.radius == radius
    override fun hashCode() = radius.hashCode()
}

fun continuousPath(w: Float, h: Float, c: Corner, path: Path = Path()): Path {
    path.reset()
    val r = c.radius
    val n = c.exponent
    val seg = 14
    // Corner centres, clockwise from top-right; angles in screen space (y down).
    val centres = arrayOf(
        floatArrayOf(w - r, r, -90f), floatArrayOf(w - r, h - r, 0f),
        floatArrayOf(r, h - r, 90f), floatArrayOf(r, r, 180f),
    )
    path.moveTo(r, 0f)
    for (cc in centres) {
        for (i in 0..seg) {
            val a = (cc[2] + 90f * i / seg) * (PI / 180.0)
            val ca = cos(a)
            val sa = sin(a)
            val x = cc[0] + r * (sign(ca) * abs(ca).pow(2.0 / n)).toFloat()
            val y = cc[1] + r * (sign(sa) * abs(sa).pow(2.0 / n)).toFloat()
            path.lineTo(x, y)
        }
    }
    path.close()
    return path
}
