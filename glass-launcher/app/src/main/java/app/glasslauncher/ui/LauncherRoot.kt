package app.glasslauncher.ui

import android.app.role.RoleManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.glasslauncher.data.AppInfo
import app.glasslauncher.data.GlassIntensity
import app.glasslauncher.data.MAX_DOCK
import app.glasslauncher.glass.GlassBackdrop
import app.glasslauncher.glass.GlassEnv
import app.glasslauncher.glass.GlassMode
import app.glasslauncher.glass.GlassParams
import app.glasslauncher.glass.LocalGlass
import kotlin.math.roundToInt

@Composable
fun LauncherRoot(vm: LauncherViewModel) {
    val settings = vm.settings.collectAsStateWithLifecycle().value
    val layout = vm.layout.collectAsStateWithLifecycle().value
    val apps = vm.apps.collectAsStateWithLifecycle().value
    val wallpaper by vm.wallpaper.collectAsStateWithLifecycle()
    val glassSource by vm.glassSource.collectAsStateWithLifecycle()
    val wallpaperBusy by vm.wallpaperBusy.collectAsStateWithLifecycle()
    val settingsOpen by vm.settingsOpen.collectAsStateWithLifecycle()
    val powerSave by rememberPowerSaveMode()
    val isDefaultHome by rememberIsDefaultHome()

    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    val sheet = remember { SheetState(scope) }
    var editMode by remember { mutableStateOf(false) }
    var capacity by remember { mutableIntStateOf(Int.MAX_VALUE) }

    val settingsAnim = remember { Animatable(0f) }
    LaunchedEffect(settingsOpen) {
        if (settingsOpen) {
            focus.clearFocus()
            if (sheet.isVisible) sheet.close()
        }
        settingsAnim.animateTo(if (settingsOpen) 1f else 0f, Motion.sheet)
    }
    val settingsVisible by remember { derivedStateOf { settingsAnim.value > 0.001f } }
    val drawerVisible by remember { derivedStateOf { sheet.isVisible } }

    LaunchedEffect(vm) {
        vm.events.collect { e ->
            when (e) {
                // Home pressed while already home: fold everything away, like iOS.
                HomeEvent.HomePressed -> {
                    editMode = false
                    focus.clearFocus()
                    if (sheet.isVisible) sheet.close()
                }
                // Left for another app: reset instantly so we come back to home.
                HomeEvent.Stopped -> {
                    editMode = false
                    focus.clearFocus()
                    sheet.snapClosed()
                }
            }
        }
    }

    // Back on the bare home screen does nothing (a launcher must never finish).
    BackHandler(enabled = true) {}
    BackHandler(enabled = settingsOpen || drawerVisible || editMode) {
        when {
            settingsOpen -> vm.closeSettings()
            drawerVisible -> sheet.close()
            else -> editMode = false
        }
    }

    val pickWallpaper = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.setWallpaper(uri)
    }
    val launchPicker = {
        pickWallpaper.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    val roleRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    val setDefault = {
        val rm = context.getSystemService(RoleManager::class.java)
        runCatching {
            if (rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                roleRequest.launch(rm.createRequestRoleIntent(RoleManager.ROLE_HOME))
            } else {
                context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
            }
        }.onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        }
        Unit
    }

    // Glass environment. Battery Saver drops to the static frosted look.
    val intensity = settings?.intensity ?: GlassIntensity.HIGH
    val mode = when {
        intensity == GlassIntensity.OFF -> GlassMode.PLAIN
        powerSave -> GlassMode.FROSTED
        else -> GlassMode.SHADER
    }
    val backdrop = remember(glassSource, wallpaper, rootSize) {
        val src = glassSource
        if (src != null && rootSize.width > 0 && rootSize.height > 0) {
            GlassBackdrop(src, wallpaper?.asAndroidBitmap(), rootSize)
        } else {
            null
        }
    }
    val env = remember(backdrop, mode, intensity, density.density) {
        GlassEnv(backdrop, mode, GlassParams.of(intensity), density.density)
    }

    val appMap = remember(apps) { apps.orEmpty().associateBy { it.key } }
    val launch: (AppInfo, Rect) -> Unit = { app, r ->
        val bounds = if (r.isEmpty) null else android.graphics.Rect(
            r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt(),
        )
        vm.launch(app, view, bounds)
    }

    CompositionLocalProvider(LocalGlass provides env, LocalIcons provides vm.icons) {
        Box(
            Modifier
                .fillMaxSize()
                .onSizeChanged {
                    rootSize = it
                    sheet.heightPx = it.height.toFloat().coerceAtLeast(1f)
                    sheet.maxSagPx = 44f * density.density
                }
        ) {
            WallpaperLayer(wallpaper)

            if (settings != null && layout != null && apps != null) {
                HomeScreen(
                    apps = appMap,
                    layout = layout,
                    settings = settings,
                    sheet = sheet,
                    overlayProgress = { settingsAnim.value },
                    editMode = editMode,
                    onEditModeChange = { editMode = it },
                    showDefaultBanner = !isDefaultHome,
                    onSetDefault = setDefault,
                    onLaunch = launch,
                    onSaveLayout = vm::saveLayout,
                    onOpenSettings = vm::openSettings,
                    onPickWallpaper = launchPicker,
                    onExpandNotifications = vm::expandNotifications,
                    onCapacity = { capacity = it },
                )

                if (drawerVisible) {
                    val homeSet = remember(layout) { layout.home.toSet() }
                    val dockSet = remember(layout) { layout.dock.toSet() }
                    AppDrawer(
                        apps = apps,
                        sheet = sheet,
                        iconStyle = settings.iconStyle,
                        homeKeys = homeSet,
                        dockKeys = dockSet,
                        dockFull = layout.dock.count { it in appMap } >= MAX_DOCK,
                        onLaunch = launch,
                        onAddHome = { app ->
                            if (!vm.addToHome(app, capacity)) vm.toast("Home Screen is full") else vm.toast("Added to Home Screen")
                        },
                        onAddDock = { app -> if (!vm.addToDock(app)) vm.toast("The dock holds $MAX_DOCK apps") },
                        onAppInfo = vm::openAppInfo,
                        onUninstall = vm::uninstall,
                        onOpenSettings = vm::openSettings,
                    )
                }

                if (settingsVisible) {
                    SettingsScreen(
                        progress = { settingsAnim.value },
                        settings = settings,
                        wallpaper = wallpaper,
                        wallpaperBusy = wallpaperBusy,
                        powerSave = powerSave,
                        glassMode = mode,
                        isDefaultHome = isDefaultHome,
                        onChange = vm::updateSettings,
                        onPickWallpaper = launchPicker,
                        onResetWallpaper = vm::resetWallpaper,
                        onEditHome = {
                            vm.closeSettings()
                            sheet.snapClosed()
                            editMode = true
                        },
                        onSetDefault = setDefault,
                        onClose = vm::closeSettings,
                    )
                }
            }
        }
    }
}

/**
 * The launcher's own wallpaper. Drawn once into its own display list and
 * never invalidated unless the image itself changes.
 */
@Composable
private fun WallpaperLayer(image: ImageBitmap?) {
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                if (image == null) {
                    drawRect(Color(0xFF101020))
                } else {
                    drawImage(
                        image = image,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                        filterQuality = FilterQuality.Low,
                    )
                }
            }
    )
}
