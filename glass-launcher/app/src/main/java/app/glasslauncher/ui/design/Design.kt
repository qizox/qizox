package app.glasslauncher.ui.design

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.ExperimentalTextApi
import app.glasslauncher.R

/** Inter (SIL OFL), the closest open match to the iOS system font. */
val Inter = FontFamily(
    Font(R.font.inter_variable, FontWeight.Normal),
    Font(R.font.inter_variable, FontWeight.Medium),
    Font(R.font.inter_variable, FontWeight.SemiBold),
    Font(R.font.inter_variable, FontWeight.Bold),
)

/** Inter at its display optical size, for large titles and the clock. */
@OptIn(ExperimentalTextApi::class)
val InterDisplay = FontFamily(
    Font(
        R.font.inter_variable, FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(700), FontVariation.Setting("opsz", 32f)),
    ),
    Font(
        R.font.inter_variable, FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(600), FontVariation.Setting("opsz", 32f)),
    ),
)

private fun style(size: TextUnit, line: TextUnit, weight: FontWeight, tracking: TextUnit, family: FontFamily = Inter) =
    TextStyle(
        fontFamily = family,
        fontSize = size,
        lineHeight = line,
        fontWeight = weight,
        letterSpacing = tracking,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )

/** iOS type ramp, in sp. */
object Type {
    val largeTitle = style(34.sp, 41.sp, FontWeight.Bold, (-0.4).sp, InterDisplay)
    val title1 = style(28.sp, 34.sp, FontWeight.Bold, (-0.3).sp, InterDisplay)
    val title2 = style(22.sp, 28.sp, FontWeight.Bold, (-0.2).sp)
    val title3 = style(20.sp, 25.sp, FontWeight.SemiBold, (-0.2).sp)
    val headline = style(17.sp, 22.sp, FontWeight.SemiBold, (-0.3).sp)
    val body = style(17.sp, 22.sp, FontWeight.Normal, (-0.3).sp)
    val callout = style(16.sp, 21.sp, FontWeight.Normal, (-0.25).sp)
    val subhead = style(15.sp, 20.sp, FontWeight.Normal, (-0.2).sp)
    val footnote = style(13.sp, 18.sp, FontWeight.Normal, (-0.05).sp)
    val caption1 = style(12.sp, 16.sp, FontWeight.Normal, 0.sp)
    val caption2 = style(11.sp, 13.sp, FontWeight.Normal, 0.05.sp)
}

/** iOS system colours for the current appearance. */
@Immutable
data class Palette(
    val dark: Boolean,
    val label: Color,
    val secondary: Color,
    val tertiary: Color,
    val separator: Color,
    /** Inset-grouped card on a frosted sheet. */
    val group: Color,
    /** Control track (toggle off, slider track, segmented background). */
    val fill: Color,
    val green: Color,
    val blue: Color,
    val red: Color,
    val orange: Color,
    val yellow: Color,
) {
    companion object {
        val Dark = Palette(
            dark = true,
            label = Color.White,
            secondary = Color(0x99EBEBF5),
            tertiary = Color(0x4DEBEBF5),
            separator = Color(0x29FFFFFF),
            group = Color(0x1FFFFFFF),
            fill = Color(0x5C787880),
            green = Color(0xFF30D158),
            blue = Color(0xFF0A84FF),
            red = Color(0xFFFF453A),
            orange = Color(0xFFFF9F0A),
            yellow = Color(0xFFFFD60A),
        )
        val Light = Palette(
            dark = false,
            label = Color.Black,
            secondary = Color(0x993C3C43),
            tertiary = Color(0x4D3C3C43),
            separator = Color(0x293C3C43),
            group = Color(0x99FFFFFF),
            fill = Color(0x33787880),
            green = Color(0xFF34C759),
            blue = Color(0xFF007AFF),
            red = Color(0xFFFF3B30),
            orange = Color(0xFFFF9500),
            yellow = Color(0xFFFFCC00),
        )
    }
}

val LocalPalette = staticCompositionLocalOf { Palette.Dark }

/**
 * Crisp haptics, mapped to the newest constants the phone supports
 * (API 34+ has segment ticks and toggle on/off; older falls back).
 */
object Haptics {
    private fun perform(view: View, constant: Int) {
        view.performHapticFeedback(constant)
    }

    fun tick(view: View) = perform(
        view, if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CLOCK_TICK,
    )

    fun frequentTick(view: View) = perform(
        view,
        if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
        else HapticFeedbackConstants.TEXT_HANDLE_MOVE,
    )

    fun toggle(view: View, on: Boolean) = perform(
        view,
        if (Build.VERSION.SDK_INT >= 34) {
            if (on) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF
        } else {
            HapticFeedbackConstants.CONTEXT_CLICK
        },
    )

    fun confirm(view: View) = perform(view, HapticFeedbackConstants.CONFIRM)
    fun reject(view: View) = perform(view, HapticFeedbackConstants.REJECT)
    fun longPress(view: View) = perform(view, HapticFeedbackConstants.LONG_PRESS)
    fun dragStart(view: View) = perform(
        view, if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.DRAG_START else HapticFeedbackConstants.LONG_PRESS,
    )
    fun gestureStart(view: View) = perform(view, HapticFeedbackConstants.GESTURE_START)
    fun gestureEnd(view: View) = perform(view, HapticFeedbackConstants.GESTURE_END)
}
