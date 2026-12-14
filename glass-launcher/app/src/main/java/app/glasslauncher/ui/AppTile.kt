package app.glasslauncher.ui

import android.graphics.RenderEffect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.glasslauncher.data.AppIcon
import app.glasslauncher.data.AppInfo
import app.glasslauncher.data.IconCache
import app.glasslauncher.data.IconStyle
import app.glasslauncher.glass.GlassMode
import app.glasslauncher.glass.GlassShaders
import app.glasslauncher.glass.GlassSurface
import app.glasslauncher.glass.GlassTint
import app.glasslauncher.glass.LocalGlass
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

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

val LabelStyle = TextStyle(
    color = Color.White,
    fontSize = 12.sp,
    fontWeight = FontWeight.Medium,
    textAlign = TextAlign.Center,
    shadow = Shadow(Color(0x99000000), Offset(0f, 1.5f), 6f),
)

/**
 * One app on a rounded glass tile.
 *
 * Every per-frame value (position, press scale, wobble, jiggle) is read inside
 * layout/draw lambdas, so a moving or wobbling tile never recomposes.
 */
@Composable
fun AppTile(
    app: AppInfo,
    style: IconStyle,
    tileSize: Dp,
    labelWidth: Dp,
    position: () -> Offset,
    containerScale: Float,
    showLabel: Boolean,
    editMode: Boolean,
    isDragged: Boolean,
    claim: GestureClaim,
    onTap: (Rect) -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onRemove: () -> Unit,
) {
    val env = LocalGlass.current
    val haptics = LocalHapticFeedback.current
    val icon = rememberAppIcon(app, style)

    var pressed by remember { mutableStateOf(false) }
    val press by animateFloatAsState(
        targetValue = when {
            isDragged -> 1.12f
            pressed -> 0.92f
            else -> 1f
        },
        animationSpec = if (pressed || isDragged) Motion.press else Motion.release,
        label = "press",
    )
    val scaleTarget by animateFloatAsState(containerScale, Motion.smooth, label = "container")
    val labelAlpha by animateFloatAsState(
        if (showLabel && !isDragged) 1f else 0f, Motion.smooth, label = "label",
    )
    val badge by animateFloatAsState(if (editMode && !isDragged) 1f else 0f, Motion.pop, label = "badge")
    val showBadge by remember { derivedStateOf { badge > 0.01f } }
    val showLabelText by remember { derivedStateOf { labelAlpha > 0.01f } }

    // Glass jelly: -1 while held (squashed), rings back through 0 on release.
    val wobble = remember { Animatable(0f) }
    LaunchedEffect(pressed) {
        if (pressed) wobble.animateTo(-1f, Motion.press) else wobble.animateTo(0f, Motion.wobble)
    }

    // Edit-mode jiggle, built from springs; only runs while editing.
    val jiggle = remember { Animatable(0f) }
    LaunchedEffect(editMode, isDragged) {
        if (editMode && !isDragged) {
            delay(Random.nextLong(0, 140))
            var dir = if (Random.nextBoolean()) 1f else -1f
            while (true) {
                jiggle.animateTo(1.4f * dir, Motion.jiggle)
                dir = -dir
            }
        } else {
            jiggle.animateTo(0f, Motion.release)
        }
    }

    // Compiled on first press, not at startup; null in Battery Saver / Off.
    val wobbleHolder = remember { WobbleHolder() }
    val wobbleEnabled = env.mode == GlassMode.SHADER

    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentEdit by rememberUpdatedState(editMode)

    Box(
        Modifier
            .offset { position().round() }
            .zIndex(if (isDragged) 2f else 0f)
            .size(tileSize)
            .graphicsLayer { rotationZ = jiggle.value }
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = press * scaleTarget
                    val w = wobble.value
                    scaleX = s * (1f - 0.035f * w)
                    scaleY = s * (1f + 0.035f * w)
                    val shader = if (wobbleEnabled && abs(w) > 0.02f) wobbleHolder.get() else null
                    renderEffect = if (shader != null) {
                        shader.setFloatUniform("uSize", size.width, size.height)
                        shader.setFloatUniform("uAmp", w * 2.5.dp.toPx())
                        RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
                    } else {
                        null
                    }
                }
                .pointerInput(app.key) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        pressed = true
                        val result = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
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
                        when (result) {
                            Press.Tap -> {
                                pressed = false
                                if (!currentEdit) {
                                    val p = position()
                                    currentOnTap(Rect(p, androidx.compose.ui.geometry.Size(size.width.toFloat(), size.height.toFloat())))
                                }
                            }
                            Press.Cancel -> pressed = false
                            Press.Long -> {
                                claim.claimed = true
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                pressed = false
                                currentOnDragStart()
                                try {
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (ch.changedToUpIgnoreConsumed()) {
                                            ch.consume()
                                            break
                                        }
                                        val delta = ch.positionChange()
                                        if (delta != Offset.Zero) currentOnDrag(delta)
                                        ch.consume()
                                    }
                                } finally {
                                    currentOnDragEnd()
                                }
                            }
                        }
                    }
                }
        ) {
            GlassSurface(
                modifier = Modifier.fillMaxSize(),
                cornerRadius = tileSize * 0.27f,
                origin = position,
                tint = if (icon?.glyph == true) GlassTint.Light else GlassTint.Clear,
            ) {
                if (icon != null) {
                    Image(
                        bitmap = icon.image,
                        contentDescription = app.label,
                        filterQuality = FilterQuality.Medium,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(if (icon.glyph) tileSize else tileSize * 0.74f),
                    )
                }
            }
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
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .offset((-7).dp, (-7).dp)
                    .size(24.dp)
                    .graphicsLayer {
                        scaleX = badge
                        scaleY = badge
                    }
                    .clip(CircleShape)
                    .background(Color(0xE63A3A40))
                    .border(1.dp, Color(0x40FFFFFF), CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onRemove,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(width = 10.dp, height = 2.dp)
                        .background(Color.White, RoundedCornerShape(1.dp))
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

/** Plain icon (no glass), for drawer rows. */
@Composable
fun AppIconImage(app: AppInfo, style: IconStyle, size: Dp, modifier: Modifier = Modifier) {
    val icon = rememberAppIcon(app, style)
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        if (icon != null) {
            if (icon.glyph) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color(0x26FFFFFF), RoundedCornerShape(size * 0.27f))
                        .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(size * 0.27f))
                )
            }
            Image(
                bitmap = icon.image,
                contentDescription = null,
                filterQuality = FilterQuality.Medium,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
