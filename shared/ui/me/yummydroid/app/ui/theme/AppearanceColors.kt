package me.yummydroid.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import me.yummydroid.app.data.AppAppearance

internal fun ColorScheme.withAppearance(appearance: AppAppearance, systemDark: Boolean): ColorScheme = when (appearance) {
    AppAppearance.Classic -> this
    AppAppearance.Light -> lightPalette
    AppAppearance.System -> if (systemDark) this else lightPalette
    AppAppearance.Oled -> darkPalette(
        base = Color.Black,
        panel = Color(0xFF121214),
        control = Color(0xFF29292D),
        accent = Color(0xFFFFAD92),
        text = Color(0xFFFAF8F7),
        muted = Color(0xFFC9C4C3),
    )
    AppAppearance.Midnight -> darkPalette(
        base = Color(0xFF071726),
        panel = Color(0xFF11273A),
        control = Color(0xFF224056),
        accent = Color(0xFF7DE4D9),
        text = Color(0xFFF0F7FE),
        muted = Color(0xFFBAD1E2),
    )
}

private val lightAccent = Color(0xFF8C3D00)
private val lightText = Color(0xFF20232D)
private val lightControl = Color(0xFFE0E4EB)
private val lightPalette = lightColorScheme(
    primary = lightAccent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDEC1),
    onPrimaryContainer = Color(0xFF682D00),
    inversePrimary = Color(0xFFFFBD78),
    secondary = lightAccent,
    onSecondary = Color.White,
    secondaryContainer = lightControl,
    onSecondaryContainer = lightText,
    tertiary = Color(0xFF9B3266),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFD8E8),
    onTertiaryContainer = Color(0xFF68103F),
    background = Color(0xFFF4F5F7),
    onBackground = lightText,
    surface = Color.White,
    onSurface = lightText,
    surfaceVariant = Color(0xFFEAECF0),
    onSurfaceVariant = Color(0xFF4C515C),
    inverseSurface = lightText,
    inverseOnSurface = Color.White,
    surfaceDim = Color(0xFFDADDE4),
    surfaceBright = Color.White,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F8FA),
    surfaceContainer = Color(0xFFF0F1F4),
    surfaceContainerHigh = Color(0xFFE8EAF0),
    surfaceContainerHighest = lightControl,
    outline = Color(0xFF767986),
    outlineVariant = Color(0xFFC9CDD5),
    error = Color(0xFFAE2536),
    onError = Color.White,
    errorContainer = Color(0xFFFFDADF),
    onErrorContainer = Color(0xFF730017),
)

private fun ColorScheme.darkPalette(
    base: Color,
    panel: Color,
    control: Color,
    accent: Color,
    text: Color,
    muted: Color,
) = copy(
    primary = accent,
    onPrimary = base,
    primaryContainer = accent.copy(alpha = 0.18f),
    onPrimaryContainer = accent,
    secondary = accent,
    onSecondary = base,
    secondaryContainer = control,
    onSecondaryContainer = text,
    background = base,
    onBackground = text,
    surfaceTint = accent,
    surface = panel,
    surfaceDim = base,
    surfaceBright = control,
    surfaceContainerLowest = base,
    surfaceContainerLow = lerp(base, panel, 0.65f),
    surfaceContainer = panel,
    surfaceContainerHigh = lerp(panel, control, 0.5f),
    surfaceContainerHighest = control,
    surfaceVariant = panel,
    onSurface = text,
    onSurfaceVariant = muted,
    outline = lerp(panel, muted, 0.65f),
    outlineVariant = lerp(panel, muted, 0.18f),
)
