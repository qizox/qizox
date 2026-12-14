package app.glasslauncher.data

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.IOException

enum class Appearance { AUTO, DARK, LIGHT }

/** iOS 26 icon styles. */
enum class IconStyle { DEFAULT, DARK, CLEAR, TINTED }

/** An accessibility option that follows the system unless the user overrides it. */
enum class Follow { SYSTEM, ON, OFF }

enum class SwipeDownAction { SEARCH, NOTIFICATIONS }

@Immutable
data class LauncherSettings(
    /** 0 = most clear, 1 = most tinted. The one source of truth for the material. */
    val glassLook: Float = DEFAULT_GLASS_LOOK,
    val appearance: Appearance = Appearance.AUTO,
    val reduceTransparency: Follow = Follow.SYSTEM,
    val increaseContrast: Follow = Follow.SYSTEM,
    val motionHighlights: Boolean = true,
    val iconSizeDp: Int = 60,
    val columns: Int = 4,
    val iconStyle: IconStyle = IconStyle.CLEAR,
    val iconTint: Int = 0xFF0A84FF.toInt(),
    val showLabels: Boolean = true,
    val lockScreenToo: Boolean = false,
    val swipeDown: SwipeDownAction = SwipeDownAction.SEARCH,
    // Diagnostics.
    val reduceInPowerSaving: Boolean = false,
    val testGrid: Boolean = false,
    val alignmentDebug: Boolean = false,
)

@Immutable
data class HomeLayout(
    val home: List<String> = emptyList(),
    val dock: List<String> = emptyList(),
    val initialized: Boolean = false,
)

const val DEFAULT_GLASS_LOOK = 0.45f
const val MAX_DOCK = 4
const val MIN_ICON_DP = 48
const val MAX_ICON_DP = 76

private val Context.dataStore by preferencesDataStore(name = "launcher")

class SettingsRepository(context: Context) {
    private val store = context.applicationContext.dataStore

    private object K {
        val legacyIntensity = stringPreferencesKey("glass_intensity")
        val glassLook = floatPreferencesKey("glass_look")
        val appearance = stringPreferencesKey("appearance")
        val reduceTransparency = stringPreferencesKey("reduce_transparency")
        val increaseContrast = stringPreferencesKey("increase_contrast")
        val motionHighlights = booleanPreferencesKey("motion_highlights")
        val iconSize = intPreferencesKey("icon_size_dp")
        val columns = intPreferencesKey("grid_columns")
        val iconStyle = stringPreferencesKey("icon_style")
        val iconTint = intPreferencesKey("icon_tint")
        val showLabels = booleanPreferencesKey("show_labels")
        val lockScreen = booleanPreferencesKey("lock_screen_too")
        val swipeDown = stringPreferencesKey("swipe_down")
        val reduceInPowerSaving = booleanPreferencesKey("reduce_in_power_saving")
        val testGrid = booleanPreferencesKey("test_grid")
        val alignmentDebug = booleanPreferencesKey("alignment_debug")
        val home = stringPreferencesKey("layout_home")
        val dock = stringPreferencesKey("layout_dock")
        val initialized = booleanPreferencesKey("layout_initialized")
    }

    private val data: Flow<Preferences> = store.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    val settings: Flow<LauncherSettings> = data.map(::read).distinctUntilChanged()

    val layout: Flow<HomeLayout> = data.map { p ->
        val dock = p[K.dock].splitKeys()
        HomeLayout(
            // The dock now holds 4 (iOS); anything beyond moves to the home grid.
            home = (p[K.home].splitKeys() + dock.drop(MAX_DOCK)).distinct(),
            dock = dock.take(MAX_DOCK).distinct(),
            initialized = p[K.initialized] ?: false,
        )
    }.distinctUntilChanged()

    private inline fun <reified E : Enum<E>> String?.enumOr(default: E): E =
        this?.let { s -> enumValues<E>().firstOrNull { it.name == s } } ?: default

    private fun read(p: Preferences): LauncherSettings {
        // v1 stored Off/Low/High; map it onto the Clear <-> Tinted slider once.
        val look = p[K.glassLook] ?: when (p[K.legacyIntensity]) {
            "OFF" -> 1f
            "LOW" -> 0.7f
            else -> DEFAULT_GLASS_LOOK
        }
        val style = when (val s = p[K.iconStyle]) {
            "COLOR" -> IconStyle.DEFAULT
            else -> s.enumOr(IconStyle.CLEAR)
        }
        return LauncherSettings(
            glassLook = look.coerceIn(0f, 1f),
            appearance = p[K.appearance].enumOr(Appearance.AUTO),
            reduceTransparency = p[K.reduceTransparency].enumOr(Follow.SYSTEM),
            increaseContrast = p[K.increaseContrast].enumOr(Follow.SYSTEM),
            motionHighlights = p[K.motionHighlights] ?: true,
            iconSizeDp = (p[K.iconSize] ?: 60).coerceIn(MIN_ICON_DP, MAX_ICON_DP),
            columns = (p[K.columns] ?: 4).coerceIn(3, 6),
            iconStyle = style,
            iconTint = p[K.iconTint] ?: 0xFF0A84FF.toInt(),
            showLabels = p[K.showLabels] ?: true,
            lockScreenToo = p[K.lockScreen] ?: false,
            swipeDown = p[K.swipeDown].enumOr(SwipeDownAction.SEARCH),
            reduceInPowerSaving = p[K.reduceInPowerSaving] ?: false,
            testGrid = p[K.testGrid] ?: false,
            alignmentDebug = p[K.alignmentDebug] ?: false,
        )
    }

    private fun write(p: MutablePreferences, s: LauncherSettings) {
        p[K.glassLook] = s.glassLook.coerceIn(0f, 1f)
        p[K.appearance] = s.appearance.name
        p[K.reduceTransparency] = s.reduceTransparency.name
        p[K.increaseContrast] = s.increaseContrast.name
        p[K.motionHighlights] = s.motionHighlights
        p[K.iconSize] = s.iconSizeDp.coerceIn(MIN_ICON_DP, MAX_ICON_DP)
        p[K.columns] = s.columns.coerceIn(3, 6)
        p[K.iconStyle] = s.iconStyle.name
        p[K.iconTint] = s.iconTint
        p[K.showLabels] = s.showLabels
        p[K.lockScreen] = s.lockScreenToo
        p[K.swipeDown] = s.swipeDown.name
        p[K.reduceInPowerSaving] = s.reduceInPowerSaving
        p[K.testGrid] = s.testGrid
        p[K.alignmentDebug] = s.alignmentDebug
        p.remove(K.legacyIntensity)
    }

    suspend fun updateSettings(transform: (LauncherSettings) -> LauncherSettings) {
        store.edit { p -> write(p, transform(read(p))) }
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
