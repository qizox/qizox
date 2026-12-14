package app.glasslauncher

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.os.Process
import android.os.UserHandle
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.longClick
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLauncherApps
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi", application = TestGlassApp::class)
class LauncherSmokeTest {

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private val outDir = File(System.getProperty("screenshotDir") ?: "build/screens").apply { mkdirs() }

    private val vm get() = androidx.lifecycle.ViewModelProvider(rule.activity)[app.glasslauncher.ui.LauncherViewModel::class.java]

    /** Wallpaper decode/blur runs on real background threads; wait for it in real time. */
    private fun awaitWallpaper() {
        val end = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < end && (vm.wallpaper.value == null || vm.pyramid.value == null)) {
            Thread.sleep(50)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        check(vm.wallpaper.value != null) { "wallpaper never loaded" }
        rule.mainClock.advanceTimeBy(500)
    }

    private fun shot(name: String, idle: Boolean = true) {
        if (idle) rule.waitForIdle()
        val window = rule.activity.window
        val v = window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        var result = -1
        android.view.PixelCopy.request(window, bmp, { result = it }, android.os.Handler(android.os.Looper.getMainLooper()))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        check(result == android.view.PixelCopy.SUCCESS) { "PixelCopy failed: $result" }
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun homeDrawerSettingsAndEdit() {
        awaitWallpaper()
        shot("1_home")

        rule.onRoot().performTouchInput { swipeUp(startY = centerY + 300f, endY = centerY - 600f, durationMillis = 250) }
        rule.mainClock.advanceTimeBy(1500)
        shot("2_drawer")

        rule.onNodeWithText("Calculator").assertExistsCompat()
        rule.onNodeWithText("Calculator").performTouchInput { longClick() }
        rule.mainClock.advanceTimeBy(800)
        shot("3_drawer_menu")
    }

    @Test
    fun settingsScreen() {
        awaitWallpaper()
        rule.runOnUiThread { vm.openSettings() }
        rule.mainClock.advanceTimeBy(1500)
        shot("4_settings")
        rule.onAllNodesWithText("5")[0].performScrollTo().performClick()
        rule.mainClock.advanceTimeBy(800)
        shot("4b_settings_scrolled")
        rule.onNodeWithText("Diagnostics").performScrollTo().performClick()
        rule.mainClock.advanceTimeBy(1200)
        shot("4c_diagnostics")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.mainClock.advanceTimeBy(1200)
        rule.onNodeWithText("Glass Lab").performScrollTo().performClick()
        rule.mainClock.advanceTimeBy(1200)
        shot("4d_glass_lab")
        rule.onAllNodesWithContentDescription("Done").onLast().performClick()
        rule.mainClock.advanceTimeBy(1500)
        shot("5_home_5cols")
    }

    @Test
    fun contextMenuAndEditMode() {
        awaitWallpaper()
        rule.onNodeWithText("Clock").performTouchInput { longClick(center.copy(y = center.y - 60f)) }
        // Shortcuts load on a background thread before the menu opens.
        repeat(20) {
            Thread.sleep(25)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            rule.mainClock.advanceTimeBy(50)
        }
        shot("6_context_menu")
        rule.onNodeWithText("Edit Home Screen").performClick()
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(900)
        shot("7_edit_mode", idle = false)
    }

    @Test
    fun glassRangeOnTestGrid() {
        rule.runOnUiThread { vm.updateSettings { it.copy(testGrid = true, glassLook = 0f) } }
        awaitWallpaper()
        for (look in listOf(0f, 0.45f, 1f)) {
            rule.runOnUiThread { vm.updateSettings { it.copy(testGrid = true, glassLook = look) } }
            val end = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < end && vm.settings.value?.glassLook != look) {
                Thread.sleep(30)
                shadowOf(android.os.Looper.getMainLooper()).idle()
            }
            Thread.sleep(400)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            rule.mainClock.advanceTimeBy(800)
            shot("8_grid_look_${(look * 100).toInt()}")
        }
        // Settings live in a process-wide DataStore: leave them as found.
        rule.runOnUiThread { vm.updateSettings { it.copy(testGrid = false, glassLook = 0.45f) } }
        Thread.sleep(500)
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }
}

private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsCompat() = assertExists()

/** Installs fake launchable apps before any repository is created. */
class TestGlassApp : GlassApp() {
    override fun onCreate() {
        super.onCreate()
        FakeApps.populate()
    }
}

private object FakeApps {
    val names = listOf(
        "Phone", "Messages", "Internet", "Camera", "Gallery", "Settings", "Play Store", "Gmail",
        "YouTube", "Maps", "Calendar", "Clock", "Spotify", "WhatsApp", "Calculator", "Notes",
        "My Files", "Weather", "Discord", "Reddit", "Amazon", "Netflix", "Bank", "Zoom",
    )
    private val pkgs = mapOf(
        "Phone" to "com.samsung.android.dialer", "Messages" to "com.samsung.android.messaging",
        "Internet" to "com.sec.android.app.sbrowser", "Camera" to "com.sec.android.app.camera",
        "Gallery" to "com.sec.android.gallery3d", "Settings" to "com.android.settings",
        "Play Store" to "com.android.vending", "Gmail" to "com.google.android.gm",
        "YouTube" to "com.google.android.youtube", "Maps" to "com.google.android.apps.maps",
        "Calendar" to "com.samsung.android.calendar", "Clock" to "com.sec.android.app.clockpackage",
        "Spotify" to "com.spotify.music", "WhatsApp" to "com.whatsapp",
    )

    fun populate() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val launcherApps = ctx.getSystemService(LauncherApps::class.java)
        val shadow: ShadowLauncherApps = shadowOf(launcherApps)
        val user: UserHandle = Process.myUserHandle()
        for (name in names) {
            val pkg = pkgs[name] ?: "com.example.${name.lowercase().replace(" ", "")}"
            val ai = ApplicationInfo().apply {
                packageName = pkg
                nonLocalizedLabel = name
                flags = 0
            }
            val act = ActivityInfo().apply {
                packageName = pkg
                this.name = "$pkg.MainActivity"
                nonLocalizedLabel = name
                applicationInfo = ai
                exported = true
            }
            shadowOf(ctx.packageManager).installPackage(PackageInfo().apply {
                packageName = pkg
                applicationInfo = ai
                activities = arrayOf(act)
            })
            val internalCls = Class.forName("android.content.pm.LauncherActivityInfoInternal")
            val incCls = Class.forName("android.content.pm.IncrementalStatesInfo")
            val internal = ReflectionHelpers.callConstructor(
                internalCls,
                ClassParameter.from(ActivityInfo::class.java, act),
                ClassParameter<Any?>(incCls as Class<Any?>, null),
                ClassParameter.from(UserHandle::class.java, user),
            )
            val info = ReflectionHelpers.callConstructor(
                LauncherActivityInfo::class.java,
                ClassParameter.from(android.content.Context::class.java, ctx),
                ClassParameter<Any?>(internalCls as Class<Any?>, internal),
            )
            shadow.addActivity(user, info)
        }
    }
}
