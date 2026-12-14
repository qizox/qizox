package app.glasslauncher.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.glasslauncher.data.LauncherSettings
import app.glasslauncher.glass.BlurPyramid
import app.glasslauncher.glass.GlassEnv
import app.glasslauncher.glass.GlassLight
import app.glasslauncher.glass.GlassMode
import app.glasslauncher.glass.GlassShaders
import app.glasslauncher.glass.GlassSurfaceAuto
import app.glasslauncher.glass.GlassTokens
import app.glasslauncher.glass.LocalGlass
import app.glasslauncher.ui.design.GlassButton
import app.glasslauncher.ui.design.GlassSegmented
import app.glasslauncher.ui.design.GlassSlider
import app.glasslauncher.ui.design.GlassToggle
import app.glasslauncher.ui.design.GroupContent
import app.glasslauncher.ui.design.GroupRow
import app.glasslauncher.ui.design.GroupSection
import app.glasslauncher.ui.design.LocalPalette
import app.glasslauncher.ui.design.SmallLabel
import app.glasslauncher.ui.design.Type
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private fun f(v: Float, digits: Int = 2) = String.format(Locale.US, "%.${digits}f", v)

@Composable
fun DiagnosticsContent(
    settings: LauncherSettings,
    pyramid: BlurPyramid?,
    powerSave: Boolean,
    glassMode: GlassMode,
    tokens: GlassTokens,
    onChange: ((LauncherSettings) -> LauncherSettings) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val env = LocalGlass.current
    val crossWindowBlur = remember {
        runCatching { context.getSystemService(WindowManager::class.java).isCrossWindowBlurEnabled }.getOrNull()
    }

    GroupSection("Renderer") {
        GroupRow(
            "Glass",
            when (glassMode) {
                GlassMode.SHADER -> "AGSL Liquid Glass shader on the GPU"
                GlassMode.FALLBACK -> if (GlassShaders.glassError != null) {
                    "Fallback (frosted bitmap): the shader was rejected"
                } else {
                    "Fallback (frosted bitmap): Power Saving reduction is switched on"
                }
            },
        )
        GlassShaders.glassError?.let { GroupRow("Shader error", it) }
        GroupRow(
            "Control lenses",
            GlassShaders.lensError?.let { "Off: $it" } ?: "AGSL RenderEffect (toggle, slider and segment thumbs)",
        )
        GroupRow("Backdrop", "The launcher's own wallpaper mirror, so alignment is exact by construction")
        GroupRow(
            "Blur levels",
            env.backdrop?.let { "σ ${f(it.sigmaSmallDp, 1)} dp and ${f(it.sigmaLargeDp, 1)} dp, mixed per material" }
                ?: (if (pyramid == null) "Not built yet" else "Waiting for layout"),
        )
        GroupRow(
            "Tokens",
            "look ${f(tokens.look)} · blur ${f(tokens.blurDp, 0)} dp · frost ${f(tokens.frost)} · " +
                "tint ${f(tokens.tintAmount)} · refraction ${f(tokens.refractDp, 1)} dp · " +
                (if (tokens.dark) "dark" else "light") +
                (if (tokens.reduceTransparency) " · reduce transparency" else "") +
                (if (tokens.increaseContrast) " · increase contrast" else ""),
            divider = false,
        )
    }

    GroupSection(
        "Power",
        footer = "Power Saving never changes how the glass looks unless you switch on the option above. " +
            "The launcher draws its own wallpaper, so it doesn't use Android's cross-window blur.",
    ) {
        GroupRow("Power Saving", if (powerSave) "On" else "Off")
        GroupRow(
            "Glass while Power Saving",
            if (settings.reduceInPowerSaving) "Reduced to the fallback glass (your choice)" else "Exactly the same as normal",
        )
        GroupRow(
            "Cross-window blur",
            when (crossWindowBlur) {
                true -> "Available"
                false -> "Off (Android turns it off in Power Saving and on some devices)"
                null -> "Unknown"
            },
        )
        GroupRow("Display", "${f(view.display?.refreshRate ?: 0f, 0)} Hz")
        GroupRow(
            "Reduce glass quality in Power Saving",
            "Off by default. On swaps in the cheaper fallback glass while Power Saving is on.",
            divider = false,
        ) {
            GlassToggle(settings.reduceInPowerSaving, { v -> onChange { it.copy(reduceInPowerSaving = v) } })
        }
    }

    GroupSection(
        "Frame timing",
        footer = "Frames are only drawn while something moves. An idle Home Screen draws nothing at all.",
    ) {
        GroupContent(divider = false) { FrameGraph() }
    }

    GroupSection("Checks") {
        GroupRow("Alignment overlay", "Draws the glass's copy of the wallpaper at 50% on top. Edges must not double.") {
            GlassToggle(settings.alignmentDebug, { v -> onChange { it.copy(alignmentDebug = v) } })
        }
        GroupRow(
            "Test grid wallpaper",
            "Swaps in a grid so refraction is easy to see. Your wallpaper is kept.",
            divider = false,
        ) {
            GlassToggle(settings.testGrid, { v -> onChange { it.copy(testGrid = v) } })
        }
    }

    GroupSection("Licences") {
        GroupRow("Inter typeface", "SIL Open Font License 1.1. Copyright the Inter Project Authors.", divider = false)
    }
}

/** Frame durations from FrameMetrics, published at most ~2.5 times a second. */
@Composable
private fun FrameGraph() {
    val view = LocalView.current
    val pal = LocalPalette.current
    val buf = remember { FloatArray(120) }
    var count by remember { mutableIntStateOf(0) }
    DisposableEffect(view) {
        val window: Window? = (view.context as? Activity)?.window
        var n = 0
        var lastPublish = 0L
        val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            buf[n % buf.size] = m.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000f
            n++
            val now = SystemClock.uptimeMillis()
            if (now - lastPublish > 400) {
                lastPublish = now
                count = n
            }
        }
        runCatching { window?.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper())) }
        onDispose { runCatching { window?.removeOnFrameMetricsAvailableListener(listener) } }
    }
    val hz = view.display?.refreshRate ?: 60f
    val budget = 1000f / hz
    val n = minOf(count, buf.size)
    val samples = (0 until n).map { buf[(count - n + it).mod(buf.size)] }
    val sorted = samples.sorted()
    val median = sorted.getOrNull(sorted.size / 2) ?: 0f
    val p95 = sorted.getOrNull(((sorted.size - 1) * 0.95f).toInt()) ?: 0f
    Text(
        if (n == 0) "Waiting for frames… scroll or move something." else
            "Last $n frames: median ${f(median, 1)} ms, 95th ${f(p95, 1)} ms. Budget ${f(budget, 1)} ms at ${f(hz, 0)} Hz.",
        style = Type.footnote, color = pal.secondary,
    )
    Spacer(Modifier.height(8.dp))
    Box(
        Modifier
            .fillMaxWidth()
            .height(84.dp)
            .drawBehind {
                val maxMs = budget * 3f
                val barW = size.width / buf.size
                samples.forEachIndexed { i, ms ->
                    val hgt = (ms / maxMs).coerceIn(0f, 1f) * size.height
                    val c = if (ms <= budget) pal.green else if (ms <= budget * 2) pal.orange else pal.red
                    drawRect(c, Offset(i * barW, size.height - hgt), Size(barW * 0.7f, hgt))
                }
                val y = size.height - size.height / 3f
                drawLine(pal.secondary, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            }
    )
}

/**
 * Glass Lab: every shader parameter on a slider, a draggable glass piece on
 * the real wallpaper, a light pad and press simulation. Nothing here is saved
 * except "Save look"; "Copy values" puts the token set on the clipboard.
 */
@Composable
fun GlassLabContent(
    settings: LauncherSettings,
    tokens: GlassTokens,
    onChange: ((LauncherSettings) -> LauncherSettings) -> Unit,
) {
    val env = LocalGlass.current
    val context = LocalContext.current
    var lab by remember(tokens) { mutableStateOf(tokens) }
    var press by remember { mutableFloatStateOf(0f) }
    val local = remember(env, lab) { GlassEnv(env.backdrop, lab, env.density, env.light, env.mode) }

    GroupSection("Backdrop") {
        GroupContent(divider = false) {
            GlassSegmented(
                listOf("Wallpaper", "Test grid"), if (settings.testGrid) 1 else 0,
                { i -> onChange { it.copy(testGrid = i == 1) } },
            )
        }
    }

    GroupSection("Preview", footer = "Drag the glass around to see it bend what's behind it.") {
        GroupContent(divider = false) {
            CompositionLocalProvider(LocalGlass provides local) {
                WallpaperWindow(Modifier.fillMaxWidth().height(250.dp), 18.dp) {
                    LabPiece(Offset(24f, 30f), 170.dp, 70.dp, 35.dp, { press })
                    LabPiece(Offset(60f, 150f), 76.dp, 76.dp, 17.dp, { press })
                    LabPiece(Offset(200f, 140f), 64.dp, 64.dp, 32.dp, { press })
                }
            }
        }
    }

    GroupSection(
        "Light and press",
        footer = if (settings.motionHighlights) "Motion highlights is on, so tilting the phone moves the light too." else null,
    ) {
        GroupContent { LightPad(env.light) }
        GroupContent(divider = false) {
            SmallLabel("Press")
            GlassSlider(press, { press = it })
        }
    }

    GroupSection("Parameters") {
        LabSlider("Clear ↔ Tinted", lab.look, 0f, 1f) {
            lab = GlassTokens.derive(it, lab.dark, lab.reduceTransparency, lab.increaseContrast)
        }
        LabSlider("Blur (dp)", lab.blurDp, 0f, 40f) { lab = lab.copy(blurDp = it) }
        LabSlider("Frost", lab.frost, 0f, 1f) { lab = lab.copy(frost = it) }
        LabSlider("Tint", lab.tintAmount, 0f, 1f) { lab = lab.copy(tintAmount = it) }
        LabSlider("Saturation", lab.saturation, 0.5f, 2f) { lab = lab.copy(saturation = it) }
        LabSlider("Refraction (dp)", lab.refractDp, 0f, 20f) { lab = lab.copy(refractDp = it) }
        LabSlider("Dispersion", lab.dispersion, 0f, 0.2f) { lab = lab.copy(dispersion = it) }
        LabSlider("Magnify", lab.magnify, 0f, 0.2f) { lab = lab.copy(magnify = it) }
        LabSlider("Specular", lab.specular, 0f, 1.5f) { lab = lab.copy(specular = it) }
        LabSlider("Edge darkening", lab.edgeDark, 0f, 1f) { lab = lab.copy(edgeDark = it) }
        LabSlider("Shadow", lab.shadowAlpha, 0f, 0.5f, divider = false) { lab = lab.copy(shadowAlpha = it) }
    }

    GroupSection("Export", footer = "Save look keeps only the Clear ↔ Tinted position; the rest is for experimenting.") {
        GroupContent(divider = false) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassButton("Copy values", onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Glass tokens", lab.toString()))
                })
                GlassButton("Reset", onClick = { lab = tokens })
                GlassButton("Save look", onClick = { onChange { it.copy(glassLook = lab.look) } }, prominent = true)
            }
        }
    }
}

@Composable
private fun LabPiece(start: Offset, w: androidx.compose.ui.unit.Dp, h: androidx.compose.ui.unit.Dp, r: androidx.compose.ui.unit.Dp, press: () -> Float) {
    val density = LocalDensity.current
    var pos by remember { mutableStateOf(with(density) { Offset(start.x.dp.toPx(), start.y.dp.toPx()) }) }
    GlassSurfaceAuto(
        modifier = Modifier
            .offset { IntOffset(pos.x.roundToInt(), pos.y.roundToInt()) }
            .size(w, h)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        pos += ch.positionChange()
                        ch.consume()
                    }
                }
            },
        cornerRadius = r,
        press = press,
    )
}

@Composable
private fun LabSlider(name: String, value: Float, min: Float, max: Float, divider: Boolean = true, onSet: (Float) -> Unit) {
    val pal = LocalPalette.current
    GroupContent(divider = divider) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SmallLabel(name, Modifier.weight(1f))
            Text(f(value), style = Type.footnote, color = pal.secondary)
        }
        GlassSlider(((value - min) / (max - min)).coerceIn(0f, 1f), { onSet(min + it * (max - min)) })
    }
}

/** Drag the dot to choose where the light comes from. */
@Composable
private fun LightPad(light: GlassLight) {
    val pal = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(120.dp)
                .pointerInput(Unit) {
                    fun set(p: Offset) {
                        val c = Offset(size.width / 2f, size.height / 2f)
                        val d = c - p // light travels from the dot towards the centre
                        if (d.getDistance() > 4f) light.angle = Math.toDegrees(atan2(d.y, d.x).toDouble()).toFloat()
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        set(down.position)
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) break
                            set(ch.position)
                            ch.consume()
                        }
                    }
                }
                .drawBehind {
                    val r = size.minDimension / 2f
                    drawCircle(pal.fill, r)
                    drawCircle(pal.separator, r, style = Stroke(1.dp.toPx()))
                    val a = Math.toRadians(light.angle.toDouble())
                    val src = center - Offset(cos(a).toFloat(), sin(a).toFloat()) * (r - 12.dp.toPx())
                    drawLine(pal.tertiary, src, center, 1.5.dp.toPx())
                    drawCircle(pal.yellow, 9.dp.toPx(), src)
                }
        )
        Spacer(Modifier.size(16.dp))
        Text(
            "Light ${f(light.angle, 0)}°\nDrag the sun around the circle.",
            style = Type.footnote, color = pal.secondary, modifier = Modifier.padding(end = 8.dp),
        )
    }
}
