package app.glasslauncher.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.glasslauncher.glass.ContinuousShape
import app.glasslauncher.glass.GlassStyle
import app.glasslauncher.glass.GlassSurfaceAuto
import app.glasslauncher.glass.LensFx
import app.glasslauncher.glass.LocalGlass
import app.glasslauncher.ui.Motion
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * iOS 26 switch: 51 x 31 dp. While pressed or dragged the knob grows and
 * becomes a clear glass lens over the track; it snaps back to a white knob
 * on release. Taps and drags both work.
 */
@Composable
fun GlassToggle(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val env = LocalGlass.current
    val pal = LocalPalette.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val fx = remember { LensFx() }
    val pos = remember { Animatable(if (checked) 1f else 0f) }
    var pressed by remember { mutableStateOf(false) }
    val lens by animateFloatAsState(if (pressed) 1f else 0f, Motion.press, label = "lens")
    val current by rememberUpdatedState(checked)
    val change by rememberUpdatedState(onChange)
    LaunchedEffect(checked) { if (!pressed) pos.animateTo(if (checked) 1f else 0f, Motion.morph) }

    Box(
        modifier
            .size(67.dp, 47.dp)
            .graphicsLayer {
                if (fx.available) {
                    val k = knobRect(size, pos.value, lens, this)
                    renderEffect = fx.effect(env, k, lens = lens, knob = Color.White, magnify = 0.10f, shadowAlpha = 0.18f * (1f - lens))
                }
            }
            .drawBehind {
                val tw = 51.dp.toPx()
                val th = 31.dp.toPx()
                val left = (size.width - tw) / 2f
                val top = (size.height - th) / 2f
                drawRoundRect(
                    lerp(pal.fill, pal.green, pos.value.coerceIn(0f, 1f)),
                    Offset(left, top), Size(tw, th), CornerRadius(th / 2f),
                )
                if (!fx.available) {
                    val k = knobRect(size, pos.value, 0f, this)
                    drawRoundRect(Color.White, k.topLeft, k.size, CornerRadius(k.height / 2f))
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    pressed = true
                    val travel = (51 - 4 - 27).dp.toPx()
                    val start = pos.value
                    var moved = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (ch.changedToUpIgnoreConsumed()) break
                        val dx = ch.position.x - down.position.x
                        if (abs(dx) > viewConfiguration.touchSlop) moved = true
                        if (moved) {
                            val v = (start + dx / travel).coerceIn(-0.12f, 1.12f)
                            scope.launch { pos.snapTo(v) }
                        }
                        ch.consume()
                    }
                    pressed = false
                    val next = if (moved) pos.value > 0.5f else !current
                    scope.launch { pos.animateTo(if (next) 1f else 0f, Motion.morph) }
                    if (next != current) {
                        Haptics.toggle(view, next)
                        change(next)
                    }
                }
            }
    )
}

private fun knobRect(size: Size, pos: Float, lens: Float, density: androidx.compose.ui.unit.Density): Rect =
    with(density) {
        val tw = 51.dp.toPx()
        val left = (size.width - tw) / 2f
        val kw = 27.dp.toPx() + 14.dp.toPx() * lens
        val kh = 27.dp.toPx() + 8.dp.toPx() * lens
        val travel = tw - 4.dp.toPx() - 27.dp.toPx()
        val cx = left + 2.dp.toPx() + 13.5.dp.toPx() + travel * pos
        Rect(Offset(cx - kw / 2f, size.height / 2f - kh / 2f), Size(kw, kh))
    }

/**
 * iOS 26 slider: thin track, filled part in [fillColor], a glass capsule
 * thumb that grows into a magnifying lens while dragged and stretches in the
 * drag direction. [steps] > 0 snaps to detents with a haptic tick each.
 */
@Composable
fun GlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    fillColor: Color? = null,
    onFinished: () -> Unit = {},
    startIcon: ImageVector? = null,
    endIcon: ImageVector? = null,
) {
    val env = LocalGlass.current
    val pal = LocalPalette.current
    val view = LocalView.current
    val fx = remember { LensFx() }
    var pressed by remember { mutableStateOf(false) }
    val lens by animateFloatAsState(if (pressed) 1f else 0f, Motion.press, label = "lens")
    val stretch = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(value)
    val change by rememberUpdatedState(onValueChange)
    val finished by rememberUpdatedState(onFinished)
    val fill = fillColor ?: pal.label
    var lastStep by remember { mutableIntStateOf(-1) }

    Row(modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        if (startIcon != null) {
            Icon(startIcon, null, tint = pal.secondary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(4.dp))
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .graphicsLayer {
                    if (fx.available) {
                        val r = thumbRect(size, current, lens, stretch.value, this)
                        renderEffect = fx.effect(env, r, lens = lens, knob = Color.White, magnify = 0.28f, shadowAlpha = 0.2f * (1f - lens))
                    }
                }
                .drawBehind {
                    val inset = 20.dp.toPx()
                    val th = 6.dp.toPx()
                    val y = size.height / 2f - th / 2f
                    val w = size.width - 2 * inset
                    drawRoundRect(pal.fill, Offset(inset, y), Size(w, th), CornerRadius(th / 2f))
                    drawRoundRect(fill, Offset(inset, y), Size(w * current.coerceIn(0f, 1f), th), CornerRadius(th / 2f))
                    if (steps > 0) {
                        for (i in 0..steps + 1) {
                            val x = inset + w * i / (steps + 1f)
                            drawCircle(pal.tertiary, 1.5.dp.toPx(), Offset(x, y + th + 5.dp.toPx()))
                        }
                    }
                    if (!fx.available) {
                        val r = thumbRect(size, current, 0f, 0f, this)
                        drawRoundRect(Color.White, r.topLeft, r.size, CornerRadius(r.height / 2f))
                    }
                }
                .pointerInput(steps) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        pressed = true
                        val inset = 20.dp.toPx()
                        val w = size.width - 2 * inset
                        fun valueAt(x: Float): Float {
                            val v = ((x - inset) / w).coerceIn(0f, 1f)
                            return if (steps > 0) (v * (steps + 1)).roundToInt() / (steps + 1f) else v
                        }
                        fun emit(v: Float) {
                            if (steps > 0) {
                                val s = (v * (steps + 1)).roundToInt()
                                if (s != lastStep) {
                                    if (lastStep >= 0) Haptics.tick(view)
                                    lastStep = s
                                }
                            }
                            change(v)
                        }
                        lastStep = if (steps > 0) (current * (steps + 1)).roundToInt() else -1
                        // Tap on the track jumps; dragging from the thumb keeps the offset.
                        val thumbX = inset + w * current
                        val grabOffset = if (abs(down.position.x - thumbX) < 28.dp.toPx()) down.position.x - thumbX else 0f
                        emit(valueAt(down.position.x - grabOffset))
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (ch.changedToUpIgnoreConsumed()) break
                            val dx = ch.positionChange().x
                            if (dx != 0f) {
                                emit(valueAt(ch.position.x - grabOffset))
                                val target = (dx / 18.dp.toPx()).coerceIn(-1f, 1f)
                                scope.launch {
                                    stretch.animateTo(target, Motion.press)
                                    stretch.animateTo(0f, Motion.release)
                                }
                            }
                            ch.consume()
                        }
                        pressed = false
                        finished()
                    }
                }
        )
        if (endIcon != null) {
            Spacer(Modifier.width(4.dp))
            Icon(endIcon, null, tint = pal.secondary, modifier = Modifier.size(22.dp))
        }
    }
}

private fun thumbRect(size: Size, value: Float, lens: Float, stretch: Float, density: androidx.compose.ui.unit.Density): Rect =
    with(density) {
        val inset = 20.dp.toPx()
        val w = size.width - 2 * inset
        val cx = inset + w * value.coerceIn(0f, 1f)
        val tw = 38.dp.toPx() * (1f + 0.35f * lens) * (1f + 0.18f * abs(stretch))
        val th = 24.dp.toPx() * (1f + 0.35f * lens) * (1f - 0.08f * abs(stretch))
        Rect(Offset(cx - tw / 2f, size.height / 2f - th / 2f), Size(tw, th))
    }

/**
 * iOS 26 segmented control. The selection is a glass droplet: when it moves,
 * the old and new positions are merged with a smooth minimum, so it flows
 * like liquid; while dragged it becomes a lens magnifying the labels under it.
 */
@Composable
fun GlassSegmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val env = LocalGlass.current
    val pal = LocalPalette.current
    val view = LocalView.current
    val fx = remember { LensFx() }
    val pos = remember { Animatable(selected.toFloat()) }
    val leaving = remember { Animatable(0f) }
    var from by remember { mutableFloatStateOf(selected.toFloat()) }
    var pressed by remember { mutableStateOf(false) }
    val lens by animateFloatAsState(if (pressed) 1f else 0f, Motion.press, label = "lens")
    val scope = rememberCoroutineScope()
    val select by rememberUpdatedState(onSelect)
    val current by rememberUpdatedState(selected)
    val n = options.size
    val knobColor = if (pal.dark) Color(0xFF636366) else Color.White

    LaunchedEffect(selected) {
        if (pressed) return@LaunchedEffect
        if (pos.value.roundToInt() != selected) {
            from = pos.value
            leaving.snapTo(1f)
            launch { leaving.animateTo(0f, Motion.standard) }
        }
        pos.animateTo(selected.toFloat(), Motion.morph)
    }

    Box(modifier.fillMaxWidth().height(40.dp)) {
        val labelStyle = Type.subhead.copy(textAlign = TextAlign.Center)
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (fx.available) {
                        val segW = (size.width - 4.dp.toPx()) / n
                        val h = size.height - 4.dp.toPx()
                        fun seg(i: Float, scale: Float) = Rect(
                            Offset(2.dp.toPx() + i * segW + segW * (1 - scale) / 2f, 2.dp.toPx() + h * (1 - scale) / 2f),
                            Size(segW * scale, h * scale),
                        )
                        val grow = 1f + 0.12f * lens
                        val a = seg(pos.value, grow)
                        val b = if (leaving.value > 0.01f) seg(from, leaving.value) else null
                        renderEffect = fx.effect(
                            env, a, b, merge = 18.dp.toPx(), lens = lens, knob = knobColor,
                            magnify = 0.22f, shadowAlpha = 0.12f * (1f - lens),
                        )
                    }
                }
                .drawBehind {
                    drawRoundRect(pal.fill, Offset.Zero, size, CornerRadius(size.height / 2f))
                    if (!fx.available) {
                        val segW = (size.width - 4.dp.toPx()) / n
                        drawRoundRect(
                            knobColor, Offset(2.dp.toPx() + pos.value * segW, 2.dp.toPx()),
                            Size(segW, size.height - 4.dp.toPx()), CornerRadius(size.height / 2f),
                        )
                    }
                }
                .pointerInput(n) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val segW = size.width / n.toFloat()
                        fun indexAt(x: Float) = (x / segW).toInt().coerceIn(0, n - 1)
                        val onKnob = indexAt(down.position.x) == current
                        if (onKnob) pressed = true
                        var last = indexAt(down.position.x)
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (ch.changedToUpIgnoreConsumed()) break
                            if (onKnob) {
                                val f = (ch.position.x / segW - 0.5f).coerceIn(-0.15f, n - 0.85f)
                                scope.launch { pos.snapTo(f) }
                                val i = indexAt(ch.position.x)
                                if (i != last) {
                                    last = i
                                    Haptics.tick(view)
                                }
                            }
                            ch.consume()
                        }
                        pressed = false
                        val target = if (onKnob) last else indexAt(down.position.x)
                        scope.launch { pos.animateTo(target.toFloat(), Motion.morph) }
                        if (target != current) {
                            if (!onKnob) Haptics.tick(view)
                            select(target)
                        }
                    }
                }
        ) {
            // Labels under the droplet (the lens refracts these).
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                options.forEach { Text(it, style = labelStyle, color = pal.label, modifier = Modifier.weight(1f)) }
            }
        }
        // The selected label sits crisply on top of the solid droplet.
        Row(
            Modifier.fillMaxSize().graphicsLayer { alpha = 1f - lens },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { i, label ->
                val w = (1f - abs(pos.value - i)).coerceIn(0f, 1f)
                Text(
                    label,
                    style = labelStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = (if (pal.dark) Color.White else Color.Black).copy(alpha = w),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** Glass capsule button. Prominent = tinted with [tint]. Lifts and lights up on press. */
@Composable
fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    prominent: Boolean = false,
    tint: Color? = null,
    icon: ImageVector? = null,
    style: GlassStyle = GlassStyle.Regular,
    parent: GlassStyle = GlassStyle.Regular,
) {
    val pal = LocalPalette.current
    PressGlass(
        onClick = onClick,
        modifier = modifier.heightIn(min = 44.dp),
        radius = 22.dp,
        style = style,
        parent = parent,
        fill = if (prominent) (tint ?: pal.blue) else null,
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(icon, null, tint = if (prominent) Color.White else pal.label, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(text, style = Type.headline, color = if (prominent) Color.White else pal.label)
        }
    }
}

/** Glass circle with a glyph (Done ✓, close ×, settings). */
@Composable
fun GlassCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    fill: Color? = null,
    style: GlassStyle = GlassStyle.Regular,
    parent: GlassStyle = GlassStyle.Regular,
) {
    val pal = LocalPalette.current
    PressGlass(onClick, modifier.size(size), size / 2, style, parent, fill) {
        Icon(
            icon, contentDescription,
            tint = if (fill != null) Color.White else pal.label,
            modifier = Modifier.align(Alignment.Center).size(size * 0.48f),
        )
    }
}

/** Shared press behaviour: spring lift (+6%), light from the finger, haptic-free tap. */
@Composable
fun PressGlass(
    onClick: () -> Unit,
    modifier: Modifier,
    radius: Dp,
    style: GlassStyle,
    parent: GlassStyle,
    fill: Color?,
    content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    var touch by remember { mutableStateOf(Offset.Unspecified) }
    val press by animateFloatAsState(if (pressed) 1f else 0f, if (pressed) Motion.press else Motion.release, label = "press")
    val click by rememberUpdatedState(onClick)
    GlassSurfaceAuto(
        modifier = modifier
            .graphicsLayer {
                val s = 1f + 0.06f * press
                scaleX = s
                scaleY = s
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    touch = down.position
                    pressed = true
                    var inside = true
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (ch.changedToUpIgnoreConsumed()) {
                            if (inside && !ch.isConsumed) {
                                ch.consume()
                                click()
                            }
                            break
                        }
                        if (ch.isConsumed) { inside = false; break }
                        touch = ch.position
                        val p = ch.position
                        inside = p.x >= -16f && p.y >= -16f && p.x <= size.width + 16f && p.y <= size.height + 16f
                    }
                    pressed = false
                }
            },
        cornerRadius = radius,
        style = style,
        parent = parent,
        extraTint = 0f,
        shadow = if (style == GlassStyle.Regular) 0.7f else 0f,
        press = { press },
        touch = { touch },
    ) {
        if (fill != null) {
            Box(
                Modifier
                    .matchParentSize()
                    .drawBehind {
                        val o = ContinuousShape(radius).createOutline(size, layoutDirection, this)
                        drawOutlineFill(o, fill.copy(alpha = 0.82f))
                    }
            )
        }
        content()
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawOutlineFill(
    o: androidx.compose.ui.graphics.Outline, color: Color,
) {
    when (o) {
        is androidx.compose.ui.graphics.Outline.Generic -> drawPath(o.path, color)
        is androidx.compose.ui.graphics.Outline.Rounded -> drawRoundRect(
            color, Offset(o.roundRect.left, o.roundRect.top),
            Size(o.roundRect.width, o.roundRect.height), CornerRadius(o.roundRect.topLeftCornerRadius.x),
        )
        is androidx.compose.ui.graphics.Outline.Rectangle -> drawRect(color, o.rect.topLeft, o.rect.size)
    }
}

/** iOS inset-grouped section on a frosted sheet (no lensing: content material). */
@Composable
fun GroupSection(
    title: String?,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val pal = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(bottom = 22.dp)) {
        if (title != null) {
            Text(
                title.uppercase(), style = Type.footnote, color = pal.secondary,
                modifier = Modifier.padding(start = 20.dp, bottom = 7.dp),
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .drawBehind {
                    val o = ContinuousShape(26.dp).createOutline(size, layoutDirection, this)
                    drawOutlineFill(o, pal.group)
                },
            content = content,
        )
        if (footer != null) {
            Text(
                footer, style = Type.footnote, color = pal.secondary,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 7.dp),
            )
        }
    }
}

/** A row in a [GroupSection]: title, optional subtitle, trailing control. */
@Composable
fun GroupRow(
    title: String,
    subtitle: String? = null,
    divider: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val pal = LocalPalette.current
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .then(
                    if (onClick != null) {
                        Modifier.pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                val up = waitForUpOrCancellation()
                                if (up != null && (up.position - down.position).getDistance() < viewConfiguration.touchSlop) onClick()
                            }
                        }
                    } else {
                        Modifier
                    }
                )
                .padding(start = 18.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = Type.body, color = pal.label)
                if (subtitle != null) Text(subtitle, style = Type.footnote, color = pal.secondary)
            }
            trailing()
        }
        if (divider) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = if (leading != null) 58.dp else 18.dp)
                    .height(0.5.dp)
                    .drawBehind { drawRect(pal.separator) }
            )
        }
    }
}

/** Free content inside a [GroupSection] with standard padding. */
@Composable
fun GroupContent(divider: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val pal = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), content = content)
    if (divider) {
        Box(Modifier.fillMaxWidth().padding(start = 18.dp).height(0.5.dp).drawBehind { drawRect(pal.separator) })
    }
}

@Composable
fun SmallLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = Type.footnote, color = LocalPalette.current.secondary, modifier = modifier)
}
