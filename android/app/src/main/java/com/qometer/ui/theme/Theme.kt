package com.qometer.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.Serializable

@Serializable
enum class ThemeMode(val label: String) {
    DARK("Dark"),
    LIGHT("Light"),
    SYSTEM("System"),
}

@Immutable
data class QOPalette(
    val isDark: Boolean,
    val canvasBackground: Color,
    val elevatedSurface: Color,
    val hairlineBorder: Color,
    val secondarySurface: Color,
    val bottomBarSurface: Color,
    val bottomBarBorder: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val mutedLabel: Color,
    val glacierBlue: Color,
    val emerald: Color,
    val amber: Color,
    val coralRose: Color,
    val coolZinc: Color,
    val onAccentButton: Color,
    val chartFillAlpha: Float,
) {
    val cardBorder: BorderStroke
        get() = BorderStroke(1.dp, hairlineBorder)
}

val DarkQOPalette = QOPalette(
    isDark = true,
    canvasBackground = Color(0xFF0B0E14),
    elevatedSurface = Color(0xFF141923),
    hairlineBorder = Color(0xFF232B3A),
    secondarySurface = Color(0xFF1C2331),
    bottomBarSurface = Color(0xFF0E121B),
    bottomBarBorder = Color(0xFF1E293B),
    primaryText = Color(0xFFF1F5F9),
    secondaryText = Color(0xFF8B98AE),
    mutedLabel = Color(0xFF64748B),
    glacierBlue = Color(0xFF38BDF8),
    emerald = Color(0xFF10B981),
    amber = Color(0xFFF59E0B),
    coralRose = Color(0xFFF43F5E),
    coolZinc = Color(0xFF475569),
    onAccentButton = Color(0xFF0B0E14),
    chartFillAlpha = 0.22f,
)

val LightQOPalette = QOPalette(
    isDark = false,
    canvasBackground = Color(0xFFF8FAFC),
    elevatedSurface = Color(0xFFFFFFFF),
    hairlineBorder = Color(0xFFE2E8F0),
    secondarySurface = Color(0xFFF1F5F9),
    bottomBarSurface = Color(0xFFFFFFFF),
    bottomBarBorder = Color(0xFFE2E8F0),
    primaryText = Color(0xFF0F172A),
    secondaryText = Color(0xFF475569),
    mutedLabel = Color(0xFF64748B),
    glacierBlue = Color(0xFF0284C7),
    emerald = Color(0xFF059669),
    amber = Color(0xFFD97706),
    coralRose = Color(0xFFE11D48),
    coolZinc = Color(0xFF94A3B8),
    onAccentButton = Color(0xFFFFFFFF),
    chartFillAlpha = 0.18f,
)

val LocalQOColors = staticCompositionLocalOf { DarkQOPalette }

object QOTheme {
    val colors: QOPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalQOColors.current
}

private fun materialColorSchemeFor(palette: QOPalette) = if (palette.isDark) {
    darkColorScheme(
        primary = palette.glacierBlue,
        onPrimary = palette.onAccentButton,
        primaryContainer = palette.secondarySurface,
        onPrimaryContainer = palette.primaryText,
        secondary = palette.emerald,
        onSecondary = palette.onAccentButton,
        secondaryContainer = palette.secondarySurface,
        onSecondaryContainer = palette.primaryText,
        tertiary = palette.amber,
        background = palette.canvasBackground,
        onBackground = palette.primaryText,
        surface = palette.elevatedSurface,
        onSurface = palette.primaryText,
        surfaceVariant = palette.secondarySurface,
        onSurfaceVariant = palette.secondaryText,
        outline = palette.hairlineBorder,
        outlineVariant = palette.bottomBarBorder,
        error = palette.coralRose,
        onError = palette.primaryText,
        errorContainer = Color(0xFF3B121E),
        onErrorContainer = Color(0xFFFFD9E0),
    )
} else {
    lightColorScheme(
        primary = palette.glacierBlue,
        onPrimary = palette.onAccentButton,
        primaryContainer = palette.secondarySurface,
        onPrimaryContainer = palette.primaryText,
        secondary = palette.emerald,
        onSecondary = palette.onAccentButton,
        secondaryContainer = palette.secondarySurface,
        onSecondaryContainer = palette.primaryText,
        tertiary = palette.amber,
        background = palette.canvasBackground,
        onBackground = palette.primaryText,
        surface = palette.elevatedSurface,
        onSurface = palette.primaryText,
        surfaceVariant = palette.secondarySurface,
        onSurfaceVariant = palette.secondaryText,
        outline = palette.hairlineBorder,
        outlineVariant = palette.bottomBarBorder,
        error = palette.coralRose,
        onError = Color.White,
        errorContainer = Color(0xFFFFE4E6),
        onErrorContainer = Color(0xFF881337),
    )
}

/**
 * Typography deliberately leaves `color` unspecified so Material 3 `LocalContentColor`
 * governs buttons, cards, and bottom sheets in both Dark and Light modes.
 */
private val QOTypography = Typography(
    headlineLarge = TextStyle(
        fontSize = 32.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 1.2.sp,
    ),
)

object ObsidianStyles {
    val SectionCaption = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.2.sp,
    )

    val HeroWattNumber = TextStyle(
        fontSize = 54.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-1.5).sp,
        fontFeatureSettings = "tnum",
    )

    val HeroWattUnit = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.Medium,
    )

    val BentoValue = TextStyle(
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    )

    val TabularSmall = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    )

    val TabularBody = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    )
}

@Composable
fun resolveIsDarkTheme(themeMode: ThemeMode): Boolean = when (themeMode) {
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
}

@Composable
fun QOmeterTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    @Suppress("UNUSED_PARAMETER") dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val isDark = resolveIsDarkTheme(themeMode)
    val palette = if (isDark) DarkQOPalette else LightQOPalette
    CompositionLocalProvider(LocalQOColors provides palette) {
        MaterialTheme(
            colorScheme = materialColorSchemeFor(palette),
            typography = QOTypography,
            content = content,
        )
    }
}
