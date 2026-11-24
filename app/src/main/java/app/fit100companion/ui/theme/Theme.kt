package app.fit100companion.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Our own palette: deep pine green with a warm amber accent.
private val Pine = Color(0xFF0F5C52)
private val PineLight = Color(0xFF7FD3C4)
private val Amber = Color(0xFFB7791F)
private val AmberLight = Color(0xFFF2B84B)

private val LightColors = lightColorScheme(
    primary = Pine,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCBEDE6),
    onPrimaryContainer = Color(0xFF00201C),
    secondary = Amber,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE2B6),
    onSecondaryContainer = Color(0xFF2B1800),
    background = Color(0xFFF7F8F6),
    onBackground = Color(0xFF191C1B),
    surface = Color(0xFFF7F8F6),
    onSurface = Color(0xFF191C1B),
    surfaceVariant = Color(0xFFDDE4E1),
    onSurfaceVariant = Color(0xFF414946),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F4F2),
    surfaceContainer = Color(0xFFEBEFEC),
    surfaceContainerHigh = Color(0xFFE5E9E7),
    surfaceContainerHighest = Color(0xFFDFE4E1),
    outline = Color(0xFF717976),
    outlineVariant = Color(0xFFC1C9C5),
    tertiary = Color(0xFF4B5C92),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDCE1FF),
    onTertiaryContainer = Color(0xFF02174B),
)

private val DarkColors = darkColorScheme(
    primary = PineLight,
    onPrimary = Color(0xFF00382F),
    primaryContainer = Color(0xFF005045),
    onPrimaryContainer = Color(0xFFCBEDE6),
    secondary = AmberLight,
    onSecondary = Color(0xFF462A00),
    secondaryContainer = Color(0xFF643F00),
    onSecondaryContainer = Color(0xFFFFE2B6),
    background = Color(0xFF101413),
    onBackground = Color(0xFFE0E3E1),
    surface = Color(0xFF101413),
    onSurface = Color(0xFFE0E3E1),
    surfaceVariant = Color(0xFF3F4946),
    onSurfaceVariant = Color(0xFFBEC9C5),
    // Cards use the lowest container; in the dark theme it sits slightly above the background.
    surfaceContainerLowest = Color(0xFF1A1F1D),
    surfaceContainerLow = Color(0xFF1D2220),
    surfaceContainer = Color(0xFF212624),
    surfaceContainerHigh = Color(0xFF2B302E),
    surfaceContainerHighest = Color(0xFF363B39),
    outline = Color(0xFF89938F),
    outlineVariant = Color(0xFF3F4946),
    tertiary = Color(0xFFB5C4FF),
    onTertiary = Color(0xFF1B2D61),
    tertiaryContainer = Color(0xFF334478),
    onTertiaryContainer = Color(0xFFDCE1FF),
)

/** Colours beyond Material's roles: one per data series and heart-rate zone. */
@Immutable
data class DataColors(
    val heartRate: Color,
    val pace: Color,
    val cadence: Color,
    val speed: Color,
    val steps: Color,
    val calories: Color,
    val distance: Color,
    val activeTime: Color,
    val sleep: Color,
    val stress: Color,
    val spo2: Color,
    val track: Color,
    val trackHighlight: Color,
    /** Heart-rate zones from warm-up to maximum. */
    val zones: List<Color>,
    /** Sleep stages: deep, light, REM, awake. */
    val sleepStages: List<Color>,
)

private val LightData = DataColors(
    heartRate = Color(0xFFD1495B),
    pace = Color(0xFF0F7A6C),
    cadence = Color(0xFFB7791F),
    speed = Color(0xFF4B5C92),
    steps = Color(0xFF0F7A6C),
    calories = Color(0xFFE07A2E),
    distance = Color(0xFF4B6FB5),
    activeTime = Color(0xFFB7791F),
    sleep = Color(0xFF6A5ACD),
    stress = Color(0xFFC0567A),
    spo2 = Color(0xFF2E86AB),
    track = Color(0xFF0F5C52),
    trackHighlight = Color(0xFFE07A2E),
    zones = listOf(Color(0xFF8FA3AD), Color(0xFF4FA3A5), Color(0xFF6DAA45), Color(0xFFE59A2F), Color(0xFFD1495B)),
    sleepStages = listOf(Color(0xFF3D3A8C), Color(0xFF8A84E2), Color(0xFF4FA3C7), Color(0xFFE2B76A)),
)

private val DarkData = DataColors(
    heartRate = Color(0xFFFF7A8A),
    pace = Color(0xFF6FD6C3),
    cadence = Color(0xFFF2B84B),
    speed = Color(0xFFA9B8FF),
    steps = Color(0xFF6FD6C3),
    calories = Color(0xFFFFA266),
    distance = Color(0xFF8DB0FF),
    activeTime = Color(0xFFF2B84B),
    sleep = Color(0xFFA99BFF),
    stress = Color(0xFFF08DB0),
    spo2 = Color(0xFF6CC4E8),
    track = Color(0xFF0F5C52),
    trackHighlight = Color(0xFFE07A2E),
    zones = listOf(Color(0xFF9DB0BA), Color(0xFF63C2C4), Color(0xFF8CCB5E), Color(0xFFF2B25A), Color(0xFFFF7A8A)),
    sleepStages = listOf(Color(0xFF7B74E8), Color(0xFFB3ADF5), Color(0xFF7CC8E8), Color(0xFFF2CF8A)),
)

val LocalDataColors = staticCompositionLocalOf { LightData }

private val AppTypography = Typography(
    displaySmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 34.sp, lineHeight = 40.sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 36.sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 16.sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 34.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
)

@Composable
fun Fit100CompanionTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalDataColors provides if (darkTheme) DarkData else LightData) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = AppTypography,
            content = content,
        )
    }
}

/** Shortcut to the data colours of the current theme. */
object AppTheme {
    val data: DataColors
        @Composable get() = LocalDataColors.current
}
