package app.glasslauncher

import android.app.Application
import android.content.Context
import app.glasslauncher.data.AppRepository
import app.glasslauncher.data.IconCache
import app.glasslauncher.data.SettingsRepository
import app.glasslauncher.data.WallpaperRepository
import app.glasslauncher.glass.GlassShaders

open class GlassApp : Application() {
    val settings: SettingsRepository by lazy { SettingsRepository(this) }
    val apps: AppRepository by lazy { AppRepository(this).also { repo -> repo.onPackageChanged = { icons.evictPackage(it) } } }
    val icons: IconCache by lazy { IconCache(this, apps) }
    val wallpapers: WallpaperRepository by lazy { WallpaperRepository(this) }

    override fun onCreate() {
        super.onCreate()
        GlassShaders.init(this)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Icons re-render on demand; drop them when the system asks for memory back.
        if (level >= TRIM_MEMORY_MODERATE) icons.clear()
    }
}

val Context.glassApp: GlassApp get() = applicationContext as GlassApp
