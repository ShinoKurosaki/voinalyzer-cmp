package app.voinalyzer.cmp.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Voinalyzer Material 3 Design Tokens:
 * Low-saturation cool slate-gray palette (Morandi neutral-slate, not flat black/white)
 * paired with crisp, compact small corner radii (4dp - 10dp).
 */
object VoinalyzerTokens {
    // Low-saturation cool slate surfaces
    val SurfaceLowest = Color(0xFF0E1115)
    val Surface = Color(0xFF13161B)
    val SurfaceLow = Color(0xFF181C22)
    val SurfaceContainer = Color(0xFF1E232B)
    val SurfaceHigh = Color(0xFF262C36)
    val SurfaceHighest = Color(0xFF303744)

    // Ink / On-surface
    val OnSurface = Color(0xFFE3E7ED)
    val OnSurfaceVariant = Color(0xFF94A0B2)
    val Outline = Color(0xFF4B5464)
    val OutlineVariant = Color(0xFF323946)

    // Low-saturation functional accents (slate-blue primary, muted mauve secondary, sage ok, amber warn, coral risk)
    val Primary = Color(0xFF9CB4CC)
    val OnPrimary = Color(0xFF131A22)
    val PrimaryContainer = Color(0xFF2B3746)
    val OnPrimaryContainer = Color(0xFFDAE5F2)

    val Secondary = Color(0xFFBFA5B8)
    val OnSecondary = Color(0xFF241922)
    val SecondaryContainer = Color(0xFF3A3038)
    val OnSecondaryContainer = Color(0xFFE8DCE5)

    val Tertiary = Color(0xFF86BA9B)
    val OnTertiary = Color(0xFF12261C)
    val TertiaryContainer = Color(0xFF23382C)
    val OnTertiaryContainer = Color(0xFFCDE6D6)

    val Warn = Color(0xFFD6BC88)
    val WarnContainer = Color(0xFF383123)

    val Error = Color(0xFFD68F8F)
    val OnError = Color(0xFF2C1414)
    val ErrorContainer = Color(0xFF3D2527)
    val OnErrorContainer = Color(0xFFF2D6D6)
}

private val VoinalyzerColorScheme = darkColorScheme(
    primary = VoinalyzerTokens.Primary,
    onPrimary = VoinalyzerTokens.OnPrimary,
    primaryContainer = VoinalyzerTokens.PrimaryContainer,
    onPrimaryContainer = VoinalyzerTokens.OnPrimaryContainer,
    secondary = VoinalyzerTokens.Secondary,
    onSecondary = VoinalyzerTokens.OnSecondary,
    secondaryContainer = VoinalyzerTokens.SecondaryContainer,
    onSecondaryContainer = VoinalyzerTokens.OnSecondaryContainer,
    tertiary = VoinalyzerTokens.Tertiary,
    onTertiary = VoinalyzerTokens.OnTertiary,
    tertiaryContainer = VoinalyzerTokens.TertiaryContainer,
    onTertiaryContainer = VoinalyzerTokens.OnTertiaryContainer,
    background = VoinalyzerTokens.Surface,
    onBackground = VoinalyzerTokens.OnSurface,
    surface = VoinalyzerTokens.Surface,
    onSurface = VoinalyzerTokens.OnSurface,
    surfaceVariant = VoinalyzerTokens.SurfaceContainer,
    onSurfaceVariant = VoinalyzerTokens.OnSurfaceVariant,
    surfaceContainerLowest = VoinalyzerTokens.SurfaceLowest,
    surfaceContainerLow = VoinalyzerTokens.SurfaceLow,
    surfaceContainer = VoinalyzerTokens.SurfaceContainer,
    surfaceContainerHigh = VoinalyzerTokens.SurfaceHigh,
    surfaceContainerHighest = VoinalyzerTokens.SurfaceHighest,
    outline = VoinalyzerTokens.Outline,
    outlineVariant = VoinalyzerTokens.OutlineVariant,
    error = VoinalyzerTokens.Error,
    onError = VoinalyzerTokens.OnError,
    errorContainer = VoinalyzerTokens.ErrorContainer,
    onErrorContainer = VoinalyzerTokens.OnErrorContainer,
)

private val VoinalyzerShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(10.dp),
)

private val VoinalyzerTypography = Typography(
    titleLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleMedium = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp),
    titleSmall = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
    bodyLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 20.sp),
    bodyMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal, lineHeight = 19.sp),
    bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun VoinalyzerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VoinalyzerColorScheme,
        shapes = VoinalyzerShapes,
        typography = VoinalyzerTypography,
        content = content,
    )
}
