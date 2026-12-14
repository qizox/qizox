package app.glasslauncher

import android.app.Application
import android.content.Context
import app.glasslauncher.data.AppRepository
import app.glasslauncher.data.IconCache
import app.glasslauncher.data.SettingsRepository
import app.glasslauncher.data.WallpaperRepository

open class GlassApp : Application() {
    val settings: SettingsRepository by lazy { SettingsRepository(this) }
    val apps: AppRepository by lazy { AppRepository(this).also { repo -> repo.onPackageChanged = { icons.evictPackage(it) } } }
    val icons: IconCache by lazy { IconCache(this, apps) }
    val wallpapers: WallpaperRepository by lazy { WallpaperRepository(this) }
}

val Context.glassApp: GlassApp get() = applicationContext as GlassApp
