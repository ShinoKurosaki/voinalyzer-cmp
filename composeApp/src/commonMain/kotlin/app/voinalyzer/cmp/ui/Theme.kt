package app.voinalyzer.cmp.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Featherline-inspired "The Quiet Ledger" Design System for Voinalyzer:
 * - Two-voice accent grammar: Ink Blue (done / chosen / primary curve) & Rose (attention / compare).
 * - No traffic lights (no loud red/green status badges); Error red is reserved strictly for actual errors.
 * - Flat tonal plates on a quiet canvas (Canvas -> Plate -> PlateSubtle), zero outlines or shadows on scrolling content.
 * - Strict 5-size typography scale (46 / 30 / 20 / 15 / 13sp) with tabular numerals ("tnum") and 0 CJK letter-spacing.
 */
@Immutable
data class LedgerPalette(
    val isDark: Boolean,
    val canvas: Color,
    val plate: Color,
    val plateSubtle: Color,
    val ink: Color,
    val inkSecondary: Color,
    val inkTertiary: Color,
    val hairline: Color,
    val inkBlue: Color,
    val onInkBlue: Color,
    val inkBlueSoft: Color,
    val rose: Color,
    val roseSoft: Color,
    val error: Color,
    val errorSoft: Color,
    val navGlass: Color,
)

val LightLedgerPalette = LedgerPalette(
    isDark = false,
    canvas = Color(0xFFFAF8FE),
    plate = Color(0xFFEDEDF6),
    plateSubtle = Color(0xFFE1E2ED),
    ink = Color(0xFF30323A),
    inkSecondary = Color(0xFF5D5F68),
    inkTertiary = Color(0xA65D5F68),
    hairline = Color(0x4DB0B1BC),
    inkBlue = Color(0xFF4C5E8B),
    onInkBlue = Color(0xFFF9F8FF),
    inkBlueSoft = Color(0x1F4C5E8B),
    rose = Color(0xFF6B5780),
    roseSoft = Color(0x1F6B5780),
    error = Color(0xFFBA1A1A),
    errorSoft = Color(0xFFFFDAD6),
    navGlass = Color(0xF0F4F3FA),
)

val DarkLedgerPalette = LedgerPalette(
    isDark = true,
    canvas = Color(0xFF0D0E12),
    plate = Color(0xFF18191F),
    plateSubtle = Color(0xFF23262E),
    ink = Color(0xFFE4E5F0),
    inkSecondary = Color(0xFFA9AAB5),
    inkTertiary = Color(0x99A9AAB5),
    hairline = Color(0x55454850),
    inkBlue = Color(0xFFB3C6F9),
    onInkBlue = Color(0xFF203055),
    inkBlueSoft = Color(0x28B3C6F9),
    rose = Color(0xFFD9C0F2),
    roseSoft = Color(0x24D9C0F2),
    error = Color(0xFFFFB4AB),
    errorSoft = Color(0xFF4D1E1E),
    navGlass = Color(0xF018191F),
)

val LocalLedgerPalette = staticCompositionLocalOf { LightLedgerPalette }

val LedgerColors: LedgerPalette
    @Composable get() = LocalLedgerPalette.current

private fun LedgerPalette.toMaterialColorScheme() = if (isDark) {
    darkColorScheme(
        primary = inkBlue,
        onPrimary = onInkBlue,
        primaryContainer = inkBlueSoft,
        onPrimaryContainer = inkBlue,
        secondary = inkSecondary,
        onSecondary = canvas,
        secondaryContainer = plateSubtle,
        onSecondaryContainer = ink,
        tertiary = rose,
        onTertiary = canvas,
        tertiaryContainer = roseSoft,
        onTertiaryContainer = rose,
        background = canvas,
        onBackground = ink,
        surface = canvas,
        onSurface = ink,
        surfaceVariant = plate,
        onSurfaceVariant = inkSecondary,
        outline = hairline,
        outlineVariant = hairline,
        error = error,
        onError = canvas,
        errorContainer = errorSoft,
        onErrorContainer = error,
    )
} else {
    lightColorScheme(
        primary = inkBlue,
        onPrimary = onInkBlue,
        primaryContainer = inkBlueSoft,
        onPrimaryContainer = inkBlue,
        secondary = inkSecondary,
        onSecondary = canvas,
        secondaryContainer = plateSubtle,
        onSecondaryContainer = ink,
        tertiary = rose,
        onTertiary = canvas,
        tertiaryContainer = roseSoft,
        onTertiaryContainer = rose,
        background = canvas,
        onBackground = ink,
        surface = canvas,
        onSurface = ink,
        surfaceVariant = plate,
        onSurfaceVariant = inkSecondary,
        outline = hairline,
        outlineVariant = hairline,
        error = error,
        onError = canvas,
        errorContainer = errorSoft,
        onErrorContainer = error,
    )
}

/** Strict 5-size typography scale (46 / 30 / 20 / 15 / 13sp) with tabular numerals & zero CJK tracking. */
private val LedgerTypography = Typography(
    displayLarge = TextStyle(
        fontSize = 46.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 52.sp,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    displaySmall = TextStyle(
        fontSize = 30.sp,
        fontWeight = FontWeight.Bold,
        lineHeight = 36.sp,
        letterSpacing = 0.sp,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 26.sp,
        letterSpacing = 0.sp,
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 21.sp,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 21.sp,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    bodyMedium = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 21.sp,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    bodySmall = TextStyle(
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 18.sp,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    labelLarge = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    labelMedium = TextStyle(
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = TextStyle(
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
)

private val LedgerShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** Featherline segmented list row shape: 16dp outer corners, 4dp inner corners. */
fun segmentedRowShape(index: Int, count: Int): RoundedCornerShape {
    val outer = 16.dp
    val inner = 4.dp
    return when {
        count <= 1 -> RoundedCornerShape(outer)
        index == 0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
        index == count - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
        else -> RoundedCornerShape(inner)
    }
}

@Composable
fun VoinalyzerTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) DarkLedgerPalette else LightLedgerPalette
    CompositionLocalProvider(LocalLedgerPalette provides palette) {
        MaterialTheme(
            colorScheme = palette.toMaterialColorScheme(),
            shapes = LedgerShapes,
            typography = LedgerTypography,
            content = content,
        )
    }
}
