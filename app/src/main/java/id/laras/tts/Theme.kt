package id.laras.tts

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Warna merek Laras: ungu lembut + teal. */
val LarasIndigo = Color(0xFF5946E0)
val LarasIndigoDeep = Color(0xFF3B2CB8)
val LarasTeal = Color(0xFF0FB5A8)
val LarasCoral = Color(0xFFFF7A59)

val LarasGradient = listOf(Color(0xFF6D5BFF), Color(0xFF5A4CE8), Color(0xFF0FB5A8))

private val LightColors = lightColorScheme(
    primary = LarasIndigo,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE7E2FF),
    onPrimaryContainer = Color(0xFF1B124F),
    secondary = Color(0xFF0E9E94),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD6F6F2),
    onSecondaryContainer = Color(0xFF00312D),
    tertiary = Color(0xFFE85F3E),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE3DB),
    onTertiaryContainer = Color(0xFF3F1206),
    background = Color(0xFFF7F5FE),
    onBackground = Color(0xFF17142B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF17142B),
    surfaceVariant = Color(0xFFEFEBFB),
    onSurfaceVariant = Color(0xFF5C5675),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFF3F0FC),
    outline = Color(0xFFD8D2EC),
    outlineVariant = Color(0xFFE8E4F5),
    error = Color(0xFFC93B2E),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD5),
    onErrorContainer = Color(0xFF410300),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFC0B4FF),
    onPrimary = Color(0xFF241B63),
    primaryContainer = Color(0xFF3A2E86),
    onPrimaryContainer = Color(0xFFE7E2FF),
    secondary = Color(0xFF6FE4D8),
    onSecondary = Color(0xFF003733),
    secondaryContainer = Color(0xFF00514B),
    onSecondaryContainer = Color(0xFFC9FBF4),
    tertiary = Color(0xFFFFB39E),
    onTertiary = Color(0xFF5B1B08),
    tertiaryContainer = Color(0xFF7C3120),
    onTertiaryContainer = Color(0xFFFFDAD0),
    background = Color(0xFF0E0C18),
    onBackground = Color(0xFFEDE9FA),
    surface = Color(0xFF171327),
    onSurface = Color(0xFFEDE9FA),
    surfaceVariant = Color(0xFF231E38),
    onSurfaceVariant = Color(0xFFB4AECB),
    surfaceContainer = Color(0xFF171327),
    surfaceContainerHigh = Color(0xFF201B33),
    outline = Color(0xFF3D3754),
    outlineVariant = Color(0xFF2A2540),
    error = Color(0xFFFFB4A8),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD5),
)

private val LarasShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private val LarasTypography = Typography().copy(
    headlineLarge = TextStyle(
        fontSize = 32.sp,
        lineHeight = 38.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.6).sp,
    ),
    headlineMedium = TextStyle(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 21.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.2.sp,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.6.sp,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.8.sp,
    ),
)

@Composable
fun LarasTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        shapes = LarasShapes,
        typography = LarasTypography,
        content = content,
    )
}
