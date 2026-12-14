package app.glasslauncher.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import app.glasslauncher.data.AppInfo
import app.glasslauncher.data.LauncherSettings
import app.glasslauncher.glass.GlassStyle
import app.glasslauncher.glass.GlassSurface
import app.glasslauncher.glass.GlassSurfaceAuto
import app.glasslauncher.ui.design.GlassCircleButton
import app.glasslauncher.ui.design.Haptics
import app.glasslauncher.ui.design.LocalPalette
import app.glasslauncher.ui.design.Type
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

private sealed interface DrawerEntry {
    val key: String

    data class Header(val letter: Char) : DrawerEntry {
        override val key get() = "header:$letter"
    }

    data class Row(val app: AppInfo) : DrawerEntry {
        override val key get() = app.key
    }
}

@Composable
fun AppDrawer(
    apps: List<AppInfo>,
    sheet: SheetState,
    settings: LauncherSettings,
    screenRadius: Float?,
    menus: MenuController,
    focusSearch: Boolean,
    onSearchFocused: () -> Unit,
    homeKeys: Set<String>,
    dockKeys: Set<String>,
    dockFull: Boolean,
    onLaunch: (AppInfo, Rect) -> Unit,
    onAddHome: (AppInfo) -> Unit,
    onAddDock: (AppInfo) -> Unit,
    onAppInfo: (AppInfo) -> Unit,
    onUninstall: (AppInfo) -> Unit,
    loadShortcuts: suspend (AppInfo) -> List<AppShortcut>,
    onOpenSettings: () -> Unit,
) {
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val heightPx = constraints.maxHeight.toFloat()
        val screenH = maxHeight
        // The sheet's top corners follow the screen's own corners.
        val radius = with(density) { (screenRadius ?: 38.dp.toPx()).toDp() }

        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black.copy(alpha = 0.18f * sheet.progress.coerceIn(0f, 1f))) }
        )

        Box(
            Modifier
                .fillMaxSize()
                .offset { IntOffset(0, ((1f - sheet.progress) * heightPx).roundToInt()) }
                .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false) } }
        ) {
            // Taller than the screen so its bottom corners never show, even on overshoot.
            GlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight(Alignment.Top, unbounded = true)
                    .requiredHeight(screenH + 96.dp),
                cornerRadius = radius,
                origin = { Offset(0f, (1f - sheet.progress) * heightPx) },
                style = GlassStyle.Frosted,
                shadow = 0f,
                sag = { sheet.sag },
            )
            DrawerContent(
                apps, sheet, settings, menus, focusSearch, onSearchFocused, homeKeys, dockKeys, dockFull,
                onLaunch, onAddHome, onAddDock, onAppInfo, onUninstall, loadShortcuts, onOpenSettings,
            )
        }
    }
}

@Composable
private fun DrawerContent(
    apps: List<AppInfo>,
    sheet: SheetState,
    settings: LauncherSettings,
    menus: MenuController,
    focusSearch: Boolean,
    onSearchFocused: () -> Unit,
    homeKeys: Set<String>,
    dockKeys: Set<String>,
    dockFull: Boolean,
    onLaunch: (AppInfo, Rect) -> Unit,
    onAddHome: (AppInfo) -> Unit,
    onAddDock: (AppInfo) -> Unit,
    onAppInfo: (AppInfo) -> Unit,
    onUninstall: (AppInfo) -> Unit,
    loadShortcuts: suspend (AppInfo) -> List<AppShortcut>,
    onOpenSettings: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val pal = LocalPalette.current
    val focus = remember { FocusRequester() }

    LaunchedEffect(focusSearch) {
        if (focusSearch) {
            runCatching { focus.requestFocus() }
            onSearchFocused()
        }
    }

    val entries by remember(apps) {
        derivedStateOf {
            val q = query.trim()
            if (q.isEmpty()) {
                buildList<DrawerEntry> {
                    var last: Char? = null
                    for (a in apps) {
                        if (a.section != last) {
                            add(DrawerEntry.Header(a.section))
                            last = a.section
                        }
                        add(DrawerEntry.Row(a))
                    }
                }
            } else {
                apps.filter { it.label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true) }
                    .sortedBy { if (it.label.startsWith(q, ignoreCase = true)) 0 else 1 }
                    .map { DrawerEntry.Row(it) }
            }
        }
    }
    val sectionIndex by remember {
        derivedStateOf {
            entries.withIndex()
                .mapNotNull { (i, e) -> (e as? DrawerEntry.Header)?.let { it.letter to i } }
        }
    }

    // Drag the sheet with the list: pulling down at the top closes it, and
    // pushing up while it is partly open opens it before the list scrolls.
    val connection = remember(sheet) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y < 0f && sheet.progress < 1f) {
                    sheet.dragBy(available.y)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f) {
                    sheet.dragBy(available.y)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (sheet.progress < 1f) {
                    sheet.settle(available.y)
                    return available
                }
                return Velocity.Zero
            }
        }
    }

    val dragHeader = Modifier.draggable(
        state = rememberDraggableState { dy -> sheet.dragBy(dy) },
        orientation = Orientation.Vertical,
        onDragStarted = { sheet.stop() },
        onDragStopped = { v -> sheet.settle(v) },
    )

    fun showMenu(app: AppInfo, bounds: Rect) {
        scope.launch {
            val shortcuts = withTimeoutOrNull(250) { loadShortcuts(app) }.orEmpty()
            val r = android.graphics.Rect(
                bounds.left.roundToInt(), bounds.top.roundToInt(), bounds.right.roundToInt(), bounds.bottom.roundToInt(),
            )
            val onHome = app.key in homeKeys || app.key in dockKeys
            val entries = buildList {
                shortcuts.forEach { s -> add(MenuEntry(s.label, image = s.icon) { s.start(r) }) }
                var first = shortcuts.isNotEmpty()
                if (!onHome) {
                    add(MenuEntry("Add to Home Screen", Icons.Filled.Add, groupStart = first) { onAddHome(app) })
                    first = false
                }
                if (app.key !in dockKeys && !dockFull) {
                    add(MenuEntry("Add to Dock", Icons.Filled.Add, groupStart = first) { onAddDock(app) })
                    first = false
                }
                add(MenuEntry("App Info", Icons.Filled.Info, groupStart = first) { onAppInfo(app) })
                if (!app.isSystem) add(MenuEntry("Delete App", Icons.Filled.Delete, destructive = true) { onUninstall(app) })
            }
            menus.show(MenuRequest(app.key, bounds, entries, scrim = true))
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .nestedScroll(connection)
    ) {
        Column(dragHeader.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(36.dp, 5.dp).drawBehind {
                        drawRoundRect(pal.tertiary, cornerRadius = CornerRadius(size.height / 2f))
                    }
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SearchCapsuleField(
                    value = query,
                    onValueChange = { query = it },
                    onGo = {
                        (entries.firstOrNull { it is DrawerEntry.Row } as? DrawerEntry.Row)?.let { onLaunch(it.app, Rect.Zero) }
                    },
                    focus = focus,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                GlassCircleButton(
                    Icons.Filled.Settings, "Settings", onOpenSettings,
                    style = GlassStyle.Lite, parent = GlassStyle.Frosted,
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        var listRoot by remember { mutableStateOf(Offset.Zero) }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .onGloballyPositioned { listRoot = it.positionInRoot() }
        ) {
            val bottom = WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues()
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 4.dp, bottom = bottom.calculateBottomPadding() + 24.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(entries, key = { it.key }, contentType = { if (it is DrawerEntry.Header) 0 else 1 }) { e ->
                    when (e) {
                        is DrawerEntry.Header -> Text(
                            text = e.letter.toString(),
                            style = Type.footnote.copy(fontWeight = FontWeight.SemiBold),
                            color = pal.secondary,
                            modifier = Modifier.padding(start = 24.dp, top = 14.dp, bottom = 4.dp),
                        )
                        is DrawerEntry.Row -> DrawerRow(
                            app = e.app,
                            settings = settings,
                            onLaunch = onLaunch,
                            onLongPress = ::showMenu,
                        )
                    }
                }
            }

            Scrubber(
                sections = sectionIndex,
                listRoot = { listRoot },
                onJump = { index -> scope.launch { listState.scrollToItem(index) } },
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}

/** Glass A-Z index. A glass lens bubble follows the finger with the letter, iOS-style. */
@Composable
private fun Scrubber(
    sections: List<Pair<Char, Int>>,
    listRoot: () -> Offset,
    onJump: (Int) -> Unit,
    modifier: Modifier,
) {
    if (sections.size <= 1) return
    val pal = LocalPalette.current
    val view = LocalView.current
    val density = LocalDensity.current
    var active by remember { mutableStateOf<Char?>(null) }
    var fingerY by remember { mutableFloatStateOf(0f) }
    var columnTop by remember { mutableFloatStateOf(0f) }
    val bubble by animateFloatAsState(if (active != null) 1f else 0f, Motion.island, label = "bubble")

    Box(modifier.fillMaxHeight()) {
        if (bubble > 0.01f) {
            val size = 64.dp
            val sizePx = with(density) { size.toPx() }
            val y = (columnTop + fingerY - sizePx / 2f)
            val x = with(density) { -84.dp.toPx() }
            GlassSurface(
                modifier = Modifier
                    .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                    .size(size)
                    .graphicsLayer {
                        scaleX = bubble
                        scaleY = bubble
                        alpha = bubble.coerceIn(0f, 1f)
                    },
                cornerRadius = size / 2,
                origin = {
                    // Root position of the bubble: list box + the scrubber's right edge offset.
                    val r = listRoot()
                    Offset(r.x + view.width - with(density) { 30.dp.toPx() } + x, r.y + y)
                },
                style = GlassStyle.Regular,
                shadow = 0.8f,
            ) {
                Text(
                    (active ?: ' ').toString(),
                    style = Type.title1,
                    color = pal.label,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }

        GlassSurfaceAuto(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 6.dp)
                .width(24.dp)
                .onGloballyPositioned { columnTop = it.positionInRoot().y - listRoot().y }
                .pointerInput(sections) {
                    fun jump(y: Float) {
                        fingerY = y.coerceIn(0f, size.height.toFloat())
                        val i = (y / size.height * sections.size).toInt().coerceIn(0, sections.size - 1)
                        val (letter, index) = sections[i]
                        if (letter != active) {
                            active = letter
                            Haptics.tick(view)
                            onJump(index)
                        }
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        jump(down.position.y)
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) break
                            ch.consume()
                            jump(ch.position.y)
                        }
                        active = null
                    }
                },
            cornerRadius = 12.dp,
            style = GlassStyle.Lite,
            parent = GlassStyle.Frosted,
            shadow = 0f,
        ) {
            Column(
                Modifier.padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                for ((letter, _) in sections) {
                    Text(
                        letter.toString(),
                        style = Type.caption2.copy(fontWeight = FontWeight.SemiBold),
                        color = if (letter == active) pal.blue else pal.secondary,
                        modifier = Modifier.padding(vertical = 0.5.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerRow(
    app: AppInfo,
    settings: LauncherSettings,
    onLaunch: (AppInfo, Rect) -> Unit,
    onLongPress: (AppInfo, Rect) -> Unit,
) {
    val view = LocalView.current
    val pal = LocalPalette.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.97f else 1f, if (pressed) Motion.press else Motion.release, label = "row",
    )
    val iconCoords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    fun bounds() = iconCoords[0]?.takeIf { it.isAttached }?.boundsInRoot() ?: Rect.Zero

    Row(
        Modifier
            .fillMaxWidth()
            .height(62.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = { onLaunch(app, bounds()) },
                onLongClick = {
                    Haptics.longPress(view)
                    onLongPress(app, bounds())
                },
            )
            .padding(start = 20.dp, end = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassAppIcon(
            app = app,
            style = settings.iconStyle,
            tint = settings.iconTint,
            size = 46.dp,
            modifier = Modifier.onPlaced { iconCoords[0] = it },
        )
        Spacer(Modifier.width(16.dp))
        Text(
            app.label,
            style = Type.body,
            color = pal.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Glass search capsule (Lite glass on the frosted sheet). */
@Composable
private fun SearchCapsuleField(
    value: String,
    onValueChange: (String) -> Unit,
    onGo: () -> Unit,
    focus: FocusRequester,
    modifier: Modifier,
) {
    val pal = LocalPalette.current
    GlassSurfaceAuto(
        modifier = modifier.height(44.dp),
        cornerRadius = 22.dp,
        style = GlassStyle.Lite,
        parent = GlassStyle.Frosted,
        shadow = 0f,
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Search, null, tint = pal.secondary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text("Search", style = Type.body, color = pal.secondary)
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = Type.body.copy(color = pal.label),
                    cursorBrush = SolidColor(pal.blue),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onGo() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            if (value.isNotEmpty()) {
                Icon(
                    Icons.Filled.Clear, "Clear", tint = pal.secondary,
                    modifier = Modifier
                        .size(20.dp)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown().consume()
                                if (waitForUpOrCancellation() != null) onValueChange("")
                            }
                        },
                )
            }
        }
    }
}
