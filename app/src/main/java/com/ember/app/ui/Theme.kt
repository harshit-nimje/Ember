package com.ember.app.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.core.view.WindowCompat
import android.app.Activity
import com.ember.app.R
import com.ember.app.Colour
import com.ember.app.Settings

/**
 * The palette is Still's, unchanged: near-black paper, one periwinkle accent, and ember, the colour the page
 * drifts toward as a transfer gets faster. [warm] is the paper at full heat; [ember] is the glow.
 */
@Immutable
class Palette(val paper: Color, val dense: Color, val ink: Color, val accent: Color, val warm: Color, val ember: Color) {

    /** The same page in a different accent: the orb's colour is the app's colour. */
    fun withAccent(c: Color) = Palette(paper, dense, ink, c, warm, ember)
}

private val LightPalette = Palette(
    paper = Color(0xFFF7F8FA),
    dense = Color(0xFFE9EBF0),
    ink = Color(0xFF14161B),
    accent = Color(0xFF6F80FF),
    warm = Color(0xFFF6D3BA),
    ember = Color(0xFFFF7A3D),
)
internal val DarkPalette = Palette(
    paper = Color(0xFF07080A),
    dense = Color(0xFF15171C),
    ink = Color(0xFFE8EAEE),
    accent = Color(0xFF8E9CFF),
    warm = Color(0xFF2E1409),
    ember = Color(0xFFFF8A4C),
)

val LocalPalette = staticCompositionLocalOf { LightPalette }

/** Whether the page is dark right now, after the person's choice in settings. */
val LocalDark = staticCompositionLocalOf { false }

/** Every movement in the app eases out slowly, like settling. */
val Soft = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * Fraunces, variable. SOFT rounds the corners, WONK is off so nothing gets quirky.
 * Weight is temperature: the faster a transfer runs, the heavier its numerals get.
 * Weights are cached so a number warming up never builds a typeface twice.
 */
object Type {
    private val cache = HashMap<Int, FontFamily>()

    @OptIn(ExperimentalTextApi::class)
    fun serif(weight: Int, italic: Boolean = false): FontFamily =
        cache.getOrPut(weight * 2 + if (italic) 1 else 0) {
            val settings = FontVariation.Settings(
                FontVariation.weight(weight),
                FontVariation.Setting("SOFT", 100f),
                FontVariation.Setting("WONK", 0f),
                FontVariation.Setting("opsz", 36f),
            )
            FontFamily(
                Font(
                    resId = if (italic) R.font.fraunces_italic else R.font.fraunces,
                    weight = FontWeight(weight),
                    style = if (italic) FontStyle.Italic else FontStyle.Normal,
                    variationSettings = settings,
                )
            )
        }
}

@Composable
fun EmberTheme(content: @Composable () -> Unit) {
    // The look is a choice now, not only the phone's: system, light or dark, from the sheet behind the orb.
    val dark = when (Settings.theme) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    // The accent is this phone's own orb colour, so the words match the glow. On light paper a hue at full
    // brightness is too pale to read, so it is deepened just enough to hold; on dark paper it is left alone.
    val ctx = LocalContext.current
    // Read once per screen, not once per recomposition: the colour lives in SharedPreferences.
    val orb = remember(ctx) { Color(Colour.of(ctx)) }
    val accent = if (dark) orb else lerp(orb, Color.Black, .22f)
    val p = (if (dark) DarkPalette else LightPalette).withAccent(accent)
    CompositionLocalProvider(
        LocalPalette provides p,
        LocalDark provides dark,
        LocalTextSelectionColors provides TextSelectionColors(
            handleColor = p.accent,
            backgroundColor = p.accent.copy(alpha = 0.25f),
        ),
        content = content,
    )
    SystemBars(dark)
}

/** Status and navigation bar icons that stay readable on whatever the page is right now. */
@Composable
fun SystemBars(dark: Boolean) {
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        val c = WindowCompat.getInsetsController(window, view)
        c.isAppearanceLightStatusBars = !dark
        c.isAppearanceLightNavigationBars = !dark
    }
}
