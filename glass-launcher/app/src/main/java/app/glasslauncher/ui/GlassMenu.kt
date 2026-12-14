package app.glasslauncher.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.glasslauncher.glass.GlassStyle
import app.glasslauncher.glass.GlassSurface
import app.glasslauncher.ui.design.Haptics
import app.glasslauncher.ui.design.LocalPalette
import app.glasslauncher.ui.design.Type
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Immutable
class MenuEntry(
    val label: String,
    val icon: ImageVector? = null,
    val image: ImageBitmap? = null,
    val destructive: Boolean = false,
    /** Draws a thicker group gap above this entry. */
    val groupStart: Boolean = false,
    val onClick: () -> Unit,
)

@Immutable
class MenuRequest(
    /** The app key the menu belongs to (that icon stays lifted), or null. */
    val key: String?,
    /** Anchor in root pixels. */
    val anchor: Rect,
    val entries: List<MenuEntry>,
    /** Dim what is behind (the drawer); the home screen dims itself. */
    val scrim: Boolean,
)

/** One glass context menu at a time, shown above everything. */
@Stable
class MenuController(private val scope: CoroutineScope) {
    var request by mutableStateOf<MenuRequest?>(null)
        private set
    val progress = Animatable(0f)
    val openKey: String? get() = request?.key

    fun show(r: MenuRequest) {
        request = r
        scope.launch {
            progress.snapTo(0f)
            progress.animateTo(1f, Motion.morph)
        }
    }

    fun dismiss(then: (() -> Unit)? = null) {
        if (request == null) return
        then?.invoke()
        scope.launch {
            progress.animateTo(0f, Motion.standard)
            request = null
        }
    }

    fun dismissNow() {
        request = null
        scope.launch { progress.snapTo(0f) }
    }
}

private val RowH = 46.dp
private val GapH = 8.dp
private val MenuW = 254.dp

/**
 * The context menu grows out of the long-pressed icon (scale + fade from the
 * icon's corner) as a frosted glass platter, like iOS.
 */
@Composable
fun GlassMenuHost(menus: MenuController) {
    val req = menus.request ?: return
    val pal = LocalPalette.current
    val view = LocalView.current
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val margin = with(density) { 12.dp.toPx() }
        val gap = with(density) { 10.dp.toPx() }
        val menuW = with(density) { MenuW.toPx() }
        val menuH = with(density) {
            req.entries.size * RowH.toPx() + req.entries.count { it.groupStart } * GapH.toPx()
        }
        val a = req.anchor
        val below = a.bottom + gap + menuH <= h - margin * 4
        val top = if (below) a.bottom + gap else (a.top - gap - menuH).coerceAtLeast(margin * 3)
        val alignLeft = a.center.x < w / 2f
        val left = (if (alignLeft) a.left else a.right - menuW).coerceIn(margin, w - margin - menuW)
        val topLeft = Offset(left, top)
        val pivot = TransformOrigin(
            ((a.center.x - left) / menuW).coerceIn(0f, 1f),
            if (below) 0f else 1f,
        )

        // Tap anywhere else to dismiss.
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    if (req.scrim) drawRect(Color.Black.copy(alpha = 0.28f * menus.progress.value.coerceIn(0f, 1f)))
                }
                .pointerInput(req) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        waitForUpOrCancellation()?.consume()
                        menus.dismiss()
                    }
                }
        )

        GlassSurface(
            modifier = Modifier
                .offset { IntOffset(topLeft.x.roundToInt(), topLeft.y.roundToInt()) }
                .size(MenuW, with(density) { menuH.toDp() })
                .graphicsLayer {
                    val p = menus.progress.value
                    transformOrigin = pivot
                    val s = 0.35f + 0.65f * p
                    scaleX = s
                    scaleY = s
                    alpha = p.coerceIn(0f, 1f)
                },
            cornerRadius = 24.dp,
            origin = { topLeft },
            style = GlassStyle.Frosted,
            shadow = 1f,
        ) {
            Column(Modifier.fillMaxWidth()) {
                req.entries.forEachIndexed { i, e ->
                    if (e.groupStart && i > 0) {
                        Box(Modifier.fillMaxWidth().height(GapH).drawBehind { drawRect(pal.separator.copy(alpha = 0.35f)) })
                    } else if (e.groupStart) {
                        Box(Modifier.fillMaxWidth().height(GapH))
                    } else if (i > 0) {
                        Box(
                            Modifier.fillMaxWidth().height(0.5.dp).padding(start = 0.dp)
                                .drawBehind { drawRect(pal.separator) }
                        )
                    }
                    MenuRow(e) {
                        Haptics.tick(view)
                        menus.dismiss(e.onClick)
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuRow(e: MenuEntry, onClick: () -> Unit) {
    val pal = LocalPalette.current
    var pressed by remember { mutableStateOf(false) }
    val color = if (e.destructive) pal.red else pal.label
    Row(
        Modifier
            .fillMaxWidth()
            .height(RowH - 0.5.dp)
            .drawBehind { if (pressed) drawRect(pal.fill) }
            .pointerInput(e) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = { onClick() },
                )
            }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            e.label, style = Type.body, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        when {
            e.image != null -> Image(e.image, null, Modifier.size(22.dp))
            e.icon != null -> Icon(e.icon, null, tint = color, modifier = Modifier.size(20.dp))
        }
    }
}
