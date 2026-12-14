package app.glasslauncher.ui

import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.glasslauncher.BuildConfig
import app.glasslauncher.data.AppInfo
import app.glasslauncher.data.Appearance
import app.glasslauncher.data.Follow
import app.glasslauncher.data.IconStyle
import app.glasslauncher.data.LauncherSettings
import app.glasslauncher.data.MAX_ICON_DP
import app.glasslauncher.data.MIN_ICON_DP
import app.glasslauncher.data.SwipeDownAction
import app.glasslauncher.glass.BlurPyramid
import app.glasslauncher.glass.ContinuousShape
import app.glasslauncher.glass.GlassEnv
import app.glasslauncher.glass.GlassMode
import app.glasslauncher.glass.GlassShaders
import app.glasslauncher.glass.GlassStyle
import app.glasslauncher.glass.GlassSurface
import app.glasslauncher.glass.GlassSurfaceAuto
import app.glasslauncher.glass.GlassTokens
import app.glasslauncher.glass.LocalGlass
import app.glasslauncher.ui.design.GlassButton
import app.glasslauncher.ui.design.GlassCircleButton
import app.glasslauncher.ui.design.GlassSegmented
import app.glasslauncher.ui.design.GlassSlider
import app.glasslauncher.ui.design.GlassToggle
import app.glasslauncher.ui.design.GroupContent
import app.glasslauncher.ui.design.GroupRow
import app.glasslauncher.ui.design.GroupSection
import app.glasslauncher.ui.design.LocalPalette
import app.glasslauncher.ui.design.SmallLabel
import app.glasslauncher.ui.design.Type
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class SubPage { Diagnostics, Lab }

/**
 * Settings as an iOS sheet: frosted glass, inset groups, large title that
 * collapses into an inline title, glass Done button, swipe down to close.
 */
@Composable
fun SettingsScreen(
    progress: () -> Float,
    settings: LauncherSettings,
    wallpaper: ImageBitmap?,
    pyramid: BlurPyramid?,
    wallpaperBusy: Boolean,
    powerSave: Boolean,
    glassMode: GlassMode,
    tokens: GlassTokens,
    systemA11y: Pair<Boolean, Boolean>,
    screenRadius: Float?,
    isDefaultHome: Boolean,
    sampleApp: AppInfo?,
    onChange: ((LauncherSettings) -> LauncherSettings) -> Unit,
    onPickWallpaper: () -> Unit,
    onResetWallpaper: () -> Unit,
    onEditHome: () -> Unit,
    onSetDefault: () -> Unit,
    onClose: () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val topGap = with(density) { WindowInsets.statusBars.getTop(this).toDp() } + 10.dp
    val radius = with(density) { (screenRadius ?: 38.dp.toPx()).toDp() }
    val drag = remember { Animatable(0f) }
    var sub by remember { mutableStateOf<SubPage?>(null) }
    val subAnim = remember { Animatable(0f) }

    fun openSub(p: SubPage) {
        sub = p
        scope.launch { subAnim.animateTo(1f, Motion.standard) }
    }
    fun closeSub() {
        scope.launch {
            subAnim.animateTo(0f, Motion.standard)
            sub = null
        }
    }
    BackHandler(enabled = sub != null) { closeSub() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val h = constraints.maxHeight.toFloat()
        val w = constraints.maxWidth.toFloat()
        val screenH = maxHeight
        val topGapPx = with(density) { topGap.toPx() }
        fun sheetY() = topGapPx + (1f - progress()) * h + drag.value

        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black.copy(alpha = 0.4f * progress().coerceIn(0f, 1f))) }
        )
        Box(
            Modifier
                .fillMaxSize()
                .offset { IntOffset(0, sheetY().roundToInt()) }
                .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false) } }
        ) {
            GlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight(Alignment.Top, unbounded = true)
                    .requiredHeight(screenH + 96.dp),
                cornerRadius = radius,
                origin = { Offset(0f, sheetY()) },
                style = GlassStyle.Frosted,
                extraTint = 0.06f,
                shadow = 0f,
            )

            val dismissDrag = Modifier.pointerInput(Unit) {
                detectVerticalDragGestures(
                    onVerticalDrag = { ch, dy ->
                        ch.consume()
                        scope.launch { drag.snapTo((drag.value + dy).coerceAtLeast(0f)) }
                    },
                    onDragEnd = {
                        if (drag.value > 110.dp.toPx()) onClose() else scope.launch { drag.animateTo(0f, Motion.standard) }
                    },
                    onDragCancel = { scope.launch { drag.animateTo(0f, Motion.standard) } },
                )
            }

            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = subAnim.value
                        translationX = -0.28f * w * p
                        // Pages share the sheet's glass, so the one underneath fades out.
                        alpha = 1f - p
                    }
            ) {
                SettingsPage("Settings", back = null, onDone = onClose, headerModifier = dismissDrag) {
                    MainSettings(
                        settings, wallpaper, pyramid, wallpaperBusy, glassMode, powerSave, tokens, systemA11y,
                        isDefaultHome, sampleApp, onChange, onPickWallpaper, onResetWallpaper, onEditHome,
                        onSetDefault, onOpen = ::openSub,
                    )
                }
            }
            val page = sub
            if (page != null) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { translationX = (1f - subAnim.value) * w }
                ) {
                    when (page) {
                        SubPage.Diagnostics -> SettingsPage("Diagnostics", back = ::closeSub, onDone = onClose, headerModifier = dismissDrag) {
                            DiagnosticsContent(settings, pyramid, powerSave, glassMode, tokens, onChange)
                        }
                        SubPage.Lab -> SettingsPage("Glass Lab", back = ::closeSub, onDone = onClose, headerModifier = dismissDrag) {
                            GlassLabContent(settings, tokens, onChange)
                        }
                    }
                }
            }
        }
    }
}

/** Page chrome: inline title + glass buttons over a soft scroll-edge fade, large title in the content. */
@Composable
private fun SettingsPage(
    title: String,
    back: (() -> Unit)?,
    onDone: () -> Unit,
    headerModifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val pal = LocalPalette.current
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    val start = with(density) { 30.dp.toPx() }
    val span = with(density) { 18.dp.toPx() }
    val collapse by remember { derivedStateOf { ((scroll.value - start) / span).coerceIn(0f, 1f) } }
    val header = 58.dp

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    // iOS scroll-edge effect: content dissolves under the header.
                    val k = (scroll.value / 24.dp.toPx()).coerceIn(0f, 1f)
                    if (k > 0f) {
                        val end = header.toPx() + 22.dp.toPx()
                        drawRect(
                            brush = Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 1f - k),
                                (header.toPx() * 0.7f / end) to Color.Black.copy(alpha = 1f - k),
                                1f to Color.Black,
                                startY = 0f,
                                endY = end,
                            ),
                            size = size.copy(height = end),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                }
                .verticalScroll(scroll)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(header))
            Text(
                title, style = Type.largeTitle, color = pal.label,
                modifier = Modifier
                    .padding(start = 4.dp, bottom = 14.dp)
                    .graphicsLayer { alpha = 1f - collapse },
            )
            content()
            Spacer(Modifier.height(32.dp))
        }

        Row(
            headerModifier
                .fillMaxWidth()
                .height(header)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(44.dp)) {
                if (back != null) {
                    GlassCircleButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Back", back)
                }
            }
            Text(
                title, style = Type.headline, color = pal.label,
                modifier = Modifier.weight(1f).graphicsLayer { alpha = collapse },
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            GlassCircleButton(Icons.Filled.Check, "Done", onDone, fill = pal.blue)
        }
        // Grabber.
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = 6.dp)
                .size(36.dp, 5.dp)
                .drawBehind {
                    drawRoundRect(pal.tertiary, cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2f))
                }
        )
    }
}

@Composable
private fun MainSettings(
    settings: LauncherSettings,
    wallpaper: ImageBitmap?,
    pyramid: BlurPyramid?,
    wallpaperBusy: Boolean,
    glassMode: GlassMode,
    powerSave: Boolean,
    tokens: GlassTokens,
    systemA11y: Pair<Boolean, Boolean>,
    isDefaultHome: Boolean,
    sampleApp: AppInfo?,
    onChange: ((LauncherSettings) -> LauncherSettings) -> Unit,
    onPickWallpaper: () -> Unit,
    onResetWallpaper: () -> Unit,
    onEditHome: () -> Unit,
    onSetDefault: () -> Unit,
    onOpen: (SubPage) -> Unit,
) {
    val pal = LocalPalette.current

    // ---- Glass ----
    var look by remember(settings.glassLook) { mutableFloatStateOf(settings.glassLook) }
    GroupSection(
        "Glass",
        footer = "Clear shows more of your wallpaper through the glass. Tinted is calmer and easier to read.",
    ) {
        GroupContent {
            GlassPreview(look, tokens, sampleApp, settings)
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Clear", style = Type.subhead, color = pal.secondary)
                GlassSlider(
                    value = look,
                    onValueChange = { look = it },
                    onFinished = { onChange { s -> s.copy(glassLook = look) } },
                    modifier = Modifier.weight(1f),
                )
                Text("Tinted", style = Type.subhead, color = pal.secondary)
            }
        }
        GroupContent {
            SmallLabel("Appearance", Modifier.padding(bottom = 8.dp))
            GlassSegmented(
                listOf("Automatic", "Dark", "Light"), settings.appearance.ordinal,
                { i -> onChange { it.copy(appearance = Appearance.entries[i]) } },
            )
        }
        GroupRow("Motion highlights", "Light on the glass follows how you tilt the phone.") {
            GlassToggle(settings.motionHighlights, { v -> onChange { it.copy(motionHighlights = v) } })
        }
        GroupContent {
            SmallLabel(
                "Reduce transparency" + if (settings.reduceTransparency == Follow.SYSTEM) {
                    " · Android: " + if (systemA11y.first) "on" else "off"
                } else "",
                Modifier.padding(bottom = 8.dp),
            )
            GlassSegmented(
                listOf("System", "On", "Off"), settings.reduceTransparency.ordinal,
                { i -> onChange { it.copy(reduceTransparency = Follow.entries[i]) } },
            )
        }
        GroupContent(divider = false) {
            SmallLabel(
                "Increase contrast" + if (settings.increaseContrast == Follow.SYSTEM) {
                    " · Android: " + if (systemA11y.second) "on" else "off"
                } else "",
                Modifier.padding(bottom = 8.dp),
            )
            GlassSegmented(
                listOf("System", "On", "Off"), settings.increaseContrast.ordinal,
                { i -> onChange { it.copy(increaseContrast = Follow.entries[i]) } },
            )
        }
    }

    // ---- Icons ----
    GroupSection("App icons") {
        GroupContent {
            WallpaperWindow(Modifier.fillMaxWidth().height(118.dp), 18.dp) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (style in listOf(IconStyle.DEFAULT, IconStyle.DARK, IconStyle.CLEAR, IconStyle.TINTED)) {
                        IconStylePicker(style, settings, sampleApp, selected = settings.iconStyle == style) {
                            onChange { it.copy(iconStyle = style) }
                        }
                    }
                }
            }
        }
        if (settings.iconStyle == IconStyle.TINTED) {
            GroupContent {
                SmallLabel("Tint · first colours are picked from your wallpaper", Modifier.padding(bottom = 10.dp))
                val swatches = remember(pyramid) {
                    (pyramid?.swatches.orEmpty().take(3) + TintPresets).distinct().take(8)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (c in swatches) {
                        val sel = c == settings.iconTint
                        Box(
                            Modifier
                                .size(30.dp)
                                .drawBehind {
                                    drawCircle(Color(c), radius = size.minDimension / 2f - if (sel) 4.dp.toPx() else 0f)
                                    if (sel) drawCircle(pal.label, style = Stroke(2.dp.toPx()))
                                }
                                .pointerInput(c) {
                                    awaitEachGesture {
                                        awaitFirstDown()
                                        if (waitForUpOrCancellation() != null) onChange { it.copy(iconTint = c) }
                                    }
                                }
                        )
                    }
                }
            }
        }
        GroupContent {
            var size by remember(settings.iconSizeDp) { mutableFloatStateOf(settings.iconSizeDp.toFloat()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SmallLabel("Size", Modifier.weight(1f))
                Text("${size.roundToInt()} dp", style = Type.footnote, color = pal.secondary)
            }
            val range = (MAX_ICON_DP - MIN_ICON_DP).toFloat()
            GlassSlider(
                value = (size - MIN_ICON_DP) / range,
                onValueChange = { size = MIN_ICON_DP + it * range },
                steps = (MAX_ICON_DP - MIN_ICON_DP) / 4 - 1,
                onFinished = { onChange { s -> s.copy(iconSizeDp = size.roundToInt()) } },
            )
        }
        GroupRow("Show labels", divider = false) {
            GlassToggle(settings.showLabels, { v -> onChange { it.copy(showLabels = v) } })
        }
    }

    // ---- Home Screen ----
    GroupSection("Home Screen") {
        GroupContent {
            SmallLabel("Columns", Modifier.padding(bottom = 8.dp))
            GlassSegmented(listOf("3", "4", "5", "6"), settings.columns - 3, { i -> onChange { it.copy(columns = i + 3) } })
        }
        GroupContent {
            SmallLabel("Swipe down on the Home Screen", Modifier.padding(bottom = 8.dp))
            GlassSegmented(
                listOf("Search", "Notifications"), settings.swipeDown.ordinal,
                { i -> onChange { it.copy(swipeDown = SwipeDownAction.entries[i]) } },
            )
        }
        GroupRow("Edit Home Screen", divider = false, onClick = onEditHome) { Chevron() }
    }

    // ---- Wallpaper ----
    GroupSection("Wallpaper") {
        GroupContent {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(width = 62.dp, height = 124.dp)
                        .clip(ContinuousShape(14.dp))
                        .drawBehind { drawRect(pal.fill) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (wallpaper != null) {
                        Image(wallpaper, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                    if (wallpaperBusy) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                    }
                }
                Spacer(Modifier.width(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassButton("Choose Photo", onClick = onPickWallpaper, prominent = true)
                    GlassButton("Use Default", onClick = onResetWallpaper)
                }
            }
        }
        GroupRow("Also set as lock screen", "Applied the next time you choose a photo.", divider = false) {
            GlassToggle(settings.lockScreenToo, { v -> onChange { it.copy(lockScreenToo = v) } })
        }
    }

    // ---- Default Home app ----
    GroupSection("Home app") {
        GroupRow(
            if (isDefaultHome) "Glass is your Home app" else "Glass isn't your Home app yet",
            if (isDefaultHome) null else "The Home button won't bring you here until you set it.",
            divider = false,
        ) {
            if (isDefaultHome) {
                Icon(Icons.Filled.Check, null, tint = pal.green, modifier = Modifier.size(22.dp))
            } else {
                GlassButton("Set", onClick = onSetDefault, prominent = true)
            }
        }
    }

    // ---- Advanced ----
    GroupSection("Advanced") {
        GroupRow("Glass Lab", "Tune the glass live and copy the values.", onClick = { onOpen(SubPage.Lab) }) { Chevron() }
        GroupRow(
            "Diagnostics",
            rendererSummary(glassMode, powerSave),
            divider = false,
            onClick = { onOpen(SubPage.Diagnostics) },
        ) { Chevron() }
    }

    Text(
        "Glass Launcher ${BuildConfig.VERSION_NAME}",
        style = Type.footnote, color = pal.tertiary,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

fun rendererSummary(mode: GlassMode, powerSave: Boolean): String = when {
    GlassShaders.glassError != null -> "Fallback glass: this phone rejected the shader."
    mode == GlassMode.FALLBACK && powerSave -> "Reduced glass while Power Saving is on (your choice)."
    else -> "Liquid Glass on the GPU."
}

@Composable
fun Chevron() {
    Icon(
        Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
        tint = LocalPalette.current.tertiary, modifier = Modifier.size(22.dp),
    )
}

private val TintPresets = listOf(
    0xFF0A84FF.toInt(), 0xFFBF5AF2.toInt(), 0xFFFF375F.toInt(), 0xFFFF9F0A.toInt(),
    0xFF30D158.toInt(), 0xFF64D2FF.toInt(), 0xFF8E8E93.toInt(),
)

/**
 * A window onto the real wallpaper, drawn exactly where it is on screen, so
 * glass placed inside looks precisely as it would on the Home Screen.
 */
@Composable
fun WallpaperWindow(modifier: Modifier, radius: Dp, content: @Composable BoxScope.() -> Unit) {
    val env = LocalGlass.current
    var pos by remember { mutableStateOf(Offset.Zero) }
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    Box(
        modifier
            .onGloballyPositioned { pos = it.positionInRoot() }
            .clip(ContinuousShape(radius))
            .drawBehind {
                val bd = env.backdrop
                if (bd == null) {
                    drawRect(Color(0xFF202028))
                } else {
                    val c = drawContext.canvas.nativeCanvas
                    c.save()
                    c.translate(-pos.x, -pos.y)
                    c.scale(bd.rootSize.width / bd.sharp.width.toFloat(), bd.rootSize.height / bd.sharp.height.toFloat())
                    c.drawBitmap(bd.sharp, 0f, 0f, paint)
                    c.restore()
                }
            },
        content = content,
    )
}

/** Live preview of the Clear <-> Tinted slider before it is saved. */
@Composable
private fun GlassPreview(look: Float, tokens: GlassTokens, sampleApp: AppInfo?, settings: LauncherSettings) {
    val env = LocalGlass.current
    val preview = remember(look, tokens) {
        GlassTokens.derive(look, tokens.dark, tokens.reduceTransparency, tokens.increaseContrast)
    }
    val local = remember(env, preview) { GlassEnv(env.backdrop, preview, env.density, env.light, env.mode) }
    val pal = LocalPalette.current
    CompositionLocalProvider(LocalGlass provides local) {
        WallpaperWindow(Modifier.fillMaxWidth().height(150.dp), 18.dp) {
            Row(
                Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (sampleApp != null) {
                    GlassAppIcon(sampleApp, settings.iconStyle, settings.iconTint, 60.dp, glassStyle = GlassStyle.Regular, parent = GlassStyle.Regular)
                } else {
                    GlassSurfaceAuto(Modifier.size(60.dp), cornerRadius = 13.4.dp) {
                        Icon(Icons.Filled.Star, null, tint = Color.White, modifier = Modifier.align(Alignment.Center).size(28.dp))
                    }
                }
                GlassSurfaceAuto(Modifier.size(60.dp), cornerRadius = 13.4.dp) {
                    Icon(Icons.Filled.Favorite, null, tint = Color.White, modifier = Modifier.align(Alignment.Center).size(26.dp))
                }
                GlassSurfaceAuto(Modifier.size(width = 104.dp, height = 44.dp), cornerRadius = 22.dp) {
                    Text("Search", style = Type.subhead, color = pal.label, modifier = Modifier.align(Alignment.Center))
                }
            }
        }
    }
}

@Composable
private fun IconStylePicker(
    style: IconStyle,
    settings: LauncherSettings,
    sampleApp: AppInfo?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val pal = LocalPalette.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.pointerInput(style) {
            awaitEachGesture {
                awaitFirstDown()
                if (waitForUpOrCancellation() != null) onClick()
            }
        },
    ) {
        Box(
            Modifier
                .size(62.dp)
                .drawBehind {
                    if (selected) {
                        val o = ContinuousShape(15.dp).createOutline(size, layoutDirection, this)
                        drawOutline(o, pal.blue, style = Stroke(2.5.dp.toPx()))
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (sampleApp != null) {
                GlassAppIcon(sampleApp, style, settings.iconTint, 50.dp, glassStyle = GlassStyle.Regular, parent = GlassStyle.Regular)
            } else {
                GlassSurfaceAuto(Modifier.size(50.dp), cornerRadius = 11.dp)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            when (style) {
                IconStyle.DEFAULT -> "Default"
                IconStyle.DARK -> "Dark"
                IconStyle.CLEAR -> "Clear"
                IconStyle.TINTED -> "Tinted"
            },
            style = LabelStyle,
        )
    }
}
