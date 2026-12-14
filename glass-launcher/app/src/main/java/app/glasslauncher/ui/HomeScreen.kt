package app.glasslauncher.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.glasslauncher.data.AppInfo
import app.glasslauncher.data.HomeLayout
import app.glasslauncher.data.LauncherSettings
import app.glasslauncher.data.MAX_DOCK
import app.glasslauncher.glass.GlassSurface
import app.glasslauncher.glass.GlassSurfaceAuto
import app.glasslauncher.glass.GlassTint
import app.glasslauncher.glass.Lens
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** All positions are in root (window) pixels. */
@Immutable
class HomeGeometry(
    val tilePx: Float,
    val columns: Int,
    val rows: Int,
    val cellW: Float,
    val cellH: Float,
    val gridLeft: Float,
    val gridTop: Float,
    val labelPx: Float,
    val dockRect: Rect,
    val dockScale: Float,
) {
    val capacity get() = columns * rows
    private val dockSlotW get() = dockRect.width / MAX_DOCK

    fun gridSlot(i: Int): Offset {
        val col = i % columns
        val row = i / columns
        return Offset(
            gridLeft + col * cellW + (cellW - tilePx) / 2f,
            gridTop + row * cellH + (cellH - tilePx - labelPx) / 2f,
        )
    }

    private fun dockStart(count: Int) = dockRect.center.x - dockSlotW * count / 2f

    fun dockSlot(i: Int, count: Int): Offset {
        val cx = dockStart(count) + dockSlotW * (i + 0.5f)
        return Offset(cx - tilePx / 2f, dockRect.center.y - tilePx / 2f)
    }

    fun gridIndexAt(p: Offset): Int {
        val col = floor((p.x - gridLeft) / cellW).toInt().coerceIn(0, columns - 1)
        val row = floor((p.y - gridTop) / cellH).toInt().coerceIn(0, rows - 1)
        return row * columns + col
    }

    fun dockIndexAt(x: Float, count: Int): Int =
        floor((x - dockStart(count)) / dockSlotW).toInt().coerceIn(0, max(0, count - 1))

    fun isOverDock(p: Offset) = p.y > dockRect.top - tilePx * 0.25f

    companion object {
        fun compute(
            width: Float, height: Float, topInset: Float, bottomInset: Float,
            settings: LauncherSettings, banner: Boolean, density: Density,
        ): HomeGeometry = with(density) {
            val tile = settings.iconSizeDp.dp.toPx()
            val side = 14.dp.toPx()
            val dockTile = min(tile, (width - 2 * side - 24.dp.toPx()) / MAX_DOCK - 14.dp.toPx())
            val dockH = dockTile + 28.dp.toPx()
            val dockBottom = height - bottomInset - 10.dp.toPx()
            val dock = Rect(side, dockBottom - dockH, width - side, dockBottom)
            val gridTop = topInset + 18.dp.toPx() + if (banner) 84.dp.toPx() else 0f
            val gridBottom = dock.top - 14.dp.toPx()
            val label = if (settings.showLabels) 20.dp.toPx() else 0f
            val minCell = tile + label + 18.dp.toPx()
            val avail = max(minCell, gridBottom - gridTop)
            val rows = max(1, floor(avail / minCell).toInt())
            val cellH = min(avail / rows, minCell * 1.5f)
            val gridLeft = 8.dp.toPx()
            HomeGeometry(
                tilePx = tile,
                columns = settings.columns,
                rows = rows,
                cellW = (width - 2 * gridLeft) / settings.columns,
                cellH = cellH,
                gridLeft = gridLeft,
                gridTop = gridTop,
                labelPx = label,
                dockRect = dock,
                dockScale = dockTile / tile,
            )
        }
    }
}

/** Live working copy of the layout while an icon is being dragged. */
@Stable
class DragState {
    var key by mutableStateOf<String?>(null)
    var topLeft by mutableStateOf(Offset.Zero)
    val home = mutableStateListOf<String>()
    val dock = mutableStateListOf<String>()
}

@Composable
fun HomeScreen(
    apps: Map<String, AppInfo>,
    layout: HomeLayout,
    settings: LauncherSettings,
    sheet: SheetState,
    overlayProgress: () -> Float,
    editMode: Boolean,
    onEditModeChange: (Boolean) -> Unit,
    showDefaultBanner: Boolean,
    onSetDefault: () -> Unit,
    onLaunch: (AppInfo, Rect) -> Unit,
    onSaveLayout: (List<String>, List<String>) -> Unit,
    onOpenSettings: () -> Unit,
    onPickWallpaper: () -> Unit,
    onExpandNotifications: () -> Unit,
    onCapacity: (Int) -> Unit,
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val insets = WindowInsets.systemBars
    val topInset = insets.getTop(density).toFloat()
    val bottomInset = insets.getBottom(density).toFloat()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val geo = remember(w, h, topInset, bottomInset, settings, showDefaultBanner, density) {
            HomeGeometry.compute(w, h, topInset, bottomInset, settings, showDefaultBanner, density)
        }
        LaunchedEffect(geo.capacity) { onCapacity(geo.capacity) }

        // What is saved, limited to installed apps and what fits on screen.
        val saved = remember(layout, apps, geo.capacity) {
            val home = layout.home.filter { it in apps }
            Triple(home.take(geo.capacity), home.drop(geo.capacity), layout.dock.filter { it in apps }.take(MAX_DOCK))
        }
        val hiddenOverflow = saved.second
        // Optimistic copy shown between "drop" and DataStore echoing it back.
        var pending by remember { mutableStateOf<Pair<List<String>, List<String>>?>(null) }
        LaunchedEffect(layout) { pending = null }

        val drag = remember { DragState() }
        val dragging = drag.key != null
        val homeKeys: List<String> = when {
            dragging -> drag.home
            pending != null -> pending!!.first
            else -> saved.first
        }
        val dockKeys: List<String> = when {
            dragging -> drag.dock
            pending != null -> pending!!.second
            else -> saved.third
        }

        fun commit(home: List<String>, dock: List<String>) {
            pending = home to dock
            onSaveLayout(home + hiddenOverflow, dock)
        }

        fun startDrag(key: String, from: Offset) {
            onEditModeChange(true)
            drag.home.clear(); drag.home.addAll(homeKeys)
            drag.dock.clear(); drag.dock.addAll(dockKeys)
            drag.topLeft = from
            drag.key = key
        }

        fun dragBy(delta: Offset) {
            val key = drag.key ?: return
            drag.topLeft += delta
            val center = drag.topLeft + Offset(geo.tilePx / 2f, geo.tilePx / 2f)
            if (geo.isOverDock(center)) {
                val cur = drag.dock.indexOf(key)
                if (cur >= 0) {
                    val idx = geo.dockIndexAt(center.x, drag.dock.size)
                    if (idx != cur) { drag.dock.removeAt(cur); drag.dock.add(idx, key) }
                } else if (drag.dock.size < MAX_DOCK) {
                    drag.home.remove(key)
                    drag.dock.add(geo.dockIndexAt(center.x, drag.dock.size + 1).coerceAtMost(drag.dock.size), key)
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            } else {
                val cur = drag.home.indexOf(key)
                val target = geo.gridIndexAt(center)
                if (cur >= 0) {
                    val idx = min(target, drag.home.size - 1)
                    if (idx != cur) { drag.home.removeAt(cur); drag.home.add(idx, key) }
                } else if (drag.home.size < geo.capacity) {
                    drag.dock.remove(key)
                    drag.home.add(min(target, drag.home.size), key)
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            }
        }

        fun endDrag() {
            if (drag.key == null) return
            commit(drag.home.toList(), drag.dock.toList())
            drag.key = null
        }

        fun remove(key: String) = commit(homeKeys - key, dockKeys - key)

        // Background gestures.
        val claim = remember { GestureClaim() }
        val currentEdit by rememberUpdatedState(editMode)
        var menuAt by remember { mutableStateOf<Offset?>(null) }

        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        claim.claimed = false
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        var outcome = 0 // 0 none, 1 tap, 2 up, 3 down
                        val timedOut = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis + 60) {
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                tracker.addPosition(ch.uptimeMillis, ch.position)
                                if (ch.changedToUpIgnoreConsumed()) {
                                    if (!ch.isConsumed) outcome = 1
                                    break
                                }
                                if (ch.isConsumed) break
                                val d = ch.position - down.position
                                if (abs(d.y) > viewConfiguration.touchSlop && abs(d.y) > abs(d.x)) {
                                    outcome = if (d.y < 0) 2 else 3
                                    break
                                }
                                if (abs(d.x) > viewConfiguration.touchSlop) break
                            }
                        } == null
                        if (timedOut) {
                            if (!claim.claimed && !currentEdit) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                menuAt = down.position
                            }
                            return@awaitEachGesture
                        }
                        when (outcome) {
                            1 -> if (currentEdit) onEditModeChange(false)
                            2 -> if (!currentEdit) {
                                // Drawer follows the finger from here on.
                                sheet.stop()
                                var last = down.position.y
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    tracker.addPosition(ch.uptimeMillis, ch.position)
                                    sheet.dragBy(ch.position.y - last)
                                    last = ch.position.y
                                    ch.consume()
                                    if (ch.changedToUpIgnoreConsumed()) break
                                }
                                sheet.settle(tracker.calculateVelocity().y)
                            }
                            3 -> if (!currentEdit) onExpandNotifications()
                        }
                    }
                }
                .graphicsLayer {
                    // Home recedes as the drawer rises. Tiles keep their cached
                    // glass layers, so this is a cheap composite, not a re-render.
                    val p = max(sheet.progress, overlayProgress()).coerceIn(0f, 1f)
                    alpha = (1f - p * 1.5f).coerceIn(0f, 1f)
                    val s = 1f - 0.06f * p
                    scaleX = s
                    scaleY = s
                }
        ) {
            // Dock plate.
            GlassSurface(
                modifier = Modifier
                    .offset { IntOffset(geo.dockRect.left.roundToInt(), geo.dockRect.top.roundToInt()) }
                    .size(with(density) { geo.dockRect.width.toDp() }, with(density) { geo.dockRect.height.toDp() }),
                cornerRadius = 32.dp,
                origin = { geo.dockRect.topLeft },
                tint = GlassTint.Clear,
                lens = Lens.Dock,
            )

            val tileDp = settings.iconSizeDp.dp
            val labelDp = with(density) { geo.cellW.toDp() } - 4.dp
            // One keyed loop for grid and dock, so an icon dragged between them
            // is the same composable (and the same cached glass layer).
            val entries = remember(homeKeys.toList(), dockKeys.toList()) {
                homeKeys.mapIndexed { i, k -> Triple(k, false, i) } + dockKeys.mapIndexed { i, k -> Triple(k, true, i) }
            }
            val dockCount = dockKeys.size
            for ((key, inDock, index) in entries) {
                val app = apps[key] ?: continue
                androidx.compose.runtime.key(key) {
                    val target = if (inDock) geo.dockSlot(index, dockCount) else geo.gridSlot(index)
                    val isDragged = drag.key == key
                    val anim = remember { Animatable(target, Offset.VectorConverter, Offset(0.5f, 0.5f)) }
                    LaunchedEffect(target, isDragged) {
                        if (isDragged) {
                            snapshotFlow { drag.topLeft }.collect { anim.snapTo(it) }
                        } else {
                            anim.animateTo(target, Motion.position)
                        }
                    }
                    AppTile(
                        app = app,
                        style = settings.iconStyle,
                        tileSize = tileDp,
                        labelWidth = labelDp,
                        position = { if (isDragged) drag.topLeft else anim.value },
                        containerScale = if (inDock) geo.dockScale else 1f,
                        showLabel = !inDock && settings.showLabels,
                        editMode = editMode,
                        isDragged = isDragged,
                        claim = claim,
                        onTap = { r -> onLaunch(app, r) },
                        onDragStart = { startDrag(key, anim.value) },
                        onDrag = ::dragBy,
                        onDragEnd = ::endDrag,
                        onRemove = { remove(key) },
                    )
                }
            }

            if (showDefaultBanner && !editMode) {
                GlassSurfaceAuto(
                    modifier = Modifier
                        .padding(top = with(density) { topInset.toDp() } + 12.dp, start = 16.dp, end = 16.dp)
                        .fillMaxWidth(),
                    cornerRadius = 24.dp,
                    tint = GlassTint.Card,
                ) {
                    Row(
                        Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Make Glass your Home app", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text("So the Home button brings you here.", color = Color(0xCCFFFFFF), fontSize = 13.sp)
                        }
                        Spacer(Modifier.width(12.dp))
                        PillButton("Set", onClick = onSetDefault)
                    }
                }
            }

            if (editMode) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = with(density) { topInset.toDp() } + 8.dp, end = 16.dp),
                    contentAlignment = Alignment.TopEnd,
                ) {
                    PillButton("Done", onClick = { onEditModeChange(false) })
                }
            }

            // Long-press menu on empty space.
            val at = menuAt
            Box(Modifier.offset { (at ?: Offset.Zero).let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } }) {
                DropdownMenu(
                    expanded = at != null,
                    onDismissRequest = { menuAt = null },
                    containerColor = MenuColor,
                    shape = MenuShape,
                    offset = DpOffset(0.dp, 0.dp),
                ) {
                    MenuItem("Edit Home Screen", Icons.Filled.Edit) { menuAt = null; onEditModeChange(true) }
                    MenuItem("Wallpaper", Icons.Filled.Home) { menuAt = null; onPickWallpaper() }
                    MenuItem("Settings", Icons.Filled.Settings) { menuAt = null; onOpenSettings() }
                }
            }
        }
    }
}

@Composable
fun MenuItem(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, color = if (enabled) Color.White else Color(0x66FFFFFF), fontSize = 15.sp) },
        leadingIcon = { Icon(icon, null, tint = if (enabled) Color.White else Color(0x66FFFFFF), modifier = Modifier.size(20.dp)) },
        onClick = onClick,
        enabled = enabled,
    )
}

val MenuColor = Color(0xF2202026)
val MenuShape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)
