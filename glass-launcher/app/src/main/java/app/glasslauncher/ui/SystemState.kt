package app.glasslauncher.ui

import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Battery Saver state. The receiver is only registered while the launcher is
 * on screen (STARTED); on return we re-read the value, so nothing is missed and
 * nothing runs in the background.
 */
@Composable
fun rememberPowerSaveMode(): State<Boolean> {
    val context = LocalContext.current
    val pm = remember { context.getSystemService(PowerManager::class.java) }
    val state = remember { mutableStateOf(pm.isPowerSaveMode) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                state.value = pm.isPowerSaveMode
            }
        }
        var registered = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    state.value = pm.isPowerSaveMode
                    if (!registered) {
                        context.registerReceiver(
                            receiver,
                            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                            Context.RECEIVER_NOT_EXPORTED,
                        )
                        registered = true
                    }
                }
                Lifecycle.Event.ON_STOP -> if (registered) {
                    context.unregisterReceiver(receiver)
                    registered = false
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (registered) context.unregisterReceiver(receiver)
        }
    }
    return state
}

/** Whether we are the default Home app; re-checked each time we come back. */
@Composable
fun rememberIsDefaultHome(): State<Boolean> {
    val context = LocalContext.current
    val rm = remember { context.getSystemService(RoleManager::class.java) }
    val state = remember { mutableStateOf(true) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                state.value = runCatching { rm.isRoleHeld(RoleManager.ROLE_HOME) }.getOrDefault(true)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return state
}

/**
 * System accessibility hints that the glass follows by default. One UI's
 * "Reduce transparency and blur" and the AOSP high-contrast text switch are
 * read from Settings.Secure (keys vary by build, so several are tried).
 * Re-read every time the launcher comes back.
 */
@Composable
fun rememberSystemA11y(): State<Pair<Boolean, Boolean>> {
    val context = LocalContext.current
    val state = remember { mutableStateOf(false to false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        fun secure(vararg keys: String) = keys.any { k ->
            runCatching { android.provider.Settings.Secure.getInt(context.contentResolver, k, 0) == 1 }.getOrDefault(false)
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                state.value = secure("accessibility_reduce_transparency", "reduce_transparency") to
                    secure("high_text_contrast_enabled", "accessibility_high_contrast")
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return state
}

/** The physical screen corner radius in px (concentric shapes derive from it), or null. */
@Composable
fun rememberScreenCornerRadius(): State<Float?> {
    val view = androidx.compose.ui.platform.LocalView.current
    val state = remember { mutableStateOf<Float?>(null) }
    DisposableEffect(view) {
        fun read() {
            val r = view.rootWindowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_LEFT)?.radius
            if (r != null && r > 0) state.value = r.toFloat()
        }
        read()
        val listener = object : android.view.View.OnLayoutChangeListener {
            override fun onLayoutChange(v: android.view.View?, a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int) {
                if (state.value == null) read()
            }
        }
        view.addOnLayoutChangeListener(listener)
        onDispose { view.removeOnLayoutChangeListener(listener) }
    }
    return state
}
