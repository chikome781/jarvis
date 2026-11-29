package ai.jarvis.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF8AB4FF),
    onPrimary = Color(0xFF06111F),
    primaryContainer = Color(0xFF2A3A63),
    onPrimaryContainer = Color(0xFFDCE6FF),
    secondary = ArcCyan,
    onSecondary = Color(0xFF00201C),
    secondaryContainer = Color(0xFF16323A),
    onSecondaryContainer = Color(0xFFB8F2EA),
    tertiary = ArcAmber,
    error = ArcRed,
    errorContainer = Color(0xFF4A1D1D),
    onErrorContainer = Color(0xFFFFD9D9),
    tertiaryContainer = Color(0xFF3A2E14),
    onTertiaryContainer = Color(0xFFFFE2B0),
    background = Color(0xFF0F1115),
    onBackground = Color(0xFFE8EAED),
    surface = Color(0xFF15171C),
    onSurface = Color(0xFFE8EAED),
    surfaceVariant = Color(0xFF1F2229),
    onSurfaceVariant = Color(0xFF9AA0A6),
    outline = Color(0xFF3C4043),
    outlineVariant = Color(0xFF2A2D33),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF2F6FD0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E4FF),
    onPrimaryContainer = Color(0xFF0A2748),
    secondary = Color(0xFF0E7C70),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFB8F2EA),
    onSecondaryContainer = Color(0xFF00201C),
    tertiary = Color(0xFF9A6200),
    error = Color(0xFFB3261E),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = DayBase,
    onBackground = Color(0xFF11151A),
    surface = DaySurface,
    onSurface = Color(0xFF11151A),
    surfaceVariant = DaySurfaceVariant,
    onSurfaceVariant = Color(0xFF44505F),
)

@Composable
fun JarvisTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        typography = JarvisTypography,
        content = content,
    )
}
