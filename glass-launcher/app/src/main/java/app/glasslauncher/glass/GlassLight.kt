package app.glasslauncher.glass

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Direction the light travels across the screen. Default: light from the top
 * left (pointing down-right). Read only in draw, so a change redraws glass
 * without recomposing anything.
 */
@Stable
class GlassLight {
    /** Angle in degrees of the light direction; 53 = top-left light. */
    var angle by mutableFloatStateOf(REST_ANGLE)

    val direction: Offset
        get() {
            val a = Math.toRadians(angle.toDouble())
            return Offset(cos(a).toFloat(), sin(a).toFloat())
        }

    companion object {
        const val REST_ANGLE = 53f
    }
}

/**
 * Tilt-driven highlights. Uses the game rotation vector (gyro + accel, no
 * magnetometer). The sensor is registered only while the launcher is resumed
 * and the setting is on. When the phone is still for ~1 s the light freezes
 * and the sensor drops to its slowest rate, so an idle home screen issues no
 * frames at all. In Power Saving only the sensor rate changes, never the look.
 */
@Composable
fun TiltLightEffect(light: GlassLight, enabled: Boolean, powerSave: Boolean) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val target = remember { mutableStateOf(GlassLight.REST_ANGLE) }
    val anim = remember { Animatable(light.angle) }
    val currentPowerSave by rememberUpdatedState(powerSave)

    LaunchedEffect(target.value) {
        anim.animateTo(target.value, spring(Spring.DampingRatioNoBouncy, Spring.StiffnessLow)) { light.angle = value }
    }

    DisposableEffect(lifecycle, enabled) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        if (!enabled || sensor == null) {
            target.value = GlassLight.REST_ANGLE
            return@DisposableEffect onDispose { }
        }
        val rot = FloatArray(9)
        val orient = FloatArray(3)
        var ref: FloatArray? = null
        var lastMove = 0L
        var fast = false
        var registered = false

        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rot, e.values)
                SensorManager.getOrientation(rot, orient)
                val pitch = Math.toDegrees(orient[1].toDouble()).toFloat()
                val roll = Math.toDegrees(orient[2].toDouble()).toFloat()
                val r = ref ?: floatArrayOf(pitch, roll).also { ref = it }
                // Slowly follow the way the phone is held so only changes matter.
                r[0] += (pitch - r[0]) * 0.02f
                r[1] += (roll - r[1]) * 0.02f
                val dx = (roll - r[1]).coerceIn(-25f, 25f)
                val dy = (pitch - r[0]).coerceIn(-25f, 25f)
                val angle = GlassLight.REST_ANGLE + (dx * 0.6f - dy * 0.6f).coerceIn(-15f, 15f)
                val now = SystemClock.uptimeMillis()
                if (abs(angle - target.value) > 0.6f) {
                    target.value = angle
                    lastMove = now
                    if (!fast) setRate(true)
                } else if (fast && now - lastMove > 1000) {
                    setRate(false)
                }
            }

            override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit

            fun setRate(moving: Boolean) {
                fast = moving
                if (registered) sm.unregisterListener(this)
                val rate = when {
                    !moving -> SensorManager.SENSOR_DELAY_NORMAL
                    currentPowerSave -> SensorManager.SENSOR_DELAY_NORMAL
                    else -> SensorManager.SENSOR_DELAY_UI
                }
                registered = sm.registerListener(this, sensor, rate)
            }
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (!registered) {
                    ref = null
                    listener.setRate(false)
                }
                Lifecycle.Event.ON_PAUSE -> if (registered) {
                    sm.unregisterListener(listener)
                    registered = false
                    target.value = GlassLight.REST_ANGLE
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (registered) sm.unregisterListener(listener)
            registered = false
        }
    }
}
