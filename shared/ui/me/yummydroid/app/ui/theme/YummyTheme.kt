package me.yummydroid.app.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.ClientInputProvider
import me.yummydroid.app.ui.isLightAppearance

// ActionSurfaces
@Composable
internal fun yummyActionSurfaceColor(
    enabled: Boolean = true,
    selected: Boolean = false,
    focused: Boolean = false,
): Color {
    val colors = MaterialTheme.colorScheme
    return when {
        !enabled -> colors.onSurface.copy(alpha = 0.035f)
        focused -> colors.primary
        selected -> colors.primary.copy(alpha = 0.15f)
        else -> colors.onSurface.copy(alpha = 0.075f)
    }
}

@Composable
internal fun yummyActionContentColor(
    enabled: Boolean = true,
    selected: Boolean = false,
    focused: Boolean = false,
    destructive: Boolean = false,
): Color {
    return when {
        !enabled -> disabledActionText(0.34f)
        focused -> MaterialTheme.colorScheme.onPrimary
        destructive -> MaterialTheme.colorScheme.error
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
}

@Composable
internal fun disabledActionText(darkAlpha: Float): Color =
    MaterialTheme.colorScheme.onSurface.copy(alpha = if (isLightAppearance()) 0.70f else darkAlpha)

@Composable
internal fun yummyActionBorder(
    enabled: Boolean = true,
    selected: Boolean = false,
    focused: Boolean = false,
): BorderStroke {
    return BorderStroke(1.dp, if (enabled && selected && !focused) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
    } else Color.Transparent)
}

// SurfaceRoles
internal enum class YummySurfaceRole {
    Panel,
    Row,
    ActiveRow,
}

@Composable
internal fun yummySurfaceColor(role: YummySurfaceRole): Color {
    return when (role) {
        YummySurfaceRole.Panel -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = YummyAlpha.subtleSurface)
        YummySurfaceRole.Row -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = YummyAlpha.rowSurface)
        YummySurfaceRole.ActiveRow -> MaterialTheme.colorScheme.primary.copy(alpha = 0.88f)
    }
}

@Composable
internal fun yummySurfaceContentColor(role: YummySurfaceRole): Color {
    return when (role) {
        YummySurfaceRole.ActiveRow -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurface
    }
}

@Composable
internal fun yummySurfaceBorder(role: YummySurfaceRole): BorderStroke {
    val color = when (role) {
        YummySurfaceRole.ActiveRow -> Color.Transparent
        YummySurfaceRole.Panel -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.18f)
        YummySurfaceRole.Row -> Color.Transparent
    }
    return BorderStroke(1.dp, color)
}

// YummyAlpha
internal object YummyAlpha {
    const val subtleSurface = 0.42f
    const val rowSurface = 0.92f
    const val disabledSurface = 0.58f
    const val badgeSurface = 0.82f
    const val disabledLightContent = 0.86f

    @Composable
    fun contentAlpha(enabled: Boolean, disabledDark: Float = disabledSurface): Float = when {
        enabled -> 1f
        isLightAppearance() -> disabledLightContent
        else -> disabledDark
    }
}

// YummyColors
internal object YummyColors {
    val focus = Color(0xFFFFB454)
    val onFocus = Color(0xFF211200)
    val focusOverlay = Color(0xFFFFB454)
    val rating = Color(0xFFFFB454)
    val offline = Color(0xFFB8FF2D)
    val watched = Color(0xFF3DFF9D)
}

// Bright marks remain legible on dark poster overlays. Plain surfaces use deeper tones in daylight.
@Composable
internal fun watchedTextColor() = if (isLightAppearance()) Color(0xFF006845) else YummyColors.watched

@Composable
internal fun offlineTextColor() = if (isLightAppearance()) Color(0xFF436100) else YummyColors.offline

@Composable
internal fun ratingTextColor() = if (isLightAppearance()) MaterialTheme.colorScheme.primary else YummyColors.rating

@Composable
internal fun focusTextColor() = if (isLightAppearance()) MaterialTheme.colorScheme.primary else YummyColors.focus

// YummyColorScheme
internal val YummyDarkColors = darkColorScheme(
    primary = Color(0xFFFFB454),
    onPrimary = Color(0xFF211200),
    primaryContainer = Color(0xFF6A4209),
    onPrimaryContainer = Color(0xFFFFE1B1),
    secondary = Color(0xFF00E5FF),
    onSecondary = Color(0xFF001318),
    secondaryContainer = Color(0xFF353741),
    onSecondaryContainer = Color(0xFFF7F7FA),
    tertiary = Color(0xFFFF40D6),
    onTertiary = Color(0xFF26001D),
    tertiaryContainer = Color(0xFF55204B),
    onTertiaryContainer = Color(0xFFFFD6F6),
    background = Color(0xFF121926),
    onBackground = Color(0xFFF3F8FF),
    surface = Color(0xFF111A2C),
    onSurface = Color(0xFFEAF2FF),
    surfaceVariant = Color(0xFF17243A),
    onSurfaceVariant = Color(0xFFC9D7EA),
    outline = Color(0xFF48617D),
    outlineVariant = Color(0xFF263B55),
    error = Color(0xFFFF6B7A),
    onError = Color(0xFF2B050B),
    errorContainer = Color(0xFF5E1420),
    onErrorContainer = Color(0xFFFFD7DC),
)

// YummyDroidTheme
@Composable
fun YummyDroidTheme(
    content: @Composable () -> Unit,
) {
    ClientInputProvider {
        MaterialTheme(
            colorScheme = yummyDroidColorScheme(),
            content = content,
        )
    }
}

internal fun yummyDroidColorScheme() = YummyDarkColors

// YummyRadii
internal object YummyRadii {
    val small = 8.dp
    val medium = 12.dp
    val action = 14.dp
    val actionShape = RoundedCornerShape(action)
    val pill = 50.dp

    val smallShape
        get() = RoundedCornerShape(small)

    val mediumShape
        get() = RoundedCornerShape(medium)

    val pillShape
        get() = RoundedCornerShape(pill)
}

// YummySizes
internal object YummySizes {
    val actionSize = 48.dp
    val tabHeight = actionSize
    val dialogButtonHeight = 40.dp
    val episodeHeight = 86.dp
    val badgeIcon = 15.dp
}

// YummySpacing
internal object YummySpacing {
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
}
