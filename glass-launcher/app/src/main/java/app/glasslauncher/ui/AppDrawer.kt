package app.glasslauncher.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.glasslauncher.data.AppInfo
import app.glasslauncher.data.IconStyle
import app.glasslauncher.glass.GlassSurface
import app.glasslauncher.glass.GlassTint
import app.glasslauncher.glass.Lens
import kotlinx.coroutines.launch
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
    iconStyle: IconStyle,
    homeKeys: Set<String>,
    dockKeys: Set<String>,
    dockFull: Boolean,
    onLaunch: (AppInfo, Rect) -> Unit,
    onAddHome: (AppInfo) -> Unit,
    onAddDock: (AppInfo) -> Unit,
    onAppInfo: (AppInfo) -> Unit,
    onUninstall: (AppInfo) -> Unit,
    onOpenSettings: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val heightPx = constraints.maxHeight.toFloat()
        val screenH = maxHeight

        // Dim the wallpaper behind the sheet.
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black.copy(alpha = 0.28f * sheet.progress.coerceIn(0f, 1f))) }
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
                cornerRadius = 38.dp,
                origin = { Offset(0f, (1f - sheet.progress) * heightPx) },
                tint = GlassTint.Dark,
                lens = Lens.Sheet,
                sag = { sheet.sag },
            )
            DrawerContent(
                apps, sheet, iconStyle, homeKeys, dockKeys, dockFull,
                onLaunch, onAddHome, onAddDock, onAppInfo, onUninstall, onOpenSettings,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerContent(
    apps: List<AppInfo>,
    sheet: SheetState,
    iconStyle: IconStyle,
    homeKeys: Set<String>,
    dockKeys: Set<String>,
    dockFull: Boolean,
    onLaunch: (AppInfo, Rect) -> Unit,
    onAddHome: (AppInfo) -> Unit,
    onAddDock: (AppInfo) -> Unit,
    onAppInfo: (AppInfo) -> Unit,
    onUninstall: (AppInfo) -> Unit,
    onOpenSettings: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current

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

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .nestedScroll(connection)
    ) {
        Column(dragHeader.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 12.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(40.dp, 5.dp).background(Color(0x66FFFFFF), CircleShape))
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SearchField(
                    value = query,
                    onValueChange = { query = it },
                    onGo = {
                        (entries.firstOrNull { it is DrawerEntry.Row } as? DrawerEntry.Row)?.let { onLaunch(it.app, Rect.Zero) }
                    },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color(0x1FFFFFFF))
                        .border(1.dp, Color(0x29FFFFFF), CircleShape)
                        .clickable(onClick = onOpenSettings),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Settings, "Settings", tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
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
                            color = Color(0x99FFFFFF),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 24.dp, top = 14.dp, bottom = 4.dp),
                        )
                        is DrawerEntry.Row -> DrawerRow(
                            app = e.app,
                            style = iconStyle,
                            onHome = e.app.key in homeKeys,
                            inDock = e.app.key in dockKeys,
                            dockFull = dockFull,
                            onLaunch = onLaunch,
                            onAddHome = onAddHome,
                            onAddDock = onAddDock,
                            onAppInfo = onAppInfo,
                            onUninstall = onUninstall,
                        )
                    }
                }
            }

            // A-Z scrubber.
            val sections = sectionIndex
            if (sections.size > 1) {
                var lastLetter by remember { mutableStateOf<Char?>(null) }
                Column(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 4.dp)
                        .width(24.dp)
                        .pointerInput(sections) {
                            fun jump(y: Float) {
                                val i = (y / size.height * sections.size).toInt().coerceIn(0, sections.size - 1)
                                val (letter, index) = sections[i]
                                if (letter != lastLetter) {
                                    lastLetter = letter
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    scope.launch { listState.scrollToItem(index) }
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
                                lastLetter = null
                            }
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    for ((letter, _) in sections) {
                        Text(
                            letter.toString(),
                            color = Color(0xCCFFFFFF),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(vertical = 1.dp),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerRow(
    app: AppInfo,
    style: IconStyle,
    onHome: Boolean,
    inDock: Boolean,
    dockFull: Boolean,
    onLaunch: (AppInfo, Rect) -> Unit,
    onAddHome: (AppInfo) -> Unit,
    onAddDock: (AppInfo) -> Unit,
    onAppInfo: (AppInfo) -> Unit,
    onUninstall: (AppInfo) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.96f else 1f, if (pressed) Motion.press else Motion.release, label = "row",
    )
    val iconCoords = remember { arrayOfNulls<LayoutCoordinates>(1) }

    Box {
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
                    onClick = {
                        val r = iconCoords[0]?.takeIf { it.isAttached }?.boundsInRoot() ?: Rect.Zero
                        onLaunch(app, r)
                    },
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menu = true
                    },
                )
                .padding(start = 20.dp, end = 32.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIconImage(app, style, 46.dp, Modifier.onPlaced { iconCoords[0] = it })
            Spacer(Modifier.width(16.dp))
            Text(
                app.label,
                color = Color.White,
                fontSize = 17.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DropdownMenu(
            expanded = menu,
            onDismissRequest = { menu = false },
            containerColor = MenuColor,
            shape = MenuShape,
        ) {
            MenuItem(if (onHome) "On Home Screen" else "Add to Home Screen", Icons.Filled.Add, enabled = !onHome && !inDock) {
                menu = false; onAddHome(app)
            }
            MenuItem(if (inDock) "In Dock" else "Add to Dock", Icons.Filled.Add, enabled = !inDock && !dockFull) {
                menu = false; onAddDock(app)
            }
            MenuItem("App info", Icons.Filled.Info) { menu = false; onAppInfo(app) }
            if (!app.isSystem) {
                MenuItem("Uninstall", Icons.Filled.Delete) { menu = false; onUninstall(app) }
            }
        }
    }
}

@Composable
private fun SearchField(value: String, onValueChange: (String) -> Unit, onGo: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier
            .height(44.dp)
            .clip(shape)
            .background(Color(0x1FFFFFFF))
            .border(1.dp, Color(0x29FFFFFF), shape)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Search, null, tint = Color(0xB3FFFFFF), modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text("Search apps", color = Color(0x80FFFFFF), fontSize = 16.sp)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                cursorBrush = SolidColor(Color.White),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onGo() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                Icons.Filled.Clear, "Clear", tint = Color(0xB3FFFFFF),
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .clickable { onValueChange("") },
            )
        }
    }
}
