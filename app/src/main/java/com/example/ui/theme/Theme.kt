package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.data.settings.AppLanguage
import com.example.data.settings.AppThemePalette
import com.example.data.settings.ThemeMode
import com.example.data.settings.UiDensity
import com.example.ui.i18n.AppStringsRegistry
import com.example.ui.i18n.LocalAppStrings

val LocalUiDensity = staticCompositionLocalOf { UiDensity.COMFORTABLE }

private val ObsidianEmeraldDark = darkColorScheme(
    primary = EmeraldPulse,
    onPrimary = Color(0xFF022C22),
    primaryContainer = EmeraldDim,
    onPrimaryContainer = EmeraldLight,
    secondary = CyanTelemetry,
    onSecondary = Color(0xFF042F2E),
    secondaryContainer = CyanDim,
    onSecondaryContainer = CyanLight,
    tertiary = AmberWarn,
    onTertiary = Color(0xFF451A03),
    tertiaryContainer = AmberDim,
    onTertiaryContainer = Color(0xFFFDE68A),
    error = CoralError,
    onError = Color.White,
    errorContainer = CoralDim,
    onErrorContainer = Color(0xFFFECDD3),
    background = ObsidianBg,
    onBackground = TextPrimaryDark,
    surface = ObsidianSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = ObsidianSurfaceHigh,
    onSurfaceVariant = TextSecondaryDark,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ObsidianSurfaceHigh,
    surfaceContainerHigh = ObsidianSurfaceHighest,
    surfaceContainerHighest = Color(0xFF28374B),
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineSubtle
)

private val ObsidianEmeraldLight = lightColorScheme(
    primary = DeepEmerald,
    onPrimary = Color.White,
    primaryContainer = DeepEmeraldContainer,
    onPrimaryContainer = Color(0xFF064E3B),
    secondary = DeepCyan,
    onSecondary = Color.White,
    secondaryContainer = DeepCyanContainer,
    onSecondaryContainer = Color(0xFF0C4A6E),
    tertiary = Color(0xFFD97706),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFEF3C7),
    onTertiaryContainer = Color(0xFF78350F),
    error = Color(0xFFE11D48),
    onError = Color.White,
    errorContainer = Color(0xFFFFE4E6),
    onErrorContainer = Color(0xFF881337),
    background = SlateLightBg,
    onBackground = TextPrimaryLight,
    surface = SlateLightSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = SlateLightSurfaceHigh,
    onSurfaceVariant = TextSecondaryLight,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF8FAFC),
    surfaceContainer = SlateLightSurface,
    surfaceContainerHigh = SlateLightSurfaceHigh,
    surfaceContainerHighest = Color(0xFFDFE7F0),
    outline = SlateLightOutline,
    outlineVariant = Color(0xFFE2E8F0)
)

private val NordicCobaltDark = darkColorScheme(
    primary = Color(0xFF3B82F6),
    onPrimary = Color(0xFF082047),
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF082F49),
    secondaryContainer = Color(0xFF0C4A6E),
    onSecondaryContainer = Color(0xFFE0F2FE),
    tertiary = Color(0xFF2DD4BF),
    onTertiary = Color(0xFF042F2E),
    tertiaryContainer = Color(0xFF115E59),
    onTertiaryContainer = Color(0xFFCCFBF1),
    error = CoralError,
    onError = Color.White,
    errorContainer = CoralDim,
    onErrorContainer = Color(0xFFFECDD3),
    background = Color(0xFF090F1A),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF0F172A),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF172236),
    onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainerLowest = Color(0xFF090F1A),
    surfaceContainerLow = Color(0xFF111B2E),
    surfaceContainer = Color(0xFF172236),
    surfaceContainerHigh = Color(0xFF1E2D45),
    surfaceContainerHighest = Color(0xFF273957),
    outline = Color(0xFF2F4363),
    outlineVariant = Color(0xFF1E2C42)
)

private val NordicCobaltLight = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF0284C7),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = Color(0xFF0C4A6E),
    tertiary = Color(0xFF0D9488),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCCFBF1),
    onTertiaryContainer = Color(0xFF134E4A),
    error = Color(0xFFE11D48),
    onError = Color.White,
    errorContainer = Color(0xFFFFE4E6),
    onErrorContainer = Color(0xFF881337),
    background = Color(0xFFF4F7FC),
    onBackground = Color(0xFF0F172A),
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE9EFF8),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF8FAFF),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFE9EFF8),
    surfaceContainerHighest = Color(0xFFDCE5F2),
    outline = Color(0xFFC5D2E6),
    outlineVariant = Color(0xFFE1E8F2)
)

private val AmberTerminalDark = darkColorScheme(
    primary = Color(0xFFF59E0B),
    onPrimary = Color(0xFF2B1600),
    primaryContainer = Color(0xFF78350F),
    onPrimaryContainer = Color(0xFFFEF3C7),
    secondary = Color(0xFFFB923C),
    onSecondary = Color(0xFF431407),
    secondaryContainer = Color(0xFF7C2D12),
    onSecondaryContainer = Color(0xFFFFEDD5),
    tertiary = Color(0xFF34D399),
    onTertiary = Color(0xFF022C22),
    tertiaryContainer = Color(0xFF064E3B),
    onTertiaryContainer = Color(0xFFD1FAE5),
    error = CoralError,
    onError = Color.White,
    errorContainer = CoralDim,
    onErrorContainer = Color(0xFFFECDD3),
    background = Color(0xFF110E0A),
    onBackground = Color(0xFFF8F4EC),
    surface = Color(0xFF191510),
    onSurface = Color(0xFFF8F4EC),
    surfaceVariant = Color(0xFF241E17),
    onSurfaceVariant = Color(0xFFB5A999),
    surfaceContainerLowest = Color(0xFF110E0A),
    surfaceContainerLow = Color(0xFF1B1611),
    surfaceContainer = Color(0xFF241E17),
    surfaceContainerHigh = Color(0xFF2E261E),
    surfaceContainerHighest = Color(0xFF3A3026),
    outline = Color(0xFF4A3D30),
    outlineVariant = Color(0xFF2D241C)
)

private val AmberTerminalLight = lightColorScheme(
    primary = Color(0xFFD97706),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFEF3C7),
    onPrimaryContainer = Color(0xFF78350F),
    secondary = Color(0xFFEA580C),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFEDD5),
    onSecondaryContainer = Color(0xFF7C2D12),
    tertiary = Color(0xFF059669),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD1FAE5),
    onTertiaryContainer = Color(0xFF064E3B),
    error = Color(0xFFE11D48),
    onError = Color.White,
    errorContainer = Color(0xFFFFE4E6),
    onErrorContainer = Color(0xFF881337),
    background = Color(0xFFFAF7F2),
    onBackground = Color(0xFF1F1A14),
    surface = Color.White,
    onSurface = Color(0xFF1F1A14),
    surfaceVariant = Color(0xFFF3ECE1),
    onSurfaceVariant = Color(0xFF645849),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFDFBF7),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF3ECE1),
    surfaceContainerHighest = Color(0xFFE8DED0),
    outline = Color(0xFFD6C9B8),
    outlineVariant = Color(0xFFEDE4D7)
)

private val CrimsonPulseDark = darkColorScheme(
    primary = Color(0xFFF43F5E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF881337),
    onPrimaryContainer = Color(0xFFFFE4E6),
    secondary = Color(0xFFA855F7),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF581C87),
    onSecondaryContainer = Color(0xFFF3E8FF),
    tertiary = Color(0xFF22D3EE),
    onTertiary = Color(0xFF083344),
    tertiaryContainer = Color(0xFF164E63),
    onTertiaryContainer = Color(0xFFCFFAFE),
    error = Color(0xFFFB7185),
    onError = Color(0xFF4C0519),
    errorContainer = Color(0xFF881337),
    onErrorContainer = Color(0xFFFFE4E6),
    background = Color(0xFF110C12),
    onBackground = Color(0xFFF5EFF6),
    surface = Color(0xFF18121A),
    onSurface = Color(0xFFF5EFF6),
    surfaceVariant = Color(0xFF221A26),
    onSurfaceVariant = Color(0xFFB3A5BA),
    surfaceContainerLowest = Color(0xFF110C12),
    surfaceContainerLow = Color(0xFF1A131D),
    surfaceContainer = Color(0xFF221A26),
    surfaceContainerHigh = Color(0xFF2C2232),
    surfaceContainerHighest = Color(0xFF372A3E),
    outline = Color(0xFF473750),
    outlineVariant = Color(0xFF2B2031)
)

private val CrimsonPulseLight = lightColorScheme(
    primary = Color(0xFFE11D48),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE4E6),
    onPrimaryContainer = Color(0xFF881337),
    secondary = Color(0xFF9333EA),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF3E8FF),
    onSecondaryContainer = Color(0xFF581C87),
    tertiary = Color(0xFF0284C7),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE0F2FE),
    onTertiaryContainer = Color(0xFF0C4A6E),
    error = Color(0xFFDC2626),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    background = Color(0xFFFCF7FA),
    onBackground = Color(0xFF1E131B),
    surface = Color.White,
    onSurface = Color(0xFF1E131B),
    surfaceVariant = Color(0xFFF4ECF2),
    onSurfaceVariant = Color(0xFF5F4C5B),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFEFAFC),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF4ECF2),
    surfaceContainerHighest = Color(0xFFE9DCE6),
    outline = Color(0xFFD8C5D4),
    outlineVariant = Color(0xFFEEE2EC)
)

private val AmoledPureDark = darkColorScheme(
    primary = Color(0xFF00E599),
    onPrimary = Color(0xFF002619),
    primaryContainer = Color(0xFF004D33),
    onPrimaryContainer = Color(0xFFB3FFE4),
    secondary = Color(0xFF00D8FF),
    onSecondary = Color(0xFF002833),
    secondaryContainer = Color(0xFF004D5C),
    onSecondaryContainer = Color(0xFFB8F5FF),
    tertiary = AmberWarn,
    onTertiary = Color(0xFF451A03),
    tertiaryContainer = AmberDim,
    onTertiaryContainer = Color(0xFFFDE68A),
    error = CoralError,
    onError = Color.White,
    errorContainer = CoralDim,
    onErrorContainer = Color(0xFFFECDD3),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF8FAFC),
    surface = Color(0xFF06080A),
    onSurface = Color(0xFFF8FAFC),
    surfaceVariant = Color(0xFF0E1217),
    onSurfaceVariant = Color(0xFF9CA3AF),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF090C10),
    surfaceContainer = Color(0xFF0F141A),
    surfaceContainerHigh = Color(0xFF161C24),
    surfaceContainerHighest = Color(0xFF1F2733),
    outline = Color(0xFF283240),
    outlineVariant = Color(0xFF192029)
)

private val AmoledPureLight = lightColorScheme(
    primary = Color(0xFF008F5D),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD1FAE5),
    onPrimaryContainer = Color(0xFF003D27),
    secondary = Color(0xFF0077A8),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = Color(0xFF003A52),
    tertiary = Color(0xFFD97706),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFEF3C7),
    onTertiaryContainer = Color(0xFF78350F),
    error = Color(0xFFE11D48),
    onError = Color.White,
    errorContainer = Color(0xFFFFE4E6),
    onErrorContainer = Color(0xFF881337),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF0A0D12),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0A0D12),
    surfaceVariant = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF8FAFC),
    surfaceContainer = Color(0xFFF1F5F9),
    surfaceContainerHigh = Color(0xFFE6ECF3),
    surfaceContainerHighest = Color(0xFFD9E2EC),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0)
)

val LocalHostShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

fun resolveIsDarkTheme(themeMode: ThemeMode, systemIsDark: Boolean): Boolean = when (themeMode) {
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
    ThemeMode.SYSTEM -> systemIsDark
}

@Composable
fun LocalHostTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    palette: AppThemePalette = AppThemePalette.OBSIDIAN_EMERALD,
    dynamicColors: Boolean = false,
    uiDensity: UiDensity = UiDensity.COMFORTABLE,
    language: AppLanguage = AppLanguage.PT,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val isDark = resolveIsDarkTheme(themeMode, systemDark)
    val context = LocalContext.current

    val colorScheme: ColorScheme = if (dynamicColors && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        when (palette) {
            AppThemePalette.OBSIDIAN_EMERALD -> if (isDark) ObsidianEmeraldDark else ObsidianEmeraldLight
            AppThemePalette.NORDIC_COBALT -> if (isDark) NordicCobaltDark else NordicCobaltLight
            AppThemePalette.AMBER_TERMINAL -> if (isDark) AmberTerminalDark else AmberTerminalLight
            AppThemePalette.CRIMSON_PULSE -> if (isDark) CrimsonPulseDark else CrimsonPulseLight
            AppThemePalette.AMOLED_PURE -> if (isDark) AmoledPureDark else AmoledPureLight
        }
    }

    val resolvedStrings = AppStringsRegistry.forLanguage(language)

    CompositionLocalProvider(
        LocalUiDensity provides uiDensity,
        LocalAppStrings provides resolvedStrings
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = LocalHostShapes,
            content = content
        )
    }
}
