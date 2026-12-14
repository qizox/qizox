package app.glasslauncher.ui

import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.glasslauncher.data.AppInfo
import app.glasslauncher.data.Appearance
import app.glasslauncher.data.Follow
import app.glasslauncher.data.MAX_DOCK
import app.glasslauncher.data.SwipeDownAction
import app.glasslauncher.glass.GlassBackdrop
import app.glasslauncher.glass.GlassEnv
import app.glasslauncher.glass.GlassLight
import app.glasslauncher.glass.GlassMode
import app.glasslauncher.glass.GlassShaders
import app.glasslauncher.glass.GlassTokens
import app.glasslauncher.glass.LocalGlass
import app.glasslauncher.glass.TiltLightEffect
import app.glasslauncher.ui.design.LocalPalette
import app.glasslauncher.ui.design.Palette
import app.glasslauncher.ui.design.Type
import kotlin.math.roundToInt

@Composable
fun LauncherRoot(vm: LauncherViewModel) {
    val settings = vm.settings.collectAsStateWithLifecycle().value
    val layout = vm.layout.collectAsStateWithLifecycle().value
    val apps = vm.apps.collectAsStateWithLifecycle().value
    val wallpaper by vm.wallpaper.collectAsStateWithLifecycle()
    val pyramid by vm.pyramid.collectAsStateWithLifecycle()
    val wallpaperBusy by vm.wallpaperBusy.collectAsStateWithLifecycle()
    val settingsOpen by vm.settingsOpen.collectAsStateWithLifecycle()
    val powerSave by rememberPowerSaveMode()
    val isDefaultHome by rememberIsDefaultHome()
    val systemA11y by rememberSystemA11y()
    val screenRadius by rememberScreenCornerRadius()
    val systemDark = isSystemInDarkTheme()

    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    val sheet = remember { SheetState(scope) }
    var editMode by remember { mutableStateOf(false) }
    var capacity by remember { mutableIntStateOf(Int.MAX_VALUE) }
    var searchPending by remember { mutableStateOf(false) }
    val menus = remember { MenuController(scope) }

    val settingsAnim = remember { Animatable(0f) }
    LaunchedEffect(settingsOpen) {
        if (settingsOpen) {
            focus.clearFocus()
            menus.dismissNow()
            if (sheet.isVisible) sheet.close()
        }
        settingsAnim.animateTo(if (settingsOpen) 1f else 0f, Motion.morph)
    }
    val settingsVisible by remember { derivedStateOf { settingsAnim.value > 0.001f } }
    val drawerVisible by remember { derivedStateOf { sheet.isVisible } }
    val drawerMostlyOpen by remember { derivedStateOf { sheet.progress > 0.5f } }

    LaunchedEffect(vm) {
        vm.events.collect { e ->
            when (e) {
                // Home pressed while already home: fold everything away, like iOS.
                HomeEvent.HomePressed -> {
                    menus.dismissNow()
                    editMode = false
                    focus.clearFocus()
                    if (sheet.isVisible) sheet.close()
                }
                // Left for another app: reset instantly so we come back to home.
                HomeEvent.Stopped -> {
                    menus.dismissNow()
                    editMode = false
                    focus.clearFocus()
                    sheet.snapClosed()
                }
            }
        }
    }

    // Back on the bare home screen does nothing (a launcher must never finish).
    BackHandler(enabled = true) {}
    BackHandler(enabled = settingsOpen || drawerVisible || editMode || menus.request != null) {
        when {
            menus.request != null -> menus.dismiss()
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

    // ---- Glass environment: a pure function of settings, backdrop and accessibility. ----
    val dark = when (settings?.appearance ?: Appearance.AUTO) {
        Appearance.AUTO -> systemDark
        Appearance.DARK -> true
        Appearance.LIGHT -> false
    }
    fun Follow.resolve(system: Boolean) = when (this) {
        Follow.SYSTEM -> system
        Follow.ON -> true
        Follow.OFF -> false
    }
    val reduceTransparency = (settings?.reduceTransparency ?: Follow.SYSTEM).resolve(systemA11y.first)
    val increaseContrast = (settings?.increaseContrast ?: Follow.SYSTEM).resolve(systemA11y.second)
    val look = settings?.glassLook ?: GlassTokens.Default.look
    val tokens = remember(look, dark, reduceTransparency, increaseContrast) {
        GlassTokens.derive(look, dark, reduceTransparency, increaseContrast)
    }
    // Power Saving never changes the look. The only exception is an opt-in
    // Diagnostics switch for people who want the old trade-off.
    val mode = when {
        !GlassShaders.glassAvailable -> GlassMode.FALLBACK
        settings?.reduceInPowerSaving == true && powerSave -> GlassMode.FALLBACK
        else -> GlassMode.SHADER
    }
    val light = remember { GlassLight() }
    TiltLightEffect(
        light = light,
        enabled = settings?.motionHighlights == true && !reduceTransparency,
        powerSave = powerSave,
    )
    val backdrop = remember(wallpaper, pyramid, rootSize, density.density) {
        val w = wallpaper
        val p = pyramid
        if (w != null && p != null && rootSize.width > 0 && rootSize.height > 0) {
            GlassBackdrop(w.asAndroidBitmap(), p, rootSize, density.density)
        } else {
            null
        }
    }
    val env = remember(backdrop, tokens, mode, density.density, light) {
        GlassEnv(backdrop, tokens, density.density, light, mode)
    }
    val palette = if (dark) Palette.Dark else Palette.Light

    // Status bar icons follow the wallpaper luminance at the top (or the sheet's appearance).
    val overlay = settingsOpen || drawerMostlyOpen
    val lightIcons = if (overlay) !dark else (pyramid?.topLuma ?: 0f) < 0.62f
    SideEffect {
        (view.context as? Activity)?.window?.let { w ->
            WindowCompat.getInsetsController(w, view).isAppearanceLightStatusBars = !lightIcons
        }
    }

    val appMap = remember(apps) { apps.orEmpty().associateBy { it.key } }
    val launch: (AppInfo, Rect) -> Unit = { app, r ->
        val bounds = if (r.isEmpty) null else android.graphics.Rect(
            r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt(),
        )
        vm.launch(app, view, bounds)
    }
    val openSearch = {
        sheet.open()
        searchPending = true
        Unit
    }

    CompositionLocalProvider(
        LocalGlass provides env,
        LocalIcons provides vm.icons,
        LocalPalette provides palette,
        LocalTextStyle provides Type.body.copy(color = palette.label),
    ) {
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
                    menus = menus,
                    overlayProgress = { settingsAnim.value },
                    editMode = editMode,
                    onEditModeChange = { editMode = it },
                    showDefaultBanner = !isDefaultHome,
                    screenRadius = screenRadius,
                    onSetDefault = setDefault,
                    onLaunch = launch,
                    onSaveLayout = vm::saveLayout,
                    onOpenSettings = vm::openSettings,
                    onPickWallpaper = launchPicker,
                    onSwipeDown = {
                        if (settings.swipeDown == SwipeDownAction.SEARCH) openSearch() else vm.expandNotifications()
                    },
                    onOpenSearch = openSearch,
                    onAppInfo = vm::openAppInfo,
                    onUninstall = vm::uninstall,
                    loadShortcuts = vm::shortcuts,
                    onCapacity = { capacity = it },
                )

                if (drawerVisible) {
                    val homeSet = remember(layout) { layout.home.toSet() }
                    val dockSet = remember(layout) { layout.dock.toSet() }
                    AppDrawer(
                        apps = apps,
                        sheet = sheet,
                        settings = settings,
                        screenRadius = screenRadius,
                        menus = menus,
                        focusSearch = searchPending,
                        onSearchFocused = { searchPending = false },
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
                        loadShortcuts = vm::shortcuts,
                        onOpenSettings = vm::openSettings,
                    )
                }

                if (settingsVisible) {
                    SettingsScreen(
                        progress = { settingsAnim.value },
                        settings = settings,
                        wallpaper = wallpaper,
                        pyramid = pyramid,
                        wallpaperBusy = wallpaperBusy,
                        powerSave = powerSave,
                        glassMode = mode,
                        tokens = tokens,
                        systemA11y = systemA11y,
                        screenRadius = screenRadius,
                        isDefaultHome = isDefaultHome,
                        sampleApp = remember(layout, appMap) {
                            (layout.dock + layout.home).firstNotNullOfOrNull { appMap[it] }
                        },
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

            GlassMenuHost(menus)

            if (settings?.alignmentDebug == true) AlignmentOverlay(wallpaper)
        }
    }
}

/**
 * The launcher's own wallpaper. Drawn once into its own display list and
 * never invalidated unless the image itself changes. It is the very bitmap
 * the glass samples, so glass and background can never drift apart.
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

/** Diagnostics: the glass's backdrop mirror at 50% over everything, to check alignment by eye. */
@Composable
private fun AlignmentOverlay(image: ImageBitmap?) {
    if (image == null) return
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                drawImage(
                    image = image,
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    alpha = 0.5f,
                )
            }
    )
}
