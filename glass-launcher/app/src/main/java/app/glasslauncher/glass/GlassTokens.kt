package app.glasslauncher.glass

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Where a piece of glass sits in the hierarchy (Apple's rule: full lensing
 * only on the functional layer, never lens-on-lens).
 */
enum class GlassStyle {
    /** Full Liquid Glass: controls, dock, icons, buttons, platters. */
    Regular,
    /** Tint + specular, almost no refraction: controls inside a glass platter. */
    Lite,
    /** No lensing, heavy frost: big content surfaces (sheets, drawer). */
    Frosted,
}

/**
 * Every shader parameter is derived from one user slider ([look]: 0 = most
 * clear, 1 = most tinted), the appearance and two accessibility switches.
 * Nothing here depends on battery, thermal or refresh-rate state.
 */
@Immutable
data class GlassTokens(
    val look: Float,
    val dark: Boolean,
    val reduceTransparency: Boolean,
    val increaseContrast: Boolean,
    val blurDp: Float,
    val frost: Float,
    val tintAmount: Float,
    val tintColor: Color,
    val saturation: Float,
    val lift: Float,
    val refractDp: Float,
    val dispersion: Float,
    val specular: Float,
    val edgeDark: Float,
    val shadowAlpha: Float,
    val shadowYDp: Float,
    val shadowBlurDp: Float,
    val magnify: Float,
    val adaptive: Float,
    val outline: Float,
) {
    fun material(style: GlassStyle, parent: GlassStyle = GlassStyle.Regular): GlassMaterial {
        val base = GlassMaterial(
            blurDp = blurDp, frost = frost, tintAmount = tintAmount, tintColor = tintColor,
            saturation = saturation, lift = lift, refractDp = refractDp, dispersion = dispersion,
            specular = specular, edgeDark = edgeDark, shadowAlpha = shadowAlpha, shadowYDp = shadowYDp,
            shadowBlurDp = shadowBlurDp, magnify = magnify, adaptive = adaptive, outline = outline,
        )
        val frosted = base.copy(
            blurDp = maxOf(blurDp, 22f),
            frost = maxOf(frost, 0.94f),
            tintAmount = (tintAmount + if (dark) 0.16f else 0.18f).coerceAtMost(0.92f),
            saturation = saturation + 0.12f,
            refractDp = 0f, dispersion = 0f, magnify = 0f,
            specular = specular * 0.6f,
            shadowAlpha = 0f,
        )
        return when (style) {
            GlassStyle.Regular -> base
            GlassStyle.Frosted -> frosted
            GlassStyle.Lite -> {
                val host = if (parent == GlassStyle.Frosted) frosted else base
                host.copy(
                    refractDp = refractDp * 0.25f, dispersion = 0f, magnify = 0f,
                    tintAmount = (host.tintAmount + 0.05f).coerceAtMost(0.95f),
                    specular = specular * 0.8f,
                    shadowAlpha = 0f,
                )
            }
        }
    }

    companion object {
        private fun stops(t: Float, a: Float, b: Float, c: Float): Float =
            if (t <= 0.45f) a + (b - a) * (t / 0.45f) else b + (c - b) * ((t - 0.45f) / 0.55f)

        fun derive(look: Float, dark: Boolean, reduceTransparency: Boolean, increaseContrast: Boolean): GlassTokens {
            val t = look.coerceIn(0f, 1f)
            var tokens = GlassTokens(
                look = t,
                dark = dark,
                reduceTransparency = reduceTransparency,
                increaseContrast = increaseContrast,
                blurDp = stops(t, 2f, 10f, 24f),
                frost = stops(t, 0.10f, 0.55f, 0.90f),
                tintAmount = if (dark) stops(t, 0.06f, 0.22f, 0.55f) else stops(t, 0.08f, 0.28f, 0.65f),
                tintColor = if (dark) Color(0.10f, 0.10f, 0.11f) else Color(0.97f, 0.97f, 0.98f),
                saturation = stops(t, 1.40f, 1.30f, 1.10f),
                lift = stops(t, 0.03f, 0.02f, 0f),
                refractDp = stops(t, 9f, 8f, 5.5f),
                dispersion = stops(t, 0.06f, 0.04f, 0.02f),
                specular = stops(t, 0.65f, 0.55f, 0.45f) * if (dark) 1f else 0.85f,
                edgeDark = stops(t, 0.25f, 0.30f, 0.35f),
                shadowAlpha = stops(t, 0.18f, 0.18f, 0.22f),
                shadowYDp = 4f,
                shadowBlurDp = 16f,
                magnify = 0.02f,
                adaptive = if (dark) 0.25f else 0f,
                outline = 0f,
            )
            if (reduceTransparency) {
                tokens = tokens.copy(
                    blurDp = 24f, frost = 1f, tintAmount = if (dark) 0.78f else 0.82f,
                    refractDp = 0f, dispersion = 0f, magnify = 0f, saturation = 1f,
                )
            }
            if (increaseContrast) {
                tokens = tokens.copy(
                    edgeDark = (tokens.edgeDark + 0.35f).coerceAtMost(0.9f),
                    tintAmount = (tokens.tintAmount + 0.12f).coerceAtMost(0.95f),
                    outline = 0.55f,
                )
            }
            return tokens
        }

        val Default = derive(0.45f, dark = true, reduceTransparency = false, increaseContrast = false)
    }
}

@Immutable
data class GlassMaterial(
    val blurDp: Float,
    val frost: Float,
    val tintAmount: Float,
    val tintColor: Color,
    val saturation: Float,
    val lift: Float,
    val refractDp: Float,
    val dispersion: Float,
    val specular: Float,
    val edgeDark: Float,
    val shadowAlpha: Float,
    val shadowYDp: Float,
    val shadowBlurDp: Float,
    val magnify: Float,
    val adaptive: Float,
    val outline: Float,
)
