package app.glasslauncher.ui

import android.annotation.SuppressLint
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.glasslauncher.data.AppInfo
import app.glasslauncher.data.HomeLayout
import app.glasslauncher.data.LauncherSettings
import app.glasslauncher.data.MAX_DOCK
import app.glasslauncher.data.Wallpaper
import app.glasslauncher.glass.BlurPyramid
import app.glasslauncher.glassApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class HomeEvent { HomePressed, Stopped }

/** One app shortcut, ready for the glass context menu. */
class AppShortcut(val label: String, val icon: ImageBitmap?, val start: (Rect?) -> Unit)

class LauncherViewModel(application: Application) : AndroidViewModel(application) {
    private val g = application.glassApp
    val icons get() = g.icons

    val apps: StateFlow<List<AppInfo>?> = g.apps.apps

    val settings: StateFlow<LauncherSettings?> =
        g.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val layout: StateFlow<HomeLayout?> =
        g.settings.layout.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _display = MutableStateFlow<ImageBitmap?>(null)
    val wallpaper: StateFlow<ImageBitmap?> = _display.asStateFlow()

    /**
     * Blur pyramid of the current wallpaper: built once per wallpaper change,
     * never per frame and never per setting (the Clear <-> Tinted slider only
     * changes how the levels are mixed in the shader).
     */
    private val _pyramid = MutableStateFlow<BlurPyramid?>(null)
    val pyramid: StateFlow<BlurPyramid?> = _pyramid.asStateFlow()

    private val _wallpaperBusy = MutableStateFlow(false)
    val wallpaperBusy: StateFlow<Boolean> = _wallpaperBusy.asStateFlow()

    private val _settingsOpen = MutableStateFlow(false)
    val settingsOpen: StateFlow<Boolean> = _settingsOpen.asStateFlow()

    private val _events = MutableSharedFlow<HomeEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<HomeEvent> = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            // The Diagnostics test card temporarily replaces the wallpaper.
            settings.filterNotNull().map { it.testGrid }.distinctUntilChanged().collectLatest { grid ->
                runCatching { publish(if (grid) g.wallpapers.testGrid() else g.wallpapers.load()) }
                    .onFailure { Log.e("LauncherVM", "wallpaper load failed", it) }
            }
        }
        viewModelScope.launch { seedDefaultLayoutIfNeeded() }
    }

    private suspend fun publish(w: Wallpaper) {
        val pyramid = withContext(Dispatchers.Default) { BlurPyramid(w.quarter) }
        // Keep the big screen-size image in GPU memory only.
        val hw = w.display.copy(Bitmap.Config.HARDWARE, false)
        _display.value = (hw ?: w.display).asImageBitmap()
        if (hw != null) w.display.recycle()
        _pyramid.value = pyramid
    }

    fun openSettings() { _settingsOpen.value = true }
    fun closeSettings() { _settingsOpen.value = false }

    fun onHomeIntent() {
        _settingsOpen.value = false
        _events.tryEmit(HomeEvent.HomePressed)
    }

    fun onStopped() { _events.tryEmit(HomeEvent.Stopped) }

    fun updateSettings(transform: (LauncherSettings) -> LauncherSettings) {
        viewModelScope.launch { g.settings.updateSettings(transform) }
    }

    fun saveLayout(home: List<String>, dock: List<String>) {
        viewModelScope.launch { g.settings.saveLayout(home, dock) }
    }

    private fun present(keys: List<String>): List<String> {
        val all = apps.value?.mapTo(HashSet()) { it.key } ?: return keys
        return keys.filter { it in all }
    }

    /** @return false when there is no room. */
    fun addToHome(app: AppInfo, capacity: Int): Boolean {
        val l = layout.value ?: return false
        if (app.key in l.home || app.key in l.dock) return true
        if (present(l.home).size >= capacity) return false
        saveLayout(l.home + app.key, l.dock)
        return true
    }

    fun addToDock(app: AppInfo): Boolean {
        val l = layout.value ?: return false
        if (app.key in l.dock) return true
        val dock = present(l.dock)
        if (dock.size >= MAX_DOCK) return false
        saveLayout(l.home - app.key, dock + app.key)
        return true
    }

    fun setWallpaper(uri: Uri) {
        if (_wallpaperBusy.value) return
        _wallpaperBusy.value = true
        viewModelScope.launch {
            runCatching { g.wallpapers.import(uri, settings.value?.lockScreenToo == true) }
                .onSuccess { publish(it) }
                .onFailure {
                    Log.e("LauncherVM", "wallpaper import failed", it)
                    toast("Couldn't open that image")
                }
            _wallpaperBusy.value = false
        }
    }

    fun resetWallpaper() {
        if (_wallpaperBusy.value) return
        _wallpaperBusy.value = true
        viewModelScope.launch {
            runCatching { g.wallpapers.resetToDefault() }.onSuccess { publish(it) }
            _wallpaperBusy.value = false
        }
    }

    fun launch(app: AppInfo, view: View, bounds: Rect?) {
        if (!g.apps.launch(app, view, bounds)) toast("Can't open ${app.label}")
    }

    fun openAppInfo(app: AppInfo) = g.apps.openAppInfo(app)

    /** Long-press menu shortcuts, loaded off the main thread. */
    suspend fun shortcuts(app: AppInfo): List<AppShortcut> = withContext(Dispatchers.IO) {
        val res = getApplication<Application>().resources
        val dpi = res.displayMetrics.densityDpi
        val px = (22 * res.displayMetrics.density).toInt()
        g.apps.shortcuts(app).map { s ->
            AppShortcut(
                label = (s.shortLabel ?: s.longLabel ?: "").toString(),
                icon = g.apps.shortcutIcon(s, dpi)?.let { d ->
                    runCatching { d.toBitmap(px, px).asImageBitmap() }.getOrNull()
                },
                start = { bounds -> if (!g.apps.startShortcut(s, bounds)) toast("Can't open that shortcut") },
            )
        }
    }

    fun uninstall(app: AppInfo) {
        runCatching {
            getApplication<Application>().startActivity(
                Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /** Pull down the notification shade, like One UI's home screen does. */
    @SuppressLint("WrongConstant")
    fun expandNotifications() {
        runCatching {
            val sbm = getApplication<Application>().getSystemService("statusbar")
            sbm?.javaClass?.getMethod("expandNotificationsPanel")?.invoke(sbm)
        }
    }

    fun toast(msg: String) = Toast.makeText(getApplication(), msg, Toast.LENGTH_SHORT).show()

    private suspend fun seedDefaultLayoutIfNeeded() {
        val l = g.settings.layout.first()
        if (l.initialized) return
        val all = g.apps.apps.filterNotNull().first()
        val byPkg = all.filter { g.apps.isMainUser(it) }.groupBy { it.packageName }
        fun pick(vararg pkgs: String) = pkgs.firstNotNullOfOrNull { byPkg[it]?.firstOrNull() }
        val dock = listOfNotNull(
            pick("com.samsung.android.dialer", "com.google.android.dialer", "com.android.dialer"),
            pick("com.samsung.android.messaging", "com.google.android.apps.messaging"),
            pick("com.sec.android.app.sbrowser", "com.android.chrome"),
            pick("com.sec.android.app.camera", "com.google.android.GoogleCamera", "com.android.camera2"),
        ).map { it.key }
        val wanted = listOf(
            "com.sec.android.gallery3d", "com.google.android.apps.photos", "com.android.settings",
            "com.android.vending", "com.google.android.gm", "com.google.android.youtube",
            "com.google.android.apps.maps", "com.samsung.android.calendar", "com.google.android.calendar",
            "com.sec.android.app.clockpackage", "com.whatsapp", "com.spotify.music",
            "com.instagram.android", "com.discord", "com.samsung.android.app.notes", "com.sec.android.app.myfiles",
        )
        val home = wanted.mapNotNull { byPkg[it]?.firstOrNull()?.key }.filter { it !in dock }.take(12).toMutableList()
        if (home.size < 8) {
            home += all.map { it.key }.filter { it !in dock && it !in home }.take(8 - home.size)
        }
        g.settings.saveLayout(home, dock)
    }

}
