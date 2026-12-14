package app.glasslauncher.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.glasslauncher.BuildConfig
import app.glasslauncher.data.GlassIntensity
import app.glasslauncher.data.IconStyle
import app.glasslauncher.data.LauncherSettings
import app.glasslauncher.data.MAX_ICON_DP
import app.glasslauncher.data.MIN_ICON_DP
import app.glasslauncher.glass.GlassMode
import app.glasslauncher.glass.GlassShaders
import app.glasslauncher.glass.GlassSurfaceAuto
import app.glasslauncher.glass.GlassTint
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    progress: () -> Float,
    settings: LauncherSettings,
    wallpaper: ImageBitmap?,
    wallpaperBusy: Boolean,
    powerSave: Boolean,
    glassMode: GlassMode,
    isDefaultHome: Boolean,
    onChange: ((LauncherSettings) -> LauncherSettings) -> Unit,
    onPickWallpaper: () -> Unit,
    onResetWallpaper: () -> Unit,
    onEditHome: () -> Unit,
    onSetDefault: () -> Unit,
    onClose: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val h = constraints.maxHeight.toFloat()
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black.copy(alpha = 0.45f * progress().coerceIn(0f, 1f))) }
        )
        Column(
            Modifier
                .fillMaxSize()
                // Slide via placement (not a layer transform) so the glass cards
                // see their real position and refract the right part of the wallpaper.
                .offset { IntOffset(0, ((1f - progress()) * h).roundToInt()) }
                .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false) } }
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Settings", color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                PillButton("Done", onClick = onClose)
            }

            Card("Wallpaper") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(width = 64.dp, height = 128.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0x33FFFFFF)),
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
                        PillButton("Choose photo", onClick = onPickWallpaper)
                        PillButton("Use default", onClick = onResetWallpaper, subtle = true)
                    }
                }
                Spacer(Modifier.height(14.dp))
                ToggleRow(
                    "Also set as lock screen",
                    "Applied the next time you choose a photo.",
                    settings.lockScreenToo,
                ) { v -> onChange { it.copy(lockScreenToo = v) } }
            }

            Card("Glass") {
                Label("Intensity")
                Segmented(
                    options = listOf("Off", "Low", "High"),
                    selected = settings.intensity.ordinal,
                ) { i -> onChange { it.copy(intensity = GlassIntensity.entries[i]) } }
                Spacer(Modifier.height(10.dp))
                val error = GlassShaders.glassError
                val (status, color) = when {
                    glassMode == GlassMode.PLAIN -> "Glass is off." to Color(0x99FFFFFF)
                    error != null -> "Frosted fallback: this phone rejected the glass shader ($error)." to Color(0xFFFF8A80)
                    glassMode == GlassMode.FROSTED ->
                        "Battery Saver is on, so glass is a static frosted look with no shader." to Color(0xFFFFD27A)
                    else -> "Liquid glass shader running on the GPU." to Color(0xFF7CE38B)
                }
                Text("Renderer: $status", color = color, fontSize = 13.sp)
            }

            Card("Icons") {
                var size by remember(settings.iconSizeDp) { mutableFloatStateOf(settings.iconSizeDp.toFloat()) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("Size", Modifier.weight(1f))
                    Text("${size.roundToInt()} dp", color = Color(0xB3FFFFFF), fontSize = 14.sp)
                }
                Slider(
                    value = size,
                    onValueChange = { size = it },
                    onValueChangeFinished = { onChange { s -> s.copy(iconSizeDp = size.roundToInt()) } },
                    valueRange = MIN_ICON_DP.toFloat()..MAX_ICON_DP.toFloat(),
                    steps = (MAX_ICON_DP - MIN_ICON_DP) / 4 - 1,
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = Color.White,
                        inactiveTrackColor = Color(0x40FFFFFF),
                        activeTickColor = Color(0x00FFFFFF),
                        inactiveTickColor = Color(0x00FFFFFF),
                    ),
                )
                Spacer(Modifier.height(6.dp))
                Label("Style")
                Segmented(
                    options = listOf("Glossy", "Clear glass"),
                    selected = settings.iconStyle.ordinal,
                ) { i -> onChange { it.copy(iconStyle = IconStyle.entries[i]) } }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Clear glass: the app's themed glyph on pure glass. Glossy: full-colour icons with a glass coat.",
                    color = Color(0x99FFFFFF), fontSize = 12.sp,
                )
                Spacer(Modifier.height(12.dp))
                ToggleRow("Show labels", null, settings.showLabels) { v -> onChange { it.copy(showLabels = v) } }
            }

            Card("Home Screen") {
                Label("Grid columns")
                Segmented(
                    options = listOf("3", "4", "5", "6"),
                    selected = settings.columns - 3,
                ) { i -> onChange { it.copy(columns = i + 3) } }
                Spacer(Modifier.height(14.dp))
                PillButton("Edit Home Screen", onClick = onEditHome, subtle = true)
            }

            Card("Default launcher") {
                Text(
                    if (isDefaultHome) "Glass Launcher is your Home app." else "Glass Launcher is not your Home app yet.",
                    color = Color.White, fontSize = 15.sp,
                )
                if (!isDefaultHome) {
                    Spacer(Modifier.height(12.dp))
                    PillButton("Set as Home app", onClick = onSetDefault)
                }
            }

            Text(
                "Glass Launcher ${BuildConfig.VERSION_NAME}",
                color = Color(0x80FFFFFF), fontSize = 12.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 20.dp),
            )
        }
    }
}

@Composable
private fun Card(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(
        title.uppercase(),
        color = Color(0x99FFFFFF), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 8.dp),
    )
    GlassSurfaceAuto(
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        cornerRadius = 26.dp,
        tint = GlassTint.Card,
    ) {
        Column(Modifier.padding(18.dp), content = content)
    }
}

@Composable
private fun Label(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = modifier.padding(bottom = 8.dp))
}

@Composable
private fun ToggleRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 15.sp)
            if (subtitle != null) Text(subtitle, color = Color(0x99FFFFFF), fontSize = 12.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Color(0xFF34C759),
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = Color(0x40FFFFFF),
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/** iOS-style segmented control; the selection pill slides on a spring. */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val pos by animateFloatAsState(selected.toFloat(), Motion.pop, label = "segment")
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(shape)
            .background(Color(0x26FFFFFF))
    ) {
        val segW = maxWidth / options.size
        Box(
            Modifier
                .offset { IntOffset((pos * segW.toPx()).roundToInt(), 0) }
                .width(segW)
                .fillMaxHeight()
                .padding(3.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(Color(0x59FFFFFF))
        )
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, label ->
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label, color = Color.White, fontSize = 14.sp,
                        fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

@Composable
fun PillButton(text: String, onClick: () -> Unit, subtle: Boolean = false) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.94f else 1f, if (pressed) Motion.press else Motion.release, label = "pill",
    )
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(if (subtle) Color(0x26FFFFFF) else Color(0xE6FFFFFF))
            .border(1.dp, Color(0x33FFFFFF), shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (subtle) Color.White else Color(0xFF111114),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
