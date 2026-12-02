package ai.jarvis.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkScheme = darkColorScheme(
    primary = ArcCyan,
    onPrimary = Color(0xFF00141A),
    primaryContainer = Color(0xFF12233E),
    onPrimaryContainer = Color(0xFFDCEBFF),
    secondary = ArcBlue,
    onSecondary = Color(0xFF031526),
    secondaryContainer = Color(0xFF0C2233),
    onSecondaryContainer = Color(0xFFC2E8FF),
    tertiary = ArcAmber,
    error = ArcRed,
    errorContainer = Color(0xFF281115),
    onErrorContainer = Color(0xFFFFD6D9),
    tertiaryContainer = Color(0xFF261E0F),
    onTertiaryContainer = Color(0xFFFFE5B8),
    background = NightBase,
    onBackground = Color(0xFFF2F6FC),
    surface = NightSurface,
    onSurface = Color(0xFFF2F6FC),
    surfaceVariant = NightSurfaceVariant,
    onSurfaceVariant = Color(0xFF8C97AB),
    outline = NightOutline,
    outlineVariant = NightOutlineSubtle,
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF0284C7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF0F2557),
    secondary = Color(0xFF0D9488),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCFBF1),
    onSecondaryContainer = Color(0xFF042F2E),
    tertiary = Color(0xFFB45309),
    error = Color(0xFFDC2626),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF450A0A),
    tertiaryContainer = Color(0xFFFEF3C7),
    onTertiaryContainer = Color(0xFF451A03),
    background = DayBase,
    onBackground = Color(0xFF0F172A),
    surface = DaySurface,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = DaySurfaceVariant,
    onSurfaceVariant = Color(0xFF526075),
    outline = DayOutline,
    outlineVariant = DayOutlineSubtle,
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
