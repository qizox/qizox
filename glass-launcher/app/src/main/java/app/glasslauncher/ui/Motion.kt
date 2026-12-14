package app.glasslauncher.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Every animation in the launcher is a spring. No tweens anywhere. */
object Motion {
    /** Finger down: quick and firm. */
    val press = spring<Float>(dampingRatio = 0.6f, stiffness = 900f)
    /** Finger up: bouncy return. */
    val release = spring<Float>(dampingRatio = 0.45f, stiffness = 420f)
    /** Glass jelly wobble: underdamped, rings 2-3 times then settles. */
    val wobble = spring<Float>(dampingRatio = 0.26f, stiffness = 520f)
    /** Icons sliding to a new slot. */
    val position = spring(dampingRatio = 0.78f, stiffness = 420f, visibilityThreshold = Offset(0.5f, 0.5f))
    /** Sheets (drawer, settings). */
    val sheet = spring<Float>(dampingRatio = 0.86f, stiffness = 300f)
    /** Fades / scale changes that should not bounce. */
    val smooth = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 500f)
    /** Edit-mode jiggle half-swing. Critically damped, so each swing is a spring too. */
    val jiggle = spring<Float>(dampingRatio = 1f, stiffness = 2200f, visibilityThreshold = 0.15f)
    /** Little pops (badges, menus). */
    val pop = spring<Float>(dampingRatio = 0.55f, stiffness = 650f)
}

/**
 * Drawer position, 0 = closed, 1 = open. Drags write the value directly (the
 * sheet sticks to the finger); release hands the finger's velocity to a spring.
 */
@Stable
class SheetState(private val scope: CoroutineScope) {
    var progress by mutableFloatStateOf(0f)
        private set
    /** Travel distance in px (screen height); set by the root layout. */
    var heightPx = 1f
    private var job: Job? = null

    val isVisible get() = progress > 0.001f

    fun stop() {
        job?.cancel()
        job = null
    }

    fun dragBy(dyPx: Float) {
        stop()
        progress = (progress - dyPx / heightPx).coerceIn(0f, 1f)
    }

    /** @param velocityY px/s, positive = downward. */
    fun settle(velocityY: Float) {
        val target = when {
            velocityY < -900f -> 1f
            velocityY > 900f -> 0f
            else -> if (progress > 0.5f) 1f else 0f
        }
        animateTo(target, velocityY)
    }

    fun open() = animateTo(1f, 0f)
    fun close() = animateTo(0f, 0f)

    fun snapClosed() {
        stop()
        progress = 0f
    }

    private fun animateTo(target: Float, velocityY: Float) {
        stop()
        job = scope.launch {
            animate(
                initialValue = progress,
                targetValue = target,
                initialVelocity = -velocityY / heightPx,
                animationSpec = Motion.sheet,
            ) { value, _ -> progress = value }
        }
    }
}
