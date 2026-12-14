package app.glasslauncher.data

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.drawable.Drawable
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import android.view.View
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.Collator

@Immutable
data class AppInfo(
    /** Stable id: "package/activity#userSerial". Used for layout and Compose keys. */
    val key: String,
    val label: String,
    val component: ComponentName,
    val user: UserHandle,
    val isSystem: Boolean,
    /** First letter for the drawer index, or '#'. */
    val section: Char,
) {
    val packageName: String get() = component.packageName
}

/**
 * Loads the launchable apps once, then reloads only when the system tells us a
 * package was added, removed, changed or (un)mounted. LauncherApps.Callback is
 * the launcher-specific form of the package broadcasts, and it also covers work
 * profile apps. No polling, no services.
 */
class AppRepository(private val context: Context) {
    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private val userManager = context.getSystemService(UserManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _apps = MutableStateFlow<List<AppInfo>?>(null)
    val apps: StateFlow<List<AppInfo>?> = _apps.asStateFlow()

    @Volatile private var infos: Map<String, LauncherActivityInfo> = emptyMap()
    private var reloadJob: Job? = null

    /** Invoked with a package name whose icons may have changed. */
    var onPackageChanged: ((String) -> Unit)? = null

    private val callback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) = changed(packageName)
        override fun onPackageAdded(packageName: String, user: UserHandle) = changed(packageName)
        override fun onPackageChanged(packageName: String, user: UserHandle) = changed(packageName)
        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) =
            packageNames.forEach(::changed)
        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) =
            packageNames.forEach(::changed)
    }

    init {
        launcherApps.registerCallback(callback, Handler(Looper.getMainLooper()))
        reload(debounce = false)
    }

    private fun changed(packageName: String) {
        onPackageChanged?.invoke(packageName)
        reload(debounce = true)
    }

    private fun reload(debounce: Boolean) {
        reloadJob?.cancel()
        reloadJob = scope.launch {
            // Installs fire several callbacks in a row; coalesce them.
            if (debounce) delay(300)
            runCatching { load() }.onFailure { Log.e("AppRepository", "load failed", it) }
        }
    }

    private fun load() {
        val self = context.packageName
        val collator = Collator.getInstance().apply { strength = Collator.PRIMARY }
        val map = HashMap<String, LauncherActivityInfo>()
        val list = ArrayList<AppInfo>()
        for (user in userManager.userProfiles) {
            val serial = userManager.getSerialNumberForUser(user)
            for (info in launcherApps.getActivityList(null, user)) {
                val cn = info.componentName
                if (cn.packageName == self) continue
                val key = "${cn.flattenToShortString()}#$serial"
                if (map.containsKey(key)) continue
                val label = info.label?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: cn.packageName
                val first = label.firstOrNull { !it.isWhitespace() }?.uppercaseChar() ?: '#'
                map[key] = info
                list += AppInfo(
                    key = key,
                    label = label,
                    component = cn,
                    user = user,
                    isSystem = (info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    section = if (first.isLetter()) first else '#',
                )
            }
        }
        list.sortWith { a, b -> collator.compare(a.label, b.label) }
        infos = map
        _apps.value = list
    }

    fun activityInfo(key: String): LauncherActivityInfo? = infos[key]

    fun isMainUser(app: AppInfo) = app.user == Process.myUserHandle()

    fun launch(app: AppInfo, view: View, bounds: Rect?): Boolean = try {
        val opts = bounds?.let {
            ActivityOptions.makeScaleUpAnimation(view, it.left, it.top, it.width(), it.height()).toBundle()
        }
        launcherApps.startMainActivity(app.component, app.user, bounds, opts)
        true
    } catch (e: Exception) {
        Log.w("AppRepository", "launch failed for ${app.key}", e)
        false
    }

    /**
     * The app's shortcuts for the long-press menu (manifest + dynamic, top 4 by
     * rank). Only the default launcher may read them; otherwise empty.
     */
    fun shortcuts(app: AppInfo): List<ShortcutInfo> = try {
        if (!launcherApps.hasShortcutHostPermission()) {
            emptyList()
        } else {
            val q = LauncherApps.ShortcutQuery()
                .setPackage(app.packageName)
                .setActivity(app.component)
                .setQueryFlags(
                    LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC,
                )
            launcherApps.getShortcuts(q, app.user).orEmpty()
                .filter { it.isEnabled }
                .sortedWith(compareBy({ !it.isDeclaredInManifest }, { it.rank }))
                .take(4)
        }
    } catch (e: Exception) {
        Log.w("AppRepository", "shortcuts failed for ${app.key}", e)
        emptyList()
    }

    fun shortcutIcon(s: ShortcutInfo, dpi: Int): Drawable? =
        runCatching { launcherApps.getShortcutIconDrawable(s, dpi) }.getOrNull()

    fun startShortcut(s: ShortcutInfo, bounds: Rect?): Boolean = try {
        launcherApps.startShortcut(s, bounds, null)
        true
    } catch (e: Exception) {
        Log.w("AppRepository", "shortcut failed", e)
        false
    }

    fun openAppInfo(app: AppInfo) = try {
        launcherApps.startAppDetailsActivity(app.component, app.user, null, null)
    } catch (e: Exception) {
        Log.w("AppRepository", "app info failed", e)
    }
}
