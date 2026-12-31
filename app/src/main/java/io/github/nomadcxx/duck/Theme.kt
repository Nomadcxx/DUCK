package io.github.nomadcxx.duck

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** NZBduck's palette, the same values as its web page (web/src/styles.css). Gold means "needs you" and is never used for progress. */
data class Palette(
    val bg: Color, val low: Color, val surface: Color, val high: Color, val top: Color,
    val text: Color, val text2: Color, val line: Color,
    val orange: Color, val onOrange: Color, val tint: Color, val onTint: Color,
    val gold: Color, val goldBg: Color, val onGold: Color,
    val download: Color, val unpack: Color, val library: Color, val bad: Color, val badText: Color,
    val outline: Color, val lowest: Color, val badBg: Color, val unpackBg: Color, val onUnpack: Color, val wordmark: Color,
    /** Darker in the light theme than the fills, so small text stays readable. */
    val badInk: Color, val orangeInk: Color, val goodInk: Color,
)

val Obsidian = Palette(
    Color(0xFF111318), Color(0xFF171A21), Color(0xFF1C2028), Color(0xFF252A34), Color(0xFF2F3642),
    Color(0xFFF1F4F9), Color(0xFFA5B0C1), Color(0x14E2E8F0),
    Color(0xFFF97316), Color(0xFF0D0F12), Color(0xFF4A230B), Color(0xFFFFDCC5),
    Color(0xFFFFD21F), Color(0xFF332A10), Color(0xFFFEF08A),
    Color(0xFF67D1FF), Color(0xFFC4B5FD), Color(0xFF34D399), Color(0xFFF87171), Color(0xFFFECACA),
    outline = Color(0xFF66748A), lowest = Color(0xFF0C0E12), badBg = Color(0xFF3B171B), unpackBg = Color(0xFF281F42), onUnpack = Color(0xFFE5DCFF), wordmark = Color(0xFFF97316),
    badInk = Color(0xFFF87171), orangeInk = Color(0xFFFB923C), goodInk = Color(0xFF34D399),
)
private val Daylight = Palette(
    Color(0xFFFAF8F3), Color(0xFFF4F0E8), Color(0xFFEEE9DF), Color(0xFFE6E0D3), Color(0xFFDCD5C5),
    Color(0xFF14171C), Color(0xFF434E60), Color(0x1714171C),
    Color(0xFFC2410C), Color.White, Color(0xFFFFDDC7), Color(0xFF431407),
    Color(0xFFB45309), Color(0xFFFEF0C7), Color(0xFF663506),
    Color(0xFF0284C7), Color(0xFF7C3AED), Color(0xFF059669), Color(0xFFDC2626), Color(0xFF7F1D1D),
    outline = Color(0xFF6C798E), lowest = Color.White, badBg = Color(0xFFFDE2E2), unpackBg = Color(0xFFEBE3FF), onUnpack = Color(0xFF3B1882), wordmark = Color(0xFFEA580C),
    badInk = Color(0xFFB91C1C), orangeInk = Color(0xFF9A3412), goodInk = Color(0xFF064E3B),
)

val LocalPalette = staticCompositionLocalOf { Obsidian }

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val Inter = FontFamily(listOf(400, 500, 600, 700, 800).map {
    Font(R.font.inter, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
})
val Mono = FontFamily(Font(R.font.jetbrains_mono))

object Type {
    private fun style(size: Int, line: Int, weight: Int, tracking: Double = 0.0) =
        TextStyle(fontFamily = Inter, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight), letterSpacing = tracking.em, fontFeatureSettings = "tnum")
    val speed = style(40, 42, 700, -0.045)
    val heading = style(24, 30, 700, -0.025)
    val wordmark = style(22, 26, 800, -0.03)
    val title = style(16, 21, 600, -0.01)
    val section = style(15, 20, 700)
    val body = style(15, 21, 400)
    val label = style(15, 20, 700)
    val small = style(13, 18, 400)
    val tab = style(12, 16, 600)
}

/** NZBduck's Material 3 corners. */
private val Corners = Shapes(RoundedCornerShape(8.dp), RoundedCornerShape(12.dp), RoundedCornerShape(16.dp), RoundedCornerShape(24.dp), RoundedCornerShape(28.dp))

@Composable
fun DuckTheme(choice: String = "system", content: @Composable () -> Unit) {
    val p = if (choice == "dark" || choice != "light" && isSystemInDarkTheme()) Obsidian else Daylight
    // Every Material role is set, so no component falls back to Google's purple.
    val scheme = ColorScheme(
        primary = p.orange, onPrimary = p.onOrange, primaryContainer = p.tint, onPrimaryContainer = p.onTint, inversePrimary = if (p === Obsidian) Daylight.orange else Obsidian.orange,
        secondary = p.gold, onSecondary = if (p === Obsidian) p.onOrange else Color.White, secondaryContainer = p.tint, onSecondaryContainer = p.onTint,
        tertiary = p.unpack, onTertiary = if (p === Obsidian) p.onOrange else Color.White, tertiaryContainer = p.unpackBg, onTertiaryContainer = p.onUnpack,
        background = p.bg, onBackground = p.text, surface = p.bg, onSurface = p.text, surfaceVariant = p.high, onSurfaceVariant = p.text2, surfaceTint = p.orange,
        inverseSurface = p.text, inverseOnSurface = p.bg, error = p.bad, onError = if (p === Obsidian) p.onOrange else Color.White, errorContainer = p.badBg, onErrorContainer = p.badText,
        outline = p.outline, outlineVariant = p.line, scrim = Color.Black, surfaceBright = p.top, surfaceDim = p.bg,
        surfaceContainerLowest = p.lowest, surfaceContainerLow = p.low, surfaceContainer = p.surface, surfaceContainerHigh = p.high, surfaceContainerHighest = p.top,
    )
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(scheme, Corners, Typography(headlineMedium = Type.heading, headlineSmall = Type.heading, titleLarge = Type.heading, titleMedium = Type.title, titleSmall = Type.section, bodyLarge = Type.body, bodyMedium = Type.body, bodySmall = Type.small, labelLarge = Type.label, labelMedium = Type.tab, labelSmall = Type.tab), content = content)
    }
}

/** DUCK's own line icons, drawn on a 24-unit grid. */
object Icons {
    private fun icon(d: String) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(addPathNodes(d), stroke = SolidColor(Color.Black), strokeLineWidth = 2.1f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()
    val up = icon("M6 14l6-6 6 6")
    val down = icon("M6 10l6 6 6-6")
    val grip = icon("M5 9h14M5 15h14")
    val next = icon("M10 6l6 6-6 6")
    val tune = icon("M4 7h10M18 7h2M4 17h4M12 17h8M16 5v4M10 15v4")
    val copy = icon("M8 8h11v12H8zM5 16V4h11")
    val now = icon("M4 14l4-5 4 4 7-8M4 20h16")
    val usenet = icon("M12 4v11M7.5 10.5L12 15l4.5-4.5M5 19h14")
    val torrents = icon("M6 5v7a6 6 0 0 0 12 0V5M6 9h3M15 9h3")
    val activity = icon("M12 7v5l3 2M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0z")
    val services = icon("M4 5h16v5H4zM4 14h16v5H4zM8 7.5h.01M8 16.5h.01")
    val plus = icon("M12 5v14M5 12h14")
    val pause = icon("M9 6v12M15 6v12")
    val play = icon("M8 5l11 7-11 7z")
    val lock = icon("M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3")
    val top = icon("M12 20V8M6 13l6-6 6 6M5 4h14")
    val flag = icon("M6 21V4h11l-2 4 2 4H6")
    val tag = icon("M4 12V4h8l8 8-8 8z")
    val pen = icon("M5 19l1-4L16 5l3 3L9 18z")
    val bin = icon("M5 7h14M9 7V4h6v3M7 7l1 13h8l1-13")
    val check = icon("M6 12.5l4 4 8-9")
    val cross = icon("M7 7l10 10M17 7L7 17")
    val back = icon("M14 6l-6 6 6 6")
    val warn = icon("M12 4l9 16H3zM12 10v4M12 17h.01")
    val more = icon("M12 6h.01M12 12h.01M12 18h.01")
    val retry = icon("M5 12a7 7 0 1 1 2 5M5 18v-5h5")
    val home = icon("M4 11l8-7 8 7v9h-5v-6H9v6H4z")
    val search = icon("M16 16l4.5 4.5M18 11a7 7 0 1 1-14 0 7 7 0 0 1 14 0z")
    val eye = icon("M3 12c3-5 6-7 9-7s6 2 9 7c-3 5-6 7-9 7s-6-2-9-7zM14.5 12a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0z")
    val list = icon("M9 6h11M9 12h11M9 18h11M4.5 6h.01M4.5 12h.01M4.5 18h.01")
    val film = icon("M4 5h16v14H4zM8 5v14M16 5v14M4 12h4M16 12h4")
    val tv = icon("M4 8h16v11H4zM8 4l4 4 4-4")
    val book = icon("M5 4h12a2 2 0 0 1 2 2v14H7a2 2 0 0 1-2-2zM9 8h6")
    val audio = icon("M9 18V6l10-2v12M9 18a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0zM19 16a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0z")
    val box = icon("M4 8l8-4 8 4v8l-8 4-8-4zM4 8l8 4 8-4M12 12v8")
    val bell = icon("M18 8a6 6 0 0 0-12 0c0 7-3 9-3 9h18s-3-2-3-9M13.73 21a2 2 0 0 1-3.46 0")
    val calendar = icon("M4 7h16v13H4zM8 4v4M16 4v4M4 11h16")
    val archive = icon("M3 5h18v4H3zM5 9v10h14V9M10 13h4")
}
