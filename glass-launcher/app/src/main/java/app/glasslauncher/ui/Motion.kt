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
import kotlin.math.abs

/**
 * Every animation in the launcher is a spring. No tweens anywhere. Springs
 * are time-based, so they look identical at 60 Hz (Power Saving) and 120 Hz.
 * iOS (response, bounce) maps to stiffness = (2π / response)², damping = 1 − bounce.
 */
object Motion {
    fun <T> ios(response: Float, bounce: Float, threshold: T? = null) = spring(
        dampingRatio = 1f - bounce,
        stiffness = (2f * Math.PI.toFloat() / response).let { it * it },
        visibilityThreshold = threshold,
    )

    /** Standard UI moves (0.38 s, no bounce). */
    val standard = ios<Float>(0.38f, 0f)
    /** Glass morphs and sheets (0.5 s, bounce 0.25). */
    val morph = ios<Float>(0.5f, 0.25f)
    /** Dynamic-Island-style morphs (0.45 s, bounce 0.2). */
    val island = ios<Float>(0.45f, 0.2f)
    /** Finger down (0.25 s, bounce 0.15). */
    val press = ios<Float>(0.25f, 0.15f)
    /** Finger up: springs back with a little overshoot. */
    val release = ios<Float>(0.35f, 0.3f)
    /** Glass jelly wobble: underdamped, rings 2-3 times then settles. */
    val wobble = spring<Float>(dampingRatio = 0.26f, stiffness = 520f)
    /** Icons sliding to a new slot. */
    val position = spring(dampingRatio = 0.78f, stiffness = 420f, visibilityThreshold = Offset(0.5f, 0.5f))
    /** Drag stretch following the finger's speed. */
    val stretchIn = spring(dampingRatio = 0.8f, stiffness = 900f, visibilityThreshold = Offset(0.001f, 0.001f))
    /** Drag stretch relaxing once the finger slows: underdamped, so it jiggles like liquid. */
    val stretchBack = spring(dampingRatio = 0.3f, stiffness = 260f, visibilityThreshold = Offset(0.001f, 0.001f))
    /** Sheets (drawer, settings). */
    val sheet = spring<Float>(dampingRatio = 0.86f, stiffness = 300f)
    val sagIn = spring<Float>(dampingRatio = 0.9f, stiffness = 1400f)
    val sagOut = spring<Float>(dampingRatio = 0.32f, stiffness = 240f)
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
    /** How far the middle of the top edge dips (px): the sheet's "liquid" lag. */
    var sag by mutableFloatStateOf(0f)
        private set
    /** Travel distance in px (screen height); set by the root layout. */
    var heightPx = 1f
    var maxSagPx = 120f
    private var job: Job? = null
    private var sagJob: Job? = null

    val isVisible get() = progress > 0.001f

    fun stop() {
        job?.cancel()
        job = null
    }

    fun dragBy(dyPx: Float) {
        stop()
        progress = (progress - dyPx / heightPx).coerceIn(0f, 1f)
        kickSag(abs(dyPx) * 2.2f)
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
        sagJob?.cancel()
        progress = 0f
        sag = 0f
    }

    private fun kickSag(target: Float) {
        val t = target.coerceAtMost(maxSagPx)
        sagJob?.cancel()
        sagJob = scope.launch {
            animate(sag, t, animationSpec = Motion.sagIn) { v, _ -> sag = v }
            animate(sag, 0f, animationSpec = Motion.sagOut) { v, _ -> sag = v }
        }
    }

    private fun animateTo(target: Float, velocityY: Float) {
        stop()
        sagJob?.cancel()
        job = scope.launch {
            animate(
                initialValue = progress,
                targetValue = target,
                initialVelocity = -velocityY / heightPx,
                animationSpec = Motion.sheet,
            ) { value, velocity ->
                progress = value
                // The faster it travels, the more the top edge lags behind.
                sag = (abs(velocity) * heightPx * 0.018f).coerceAtMost(maxSagPx)
            }
            sag = 0f
        }
    }
}
