package app.glasslauncher.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.material3.Text
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.glasslauncher.data.AppIcon
import app.glasslauncher.data.AppInfo
import app.glasslauncher.data.IconCache
import app.glasslauncher.data.IconStyle
import app.glasslauncher.glass.GlassMode
import app.glasslauncher.glass.GlassShaders
import app.glasslauncher.glass.GlassStyle
import app.glasslauncher.glass.GlassSurface
import app.glasslauncher.glass.IconSpec
import app.glasslauncher.glass.LocalGlass
import app.glasslauncher.ui.design.Haptics
import app.glasslauncher.ui.design.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

val LocalIcons = staticCompositionLocalOf<IconCache> { error("IconCache not provided") }

@Composable
fun rememberAppIcon(app: AppInfo, style: IconStyle): AppIcon? {
    val icons = LocalIcons.current
    var icon by remember(app.key, style) { mutableStateOf(icons.peek(app, style)) }
    if (icon == null) {
        LaunchedEffect(app.key, style) { icon = icons.load(app, style) }
    }
    return icon
}

/** Shared between the tiles and the home background so only one claims a long press. */
@Stable
class GestureClaim {
    var claimed = false
}

private enum class Press { Tap, Cancel, Long }

val LabelStyle = Type.caption1.copy(
    color = Color.White,
    fontWeight = FontWeight.Medium,
    textAlign = TextAlign.Center,
    shadow = Shadow(Color(0x80000000), Offset(0f, 1f), 5f),
)

/** iOS app-icon corner: 22.37% of the icon, continuous. */
fun iconRadius(size: Dp) = size * 0.2237f

/**
 * One app: a single Liquid Glass body with the glyph rendered into it (no
 * inner tile). Every per-frame value (position, press, wobble, jiggle,
 * stretch) is read in layout/draw lambdas, so a moving tile never recomposes.
 */
@Composable
fun AppTile(
    app: AppInfo,
    style: IconStyle,
    tint: Int,
    tileSize: Dp,
    labelWidth: Dp,
    position: () -> Offset,
    containerScale: Float,
    showLabel: Boolean,
    onPlatter: Boolean,
    editMode: Boolean,
    isDragged: Boolean,
    lifted: Boolean,
    claim: GestureClaim,
    onTap: (Rect) -> Unit,
    onLongPress: (Rect) -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onRemove: () -> Unit,
) {
    val env = LocalGlass.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val icon = rememberAppIcon(app, style)
    val spec = remember(icon, style, tint) { icon?.let { IconSpec(it, style, tint) } }

    var pressed by remember { mutableStateOf(false) }
    var touch by remember { mutableStateOf(Offset.Unspecified) }
    val press by animateFloatAsState(
        targetValue = when {
            isDragged -> 1.12f
            lifted -> 1.08f
            pressed -> 0.92f
            else -> 1f
        },
        animationSpec = if (pressed || isDragged || lifted) Motion.press else Motion.release,
        label = "press",
    )
    // Drives the glass itself: light from the finger, slightly thicker lens.
    val glow by animateFloatAsState(
        if (pressed || isDragged || lifted) 1f else 0f, if (pressed) Motion.press else Motion.standard, label = "glow",
    )
    val scaleTarget by animateFloatAsState(containerScale, Motion.standard, label = "container")
    val labelAlpha by animateFloatAsState(if (showLabel && !isDragged) 1f else 0f, Motion.standard, label = "label")
    val badge by animateFloatAsState(if (editMode && !isDragged) 1f else 0f, Motion.morph, label = "badge")
    val showBadge by remember { derivedStateOf { badge > 0.01f } }
    val showLabelText by remember { derivedStateOf { labelAlpha > 0.01f } }

    // Glass jelly: -1 while held (squashed), rings back through 0 on release.
    val wobble = remember { Animatable(0f) }
    LaunchedEffect(pressed) {
        if (pressed) wobble.animateTo(-1f, Motion.press) else wobble.animateTo(0f, Motion.wobble)
    }

    // Liquid stretch along the drag direction; springs back when the finger stops.
    val stretch = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    fun stretchBy(delta: Offset) {
        val k = 0.012f
        val target = Offset((delta.x * k).coerceIn(-0.22f, 0.22f), (delta.y * k).coerceIn(-0.22f, 0.22f))
        scope.launch {
            stretch.animateTo(target, Motion.stretchIn)
            stretch.animateTo(Offset.Zero, Motion.stretchBack)
        }
    }

    // Edit-mode jiggle: ±1.7°, ~7 Hz, phase-shifted per icon. Only runs while editing.
    val jiggle = remember { Animatable(0f) }
    val phase = remember(app.key) { (app.key.hashCode() and 0xFF) / 255f * 6.28f }
    LaunchedEffect(editMode, isDragged) {
        if (editMode && !isDragged) {
            val start = System.nanoTime()
            while (true) {
                val t = (System.nanoTime() - start) / 1e9f
                jiggle.snapTo(1.7f * sin(t * 2f * Math.PI.toFloat() * 7f + phase))
                delay(8)
            }
        } else {
            jiggle.animateTo(0f, Motion.release)
        }
    }

    val wobbleHolder = remember { WobbleHolder() }
    val wobbleEnabled = env.mode == GlassMode.SHADER

    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLong by rememberUpdatedState(onLongPress)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentEdit by rememberUpdatedState(editMode)

    Box(
        Modifier
            .offset { position().round() }
            .zIndex(if (isDragged || lifted) 2f else 0f)
            .size(tileSize)
            .graphicsLayer { rotationZ = jiggle.value }
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = press * scaleTarget
                    val w = wobble.value
                    val st = stretch.value
                    val sx = abs(st.x)
                    val sy = abs(st.y)
                    scaleX = s * (1f - 0.06f * w) * (1f + sx - 0.5f * sy)
                    scaleY = s * (1f + 0.06f * w) * (1f + sy - 0.5f * sx)
                    val shader = if (wobbleEnabled && abs(w) > 0.02f) wobbleHolder.get() else null
                    renderEffect = if (shader != null) {
                        shader.setFloatUniform("uSize", size.width, size.height)
                        shader.setFloatUniform("uAmp", w * 4.dp.toPx())
                        GlassShaders.shaderEffect(shader, "content")?.asComposeRenderEffect()
                    } else {
                        null
                    }
                }
                .pointerInput(app.key) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        touch = down.position
                        pressed = true
                        fun bounds(): Rect {
                            val p = position()
                            return Rect(p, Size(size.width.toFloat(), size.height.toFloat()))
                        }
                        val result = if (currentEdit) {
                            // Editing: moving the finger picks the icon up straight away.
                            var r = Press.Cancel
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (ch.changedToUpIgnoreConsumed()) break
                                if ((ch.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                    r = Press.Long
                                    break
                                }
                            }
                            r
                        } else {
                            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                var r = Press.Cancel
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (ch.changedToUpIgnoreConsumed()) {
                                        if (!ch.isConsumed) {
                                            ch.consume()
                                            r = Press.Tap
                                        }
                                        break
                                    }
                                    if (ch.isConsumed) break
                                    if ((ch.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                                }
                                r
                            } ?: Press.Long
                        }
                        when (result) {
                            Press.Tap -> {
                                pressed = false
                                currentOnTap(bounds())
                            }
                            Press.Cancel -> pressed = false
                            Press.Long -> {
                                claim.claimed = true
                                pressed = false
                                var dragging = currentEdit
                                if (dragging) {
                                    Haptics.dragStart(view)
                                    currentOnDragStart()
                                } else {
                                    // iOS: long press shows the menu; keep moving to pick the icon up.
                                    Haptics.longPress(view)
                                    currentOnLong(bounds())
                                }
                                try {
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (ch.changedToUpIgnoreConsumed()) {
                                            ch.consume()
                                            break
                                        }
                                        if (!dragging && (ch.position - down.position).getDistance() > viewConfiguration.touchSlop * 2) {
                                            dragging = true
                                            Haptics.dragStart(view)
                                            currentOnDragStart()
                                        }
                                        if (dragging) {
                                            val delta = ch.positionChange()
                                            if (delta != Offset.Zero) {
                                                currentOnDrag(delta)
                                                stretchBy(delta)
                                            }
                                        }
                                        ch.consume()
                                    }
                                } finally {
                                    if (dragging) currentOnDragEnd()
                                }
                            }
                        }
                    }
                }
        ) {
            GlassSurface(
                modifier = Modifier.fillMaxSize(),
                cornerRadius = iconRadius(tileSize),
                origin = position,
                style = if (onPlatter) GlassStyle.Lite else GlassStyle.Regular,
                extraTint = if (onPlatter) 0.04f else 0f,
                shadow = if (onPlatter) 0f else 0.6f,
                press = { glow },
                touch = { touch },
                icon = spec,
            )
        }

        if (showLabelText) {
            Text(
                text = app.label,
                style = LabelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset { IntOffset(0, (tileSize.toPx() + 5.dp.toPx()).roundToInt()) }
                    .requiredWidth(labelWidth)
                    .graphicsLayer { alpha = labelAlpha },
            )
        }

        if (showBadge) {
            // Glass "–" badge.
            var badgePos by remember { mutableStateOf(Offset.Zero) }
            GlassSurface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset((-8).dp, (-8).dp)
                    .size(24.dp)
                    .onGloballyPositioned { badgePos = it.positionInRoot() }
                    .graphicsLayer {
                        scaleX = badge
                        scaleY = badge
                    }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            val up = waitForUpOrCancellation()
                            if (up != null) {
                                up.consume()
                                onRemove()
                            }
                        }
                    },
                cornerRadius = 12.dp,
                origin = { badgePos },
                extraTint = 0.25f,
                shadow = 0.4f,
            ) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(11.dp, 2.dp)
                        .drawBehind {
                            drawRoundRect(Color.White, cornerRadius = CornerRadius(size.height / 2f))
                        }
                )
            }
        }
    }
}

private class WobbleHolder {
    private var shader: android.graphics.RuntimeShader? = null
    private var tried = false
    fun get(): android.graphics.RuntimeShader? {
        if (!tried) {
            tried = true
            shader = GlassShaders.newWobble()
        }
        return shader
    }
}

private fun Offset.round() = IntOffset(x.roundToInt(), y.roundToInt())

/**
 * An icon placed by normal layout (drawer rows, menus): same renderer as the
 * home screen, sampling the wallpaper at its real position.
 */
@Composable
fun GlassAppIcon(
    app: AppInfo,
    style: IconStyle,
    tint: Int,
    size: Dp,
    modifier: Modifier = Modifier,
    glassStyle: GlassStyle = GlassStyle.Lite,
    parent: GlassStyle = GlassStyle.Frosted,
) {
    val icon = rememberAppIcon(app, style)
    val spec = remember(icon, style, tint) { icon?.let { IconSpec(it, style, tint) } }
    var pos by remember { mutableStateOf(Offset.Zero) }
    GlassSurface(
        modifier = modifier.size(size).onGloballyPositioned { pos = it.positionInRoot() },
        cornerRadius = iconRadius(size),
        origin = { pos },
        style = glassStyle,
        parent = parent,
        shadow = 0f,
        icon = spec,
    )
}
