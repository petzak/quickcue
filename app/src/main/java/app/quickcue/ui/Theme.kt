package app.quickcue.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.quickcue.R

/** The three signal accents, one per live card. */
data class SignalColors(val ask: Color, val watch: Color, val truth: Color, val hairline: Color, val muted: Color)

val LocalSignals = staticCompositionLocalOf {
    SignalColors(Color(0xFFF5A623), Color(0xFFF05A5B), Color(0xFF3DD68C), Color(0xFF262D38), Color(0xFF8B94A3))
}

private val DarkSignals = SignalColors(
    ask = Color(0xFFF5A623), watch = Color(0xFFF05A5B), truth = Color(0xFF3DD68C),
    hairline = Color(0xFF262D38), muted = Color(0xFF8B94A3),
)
private val LightSignals = SignalColors(
    ask = Color(0xFFB36B00), watch = Color(0xFFC63535), truth = Color(0xFF158053),
    hairline = Color(0xFFE4DFD5), muted = Color(0xFF6B6F76),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFF5A623), onPrimary = Color(0xFF0E1116),
    secondary = Color(0xFF3DD68C), onSecondary = Color(0xFF0E1116),
    error = Color(0xFFF05A5B), onError = Color(0xFF0E1116),
    background = Color(0xFF0E1116), onBackground = Color(0xFFF3F5F8),
    surface = Color(0xFF171C24), onSurface = Color(0xFFF3F5F8),
    surfaceVariant = Color(0xFF1E242E), onSurfaceVariant = Color(0xFFB4BCC8),
    surfaceContainer = Color(0xFF171C24), surfaceContainerHigh = Color(0xFF1E242E),
    surfaceContainerHighest = Color(0xFF262D38), surfaceContainerLow = Color(0xFF12161C),
    outline = Color(0xFF3A4352), outlineVariant = Color(0xFF262D38),
    primaryContainer = Color(0xFF3A2A0A), onPrimaryContainer = Color(0xFFF5A623),
    errorContainer = Color(0xFF3A1617), onErrorContainer = Color(0xFFFFB4B4),
    secondaryContainer = Color(0xFF12301F), onSecondaryContainer = Color(0xFF3DD68C),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFFB36B00), onPrimary = Color.White,
    secondary = Color(0xFF158053), onSecondary = Color.White,
    error = Color(0xFFC63535), onError = Color.White,
    background = Color(0xFFF7F5F0), onBackground = Color(0xFF16191D),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF16191D),
    surfaceVariant = Color(0xFFF0EDE6), onSurfaceVariant = Color(0xFF4A4F57),
    surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFF0EDE6),
    surfaceContainerHighest = Color(0xFFE4DFD5), surfaceContainerLow = Color(0xFFFBFAF7),
    outline = Color(0xFFB9B2A4), outlineVariant = Color(0xFFE4DFD5),
    primaryContainer = Color(0xFFFFE9C7), onPrimaryContainer = Color(0xFF6B4000),
    errorContainer = Color(0xFFFCE1E1), onErrorContainer = Color(0xFF8C1D1D),
    secondaryContainer = Color(0xFFD8F1E5), onSecondaryContainer = Color(0xFF0C5A39),
)

@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int): FontFamily = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { w ->
        Font(res, weight = w, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight)))
    }
)

val Display = variable(R.font.space_grotesk)
val Body = variable(R.font.plus_jakarta_sans)
val Mono = variable(R.font.jetbrains_mono)

private val AppTypography = Typography().let { t ->
    Typography(
        displaySmall = t.displaySmall.copy(fontFamily = Display, fontWeight = FontWeight.Bold),
        headlineMedium = t.headlineMedium.copy(fontFamily = Display, fontWeight = FontWeight.Bold),
        headlineSmall = t.headlineSmall.copy(fontFamily = Display, fontWeight = FontWeight.SemiBold),
        titleLarge = t.titleLarge.copy(fontFamily = Display, fontWeight = FontWeight.SemiBold),
        titleMedium = t.titleMedium.copy(fontFamily = Display, fontWeight = FontWeight.SemiBold),
        titleSmall = t.titleSmall.copy(fontFamily = Display, fontWeight = FontWeight.SemiBold),
        bodyLarge = t.bodyLarge.copy(fontFamily = Body),
        bodyMedium = t.bodyMedium.copy(fontFamily = Body),
        bodySmall = t.bodySmall.copy(fontFamily = Body),
        labelLarge = t.labelLarge.copy(fontFamily = Body, fontWeight = FontWeight.SemiBold),
        labelMedium = t.labelMedium.copy(fontFamily = Mono),
        labelSmall = t.labelSmall.copy(fontFamily = Mono),
    )
}

val MonoLabel = TextStyle(fontFamily = Mono, fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.5.sp)

@Composable
fun isDark(themeMode: String): Boolean = when (themeMode) {
    "DARK" -> true
    "LIGHT" -> false
    else -> isSystemInDarkTheme()
}

@Composable
fun QuickCueTheme(themeMode: String, content: @Composable () -> Unit) {
    val dark = isDark(themeMode)
    CompositionLocalProvider(LocalSignals provides if (dark) DarkSignals else LightSignals) {
        MaterialTheme(
            colorScheme = if (dark) DarkColors else LightColors,
            typography = AppTypography,
            content = content,
        )
    }
}
