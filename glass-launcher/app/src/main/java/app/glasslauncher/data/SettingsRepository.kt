package app.glasslauncher.data

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.IOException

enum class GlassIntensity { OFF, LOW, HIGH }
enum class IconStyle { COLOR, CLEAR }

@Immutable
data class LauncherSettings(
    val intensity: GlassIntensity = GlassIntensity.HIGH,
    val iconSizeDp: Int = 60,
    val columns: Int = 4,
    val iconStyle: IconStyle = IconStyle.CLEAR,
    val showLabels: Boolean = true,
    val lockScreenToo: Boolean = false,
)

@Immutable
data class HomeLayout(
    val home: List<String> = emptyList(),
    val dock: List<String> = emptyList(),
    val initialized: Boolean = false,
)

const val MAX_DOCK = 5
const val MIN_ICON_DP = 48
const val MAX_ICON_DP = 76

private val Context.dataStore by preferencesDataStore(name = "launcher")

class SettingsRepository(context: Context) {
    private val store = context.applicationContext.dataStore

    private object K {
        val intensity = stringPreferencesKey("glass_intensity")
        val iconSize = intPreferencesKey("icon_size_dp")
        val columns = intPreferencesKey("grid_columns")
        val iconStyle = stringPreferencesKey("icon_style")
        val showLabels = booleanPreferencesKey("show_labels")
        val lockScreen = booleanPreferencesKey("lock_screen_too")
        val home = stringPreferencesKey("layout_home")
        val dock = stringPreferencesKey("layout_dock")
        val initialized = booleanPreferencesKey("layout_initialized")
    }

    private val data: Flow<Preferences> = store.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    val settings: Flow<LauncherSettings> = data.map { p ->
        LauncherSettings(
            intensity = p[K.intensity]?.let { runCatching { GlassIntensity.valueOf(it) }.getOrNull() }
                ?: GlassIntensity.HIGH,
            iconSizeDp = (p[K.iconSize] ?: 60).coerceIn(MIN_ICON_DP, MAX_ICON_DP),
            columns = (p[K.columns] ?: 4).coerceIn(3, 6),
            iconStyle = p[K.iconStyle]?.let { runCatching { IconStyle.valueOf(it) }.getOrNull() }
                ?: IconStyle.CLEAR,
            showLabels = p[K.showLabels] ?: true,
            lockScreenToo = p[K.lockScreen] ?: false,
        )
    }.distinctUntilChanged()

    val layout: Flow<HomeLayout> = data.map { p ->
        HomeLayout(
            home = p[K.home].splitKeys(),
            dock = p[K.dock].splitKeys().take(MAX_DOCK),
            initialized = p[K.initialized] ?: false,
        )
    }.distinctUntilChanged()

    suspend fun updateSettings(transform: (LauncherSettings) -> LauncherSettings) {
        store.edit { p ->
            val current = LauncherSettings(
                intensity = p[K.intensity]?.let { runCatching { GlassIntensity.valueOf(it) }.getOrNull() }
                    ?: GlassIntensity.HIGH,
                iconSizeDp = p[K.iconSize] ?: 60,
                columns = p[K.columns] ?: 4,
                iconStyle = p[K.iconStyle]?.let { runCatching { IconStyle.valueOf(it) }.getOrNull() }
                    ?: IconStyle.CLEAR,
                showLabels = p[K.showLabels] ?: true,
                lockScreenToo = p[K.lockScreen] ?: false,
            )
            val next = transform(current)
            p[K.intensity] = next.intensity.name
            p[K.iconSize] = next.iconSizeDp.coerceIn(MIN_ICON_DP, MAX_ICON_DP)
            p[K.columns] = next.columns.coerceIn(3, 6)
            p[K.iconStyle] = next.iconStyle.name
            p[K.showLabels] = next.showLabels
            p[K.lockScreen] = next.lockScreenToo
        }
    }

    suspend fun saveLayout(home: List<String>, dock: List<String>) {
        store.edit { p ->
            p[K.home] = home.distinct().joinToString("\n")
            p[K.dock] = dock.distinct().take(MAX_DOCK).joinToString("\n")
            p[K.initialized] = true
        }
    }

    private fun String?.splitKeys(): List<String> =
        if (this.isNullOrEmpty()) emptyList() else split('\n').filter { it.isNotBlank() }
}
