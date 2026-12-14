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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.glasslauncher.data.AppInfo
import app.glasslauncher.data.HomeLayout
import app.glasslauncher.data.LauncherSettings
import app.glasslauncher.data.MAX_DOCK
import app.glasslauncher.glass.GlassStyle
import app.glasslauncher.glass.GlassSurface
import app.glasslauncher.glass.GlassSurfaceAuto
import app.glasslauncher.ui.design.GlassButton
import app.glasslauncher.ui.design.GlassCircleButton
import app.glasslauncher.ui.design.Haptics
import app.glasslauncher.ui.design.LocalPalette
import app.glasslauncher.ui.design.PressGlass
import app.glasslauncher.ui.design.Type
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
    val dockRadiusPx: Float,
    val dockSpacing: Float,
    val searchRect: Rect,
) {
    val capacity get() = columns * rows

    fun gridSlot(i: Int): Offset {
        val col = i % columns
        val row = i / columns
        return Offset(
            gridLeft + col * cellW + (cellW - tilePx) / 2f,
            gridTop + row * cellH + (cellH - tilePx - labelPx) / 2f,
        )
    }

    private fun dockStart(count: Int) = dockRect.center.x - dockSpacing * count / 2f

    fun dockSlot(i: Int, count: Int): Offset {
        val cx = dockStart(count) + dockSpacing * (i + 0.5f)
        return Offset(cx - tilePx / 2f, dockRect.center.y - tilePx / 2f)
    }

    fun gridIndexAt(p: Offset): Int {
        val col = floor((p.x - gridLeft) / cellW).toInt().coerceIn(0, columns - 1)
        val row = floor((p.y - gridTop) / cellH).toInt().coerceIn(0, rows - 1)
        return row * columns + col
    }

    fun dockIndexAt(x: Float, count: Int): Int =
        floor((x - dockStart(count)) / dockSpacing).toInt().coerceIn(0, max(0, count - 1))

    fun isOverDock(p: Offset) = p.y > dockRect.top - tilePx * 0.25f

    companion object {
        fun compute(
            width: Float, height: Float, topInset: Float, bottomInset: Float,
            settings: LauncherSettings, banner: Boolean, screenRadius: Float?, density: Density,
        ): HomeGeometry = with(density) {
            val tile = settings.iconSizeDp.dp.toPx()
            val gridLeft = 8.dp.toPx()
            val inset = 12.dp.toPx()
            // With three-button navigation the dock sits above the buttons;
            // with gestures it hugs the screen corners like iOS.
            val buttonNav = bottomInset > 32.dp.toPx()
            val pad = max(14.dp.toPx(), tile * 0.27f)
            val dockH = tile + 2f * pad
            val dockBottom = if (buttonNav) height - bottomInset - 8.dp.toPx() else height - inset
            val dock = Rect(inset, dockBottom - dockH, width - inset, dockBottom)
            // Concentric with the icons inside it and, when it hugs the corners,
            // with the screen's own corners.
            val iconConcentric = tile * 0.2237f + pad
            val screenConcentric = if (!buttonNav && screenRadius != null) screenRadius - inset else 0f
            val dockRadius = min(dockH / 2f, max(iconConcentric, screenConcentric))
            val searchH = 34.dp.toPx()
            val searchW = 104.dp.toPx()
            val search = Rect(
                width / 2f - searchW / 2f, dock.top - 14.dp.toPx() - searchH,
                width / 2f + searchW / 2f, dock.top - 14.dp.toPx(),
            )
            val gridTop = topInset + 18.dp.toPx() + if (banner) 92.dp.toPx() else 0f
            val gridBottom = search.top - 10.dp.toPx()
            val label = if (settings.showLabels) 20.dp.toPx() else 0f
            val minCell = tile + label + 18.dp.toPx()
            val avail = max(minCell, gridBottom - gridTop)
            val rows = max(1, floor(avail / minCell).toInt())
            val cellH = min(avail / rows, minCell * 1.5f)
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
                dockRadiusPx = dockRadius,
                // Four dock icons line up with a four-column grid, like iOS.
                dockSpacing = min((width - 2 * gridLeft) / 4f, (dock.width - pad) / MAX_DOCK),
                searchRect = search,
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
    menus: MenuController,
    overlayProgress: () -> Float,
    editMode: Boolean,
    onEditModeChange: (Boolean) -> Unit,
    showDefaultBanner: Boolean,
    screenRadius: Float?,
    onSetDefault: () -> Unit,
    onLaunch: (AppInfo, Rect) -> Unit,
    onSaveLayout: (List<String>, List<String>) -> Unit,
    onOpenSettings: () -> Unit,
    onPickWallpaper: () -> Unit,
    onSwipeDown: () -> Unit,
    onOpenSearch: () -> Unit,
    onAppInfo: (AppInfo) -> Unit,
    onUninstall: (AppInfo) -> Unit,
    loadShortcuts: suspend (AppInfo) -> List<AppShortcut>,
    onCapacity: (Int) -> Unit,
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val insets = WindowInsets.systemBars
    val topInset = insets.getTop(density).toFloat()
    val bottomInset = insets.getBottom(density).toFloat()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val geo = remember(w, h, topInset, bottomInset, settings, showDefaultBanner, screenRadius, density) {
            HomeGeometry.compute(w, h, topInset, bottomInset, settings, showDefaultBanner, screenRadius, density)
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
            menus.dismissNow()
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
                    Haptics.tick(view)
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
                    Haptics.tick(view)
                }
            }
        }

        fun endDrag() {
            if (drag.key == null) return
            commit(drag.home.toList(), drag.dock.toList())
            drag.key = null
        }

        fun remove(key: String) = commit(homeKeys - key, dockKeys - key)

        fun showMenu(app: AppInfo, bounds: Rect) {
            scope.launch {
                val shortcuts = withTimeoutOrNull(250) { loadShortcuts(app) }.orEmpty()
                if (drag.key != null) return@launch
                val r = android.graphics.Rect(
                    bounds.left.roundToInt(), bounds.top.roundToInt(), bounds.right.roundToInt(), bounds.bottom.roundToInt(),
                )
                val entries = buildList {
                    shortcuts.forEach { s -> add(MenuEntry(s.label, image = s.icon) { s.start(r) }) }
                    add(MenuEntry("Edit Home Screen", Icons.Filled.Edit, groupStart = shortcuts.isNotEmpty()) { onEditModeChange(true) })
                    add(MenuEntry("App Info", Icons.Filled.Info) { onAppInfo(app) })
                    add(MenuEntry("Remove from Home", Icons.Filled.Delete, destructive = true) { remove(app.key) })
                    if (!app.isSystem) add(MenuEntry("Delete App", Icons.Filled.Delete, destructive = true) { onUninstall(app) })
                }
                menus.show(MenuRequest(app.key, bounds, entries, scrim = false))
            }
        }

        // Background gestures.
        val claim = remember { GestureClaim() }
        val currentEdit by rememberUpdatedState(editMode)
        val currentSwipeDown by rememberUpdatedState(onSwipeDown)
        val menuKey = menus.openKey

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
                            // iOS: long-press on empty space starts editing.
                            if (!claim.claimed && !currentEdit) {
                                Haptics.longPress(view)
                                onEditModeChange(true)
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
                            3 -> if (!currentEdit) currentSwipeDown()
                        }
                    }
                }
                .drawBehind {
                    // The menu dims the wallpaper; the lifted icon stays bright.
                    val m = if (menuKey != null) menus.progress.value.coerceIn(0f, 1f) else 0f
                    if (m > 0f) drawRect(Color.Black.copy(alpha = 0.3f * m))
                }
                .graphicsLayer {
                    // Home recedes as the drawer rises. Glass layers are cached,
                    // so this is a cheap composite, not a re-render.
                    val p = max(sheet.progress, overlayProgress()).coerceIn(0f, 1f)
                    alpha = (1f - p * 1.5f).coerceIn(0f, 1f)
                    val s = 1f - 0.06f * p
                    scaleX = s
                    scaleY = s
                }
        ) {
            // The dock: one glass platter, icons inside it are part of it.
            GlassSurface(
                modifier = Modifier
                    .offset { IntOffset(geo.dockRect.left.roundToInt(), geo.dockRect.top.roundToInt()) }
                    .size(with(density) { geo.dockRect.width.toDp() }, with(density) { geo.dockRect.height.toDp() })
                    .graphicsLayer { alpha = 1f - 0.5f * dimFor(menuKey, null, menus) },
                cornerRadius = with(density) { geo.dockRadiusPx.toDp() },
                origin = { geo.dockRect.topLeft },
                style = GlassStyle.Regular,
                shadow = 1f,
            )

            // Search capsule above the dock.
            SearchCapsule(
                geo = geo,
                dim = { dimFor(menuKey, null, menus) },
                onClick = onOpenSearch,
            )

            val tileDp = settings.iconSizeDp.dp
            val labelDp = with(density) { geo.cellW.toDp() } - 4.dp
            // One keyed loop for grid and dock, so an icon dragged between them
            // is the same composable (and the same cached glass layer).
            val entries = remember(homeKeys.toList(), dockKeys.toList()) {
                homeKeys.mapIndexed { i, k -> Triple(k, false, i) } + dockKeys.mapIndexed { i, k -> Triple(k, true, i) }
            }
            val dockCount = dockKeys.size
            for ((k, inDock, index) in entries) {
                val app = apps[k] ?: continue
                key(k) {
                    val target = if (inDock) geo.dockSlot(index, dockCount) else geo.gridSlot(index)
                    val isDragged = drag.key == k
                    val anim = remember { Animatable(target, Offset.VectorConverter, Offset(0.5f, 0.5f)) }
                    LaunchedEffect(target, isDragged) {
                        if (isDragged) {
                            snapshotFlow { drag.topLeft }.collect { anim.snapTo(it) }
                        } else {
                            anim.animateTo(target, Motion.position)
                        }
                    }
                    val lifted = menuKey == k
                    Box(Modifier.graphicsLayer { alpha = 1f - 0.6f * dimFor(menuKey, k, menus) }) {
                        AppTile(
                            app = app,
                            style = settings.iconStyle,
                            tint = settings.iconTint,
                            tileSize = tileDp,
                            labelWidth = labelDp,
                            position = { if (isDragged) drag.topLeft else anim.value },
                            containerScale = 1f,
                            showLabel = !inDock && settings.showLabels,
                            onPlatter = inDock,
                            editMode = editMode,
                            isDragged = isDragged,
                            lifted = lifted,
                            claim = claim,
                            onTap = { r -> onLaunch(app, r) },
                            onLongPress = { r -> showMenu(app, r) },
                            onDragStart = { startDrag(k, anim.value) },
                            onDrag = ::dragBy,
                            onDragEnd = ::endDrag,
                            onRemove = { remove(k) },
                        )
                    }
                }
            }

            if (showDefaultBanner && !editMode) {
                DefaultBanner(topInset, onSetDefault)
            }

            if (editMode) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = with(density) { topInset.toDp() } + 8.dp, start = 16.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassCircleButton(Icons.Filled.Settings, "Settings", onOpenSettings, size = 40.dp)
                    Spacer(Modifier.width(8.dp))
                    GlassButton("Wallpaper", onClick = onPickWallpaper)
                    Spacer(Modifier.weight(1f))
                    GlassButton("Done", onClick = { onEditModeChange(false) }, prominent = true)
                }
            }
        }
    }
}

/** How much a home element dims while a context menu is up (0 for the lifted icon). */
private fun dimFor(menuKey: String?, self: String?, menus: MenuController): Float =
    if (menuKey == null || menuKey == self) 0f else menus.progress.value.coerceIn(0f, 1f)

@Composable
private fun SearchCapsule(geo: HomeGeometry, dim: () -> Float, onClick: () -> Unit) {
    val density = LocalDensity.current
    val pal = LocalPalette.current
    val r = geo.searchRect
    Box(
        Modifier
            .offset { IntOffset(r.left.roundToInt(), r.top.roundToInt()) }
            .size(with(density) { r.width.toDp() }, with(density) { r.height.toDp() })
            .graphicsLayer { alpha = 1f - 0.5f * dim() }
    ) {
        PressGlass(
            onClick = onClick,
            modifier = Modifier.fillMaxSize(),
            radius = with(density) { (r.height / 2f).toDp() },
            style = GlassStyle.Regular,
            parent = GlassStyle.Regular,
            fill = null,
        ) {
            Row(
                Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Filled.Search, null, tint = pal.label, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text("Search", style = Type.subhead, color = pal.label)
            }
        }
    }
}

@Composable
private fun DefaultBanner(topInset: Float, onSetDefault: () -> Unit) {
    val density = LocalDensity.current
    val pal = LocalPalette.current
    GlassSurfaceAuto(
        modifier = Modifier
            .padding(top = with(density) { topInset.toDp() } + 12.dp, start = 16.dp, end = 16.dp)
            .fillMaxWidth(),
        cornerRadius = 26.dp,
        extraTint = 0.12f,
    ) {
        Row(
            Modifier.padding(start = 18.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Make Glass your Home app", style = Type.headline, color = pal.label)
                Text("So the Home button brings you here.", style = Type.subhead, color = pal.secondary)
            }
            Spacer(Modifier.width(12.dp))
            GlassButton("Set", onClick = onSetDefault, prominent = true)
        }
    }
}
