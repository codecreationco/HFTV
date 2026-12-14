package com.hftv.tv.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Typography
import androidx.tv.material3.darkColorScheme
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.hftv.tv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.MaterialTheme as M3Theme
import androidx.compose.material3.Typography as M3Typography
import androidx.compose.material3.darkColorScheme as m3Dark

// Soft ivory on near-black. Colour comes from the artwork (see [Ambient]), not from the interface.
val Ink = Color(0xFFF4F1EC)
val Soft = Ink.copy(alpha = 0.62f)
val Faint = Ink.copy(alpha = 0.38f)
val Ivory = Color(0xFFE9E3D8)
val Base = Color(0xFF0D0E11)
val OnInk = Color(0xFF15161A)

/** IBM Plex Sans Arabic (OFL): light for long text, medium for emphasis, bold for the HFTV mark. */
val Plex = FontFamily(
    Font(R.font.plex_light, FontWeight.Light),
    Font(R.font.plex_regular, FontWeight.Normal),
    Font(R.font.plex_medium, FontWeight.Medium),
    Font(R.font.plex_medium, FontWeight.SemiBold),
    Font(R.font.plex_bold, FontWeight.Bold),
)

/** Accent for progress bars and small marks: follows the artwork on screen. */
val LocalGlow = compositionLocalOf { Ivory }

private fun TextStyle.plex() = copy(fontFamily = Plex)

private fun tvType(t: Typography = Typography()) = Typography(
    displayLarge = t.displayLarge.plex(), displayMedium = t.displayMedium.plex(), displaySmall = t.displaySmall.plex(),
    headlineLarge = t.headlineLarge.plex(), headlineMedium = t.headlineMedium.plex(), headlineSmall = t.headlineSmall.plex(),
    titleLarge = t.titleLarge.plex(), titleMedium = t.titleMedium.plex(), titleSmall = t.titleSmall.plex(),
    bodyLarge = t.bodyLarge.plex(), bodyMedium = t.bodyMedium.plex(), bodySmall = t.bodySmall.plex(),
    labelLarge = t.labelLarge.plex(), labelMedium = t.labelMedium.plex(), labelSmall = t.labelSmall.plex(),
)

private fun m3Type(t: M3Typography = M3Typography()) = M3Typography(
    displayLarge = t.displayLarge.plex(), displayMedium = t.displayMedium.plex(), displaySmall = t.displaySmall.plex(),
    headlineLarge = t.headlineLarge.plex(), headlineMedium = t.headlineMedium.plex(), headlineSmall = t.headlineSmall.plex(),
    titleLarge = t.titleLarge.plex(), titleMedium = t.titleMedium.plex(), titleSmall = t.titleSmall.plex(),
    bodyLarge = t.bodyLarge.plex(), bodyMedium = t.bodyMedium.plex(), bodySmall = t.bodySmall.plex(),
    labelLarge = t.labelLarge.plex(), labelMedium = t.labelMedium.plex(), labelSmall = t.labelSmall.plex(),
)

@Composable
fun HftvTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Ivory, onPrimary = OnInk, background = Base, surface = Color(0xFF1A1B20),
            onSurface = Ink, onBackground = Ink,
        ),
        typography = tvType(),
    ) {
        M3Theme(
            colorScheme = m3Dark(primary = Ivory, onPrimary = OnInk, background = Base, surface = Color(0xFF1A1B20)),
            typography = m3Type(),
        ) {
            // Arabic interface: right-to-left. tv-material Text is black outside a Surface, so set ink here.
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalContentColor provides Ink,
            ) { content() }
        }
    }
}

/** The colours of a piece of artwork, used to tint the whole screen softly. */
data class Ambient(val base: Color, val glow: Color) {
    companion object {
        val Default = Ambient(Base, Ivory)
        private val cache = HashMap<String, Ambient>()

        /** Average colour of the image, pushed very dark for the background and light for the accent. */
        suspend fun of(context: Context, url: String): Ambient {
            cache[url]?.let { return it }
            val req = ImageRequest.Builder(context).data(url).size(32, 18).allowHardware(false).build()
            val res = SingletonImageLoader.get(context).execute(req) as? SuccessResult ?: return Default
            val a = withContext(Dispatchers.Default) { average(res.image.toBitmap()) }
            cache[url] = a
            return a
        }

        private fun average(bmp: Bitmap): Ambient {
            val w = bmp.width.coerceAtMost(32)
            val h = bmp.height.coerceAtMost(18)
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            var r = 0f; var g = 0f; var b = 0f
            for (p in px) { r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF }
            val n = px.size.coerceAtLeast(1) * 255f
            r /= n; g /= n; b /= n
            fun mix(x: Float, y: Float, t: Float) = x + (y - x) * t
            val base = Color(mix(r, 0.043f, 0.86f), mix(g, 0.047f, 0.86f), mix(b, 0.059f, 0.86f))
            val l = (r + g + b) / 3f
            fun lift(v: Float) = mix(l + (v - l) * 0.45f, 0.933f, 0.62f).coerceIn(0f, 1f)
            return Ambient(base, Color(lift(r), lift(g), lift(b)))
        }
    }
}
