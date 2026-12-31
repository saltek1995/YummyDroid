package me.yummydroid.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.theme.YummyDarkColors

internal val DarkPanelColor = Color(0xFF191B23)

internal val ShelfPanelColor: Color
    @Composable get() = if (isLightAppearance()) MaterialTheme.colorScheme.surface else DarkPanelColor

internal val ShelfPanelBorder: BorderStroke
    @Composable get() = BorderStroke(
        1.dp, if (isLightAppearance()) MaterialTheme.colorScheme.outlineVariant else Color.White.copy(alpha = 0.10f),
    )
internal val ShelfPanelShape = RoundedCornerShape(22.dp)

private data class ShelfPalette(
    val accent: Color = Color(0xFFFFBD78),
    val base: Color = Color(0xFF101116),
    val panel: Color = Color(0xFF20232D),
    val text: Color = Color(0xFFF7F7FA),
    val secondaryText: Color = Color(0xFFBCC1CD),
)

private val shelfPalette = ShelfPalette()

@Composable
internal fun shelfFieldColors(): TextFieldColors {
    val colors = MaterialTheme.colorScheme
    val light = isLightAppearance()
    val muted = if (light) colors.onSurfaceVariant else colors.onSurface.copy(alpha = .50f)
    return OutlinedTextFieldDefaults.colors(
        unfocusedContainerColor = colors.onSurface.copy(alpha = if (light) .03f else .04f),
        focusedContainerColor = colors.primary.copy(alpha = if (light) .04f else .06f),
        unfocusedBorderColor = colors.outline.copy(alpha = if (light) .8f else .56f),
        unfocusedLabelColor = colors.onSurfaceVariant,
        focusedBorderColor = colors.primary,
        disabledTextColor = muted,
        disabledLabelColor = muted,
        disabledPlaceholderColor = muted,
        disabledSupportingTextColor = muted,
        disabledLeadingIconColor = muted,
        disabledTrailingIconColor = muted,
    )
}

@Composable
internal fun ShelfTheme(content: @Composable () -> Unit) {
    ClientInputProvider {
        MaterialTheme(colorScheme = shelfColors(MaterialTheme.colorScheme), content = content)
    }
}

@Composable
internal fun shelfColors(parent: ColorScheme): ColorScheme {
    return remember(parent) {
        val (accent, base, panel, text, secondaryText) = shelfPalette
        parent.copy(
            primary = accent, onPrimary = base, surfaceTint = accent,
            secondary = accent, onSecondary = base,
            secondaryContainer = YummyDarkColors.secondaryContainer, onSecondaryContainer = text,
            outline = Color(0xFF818693), outlineVariant = Color(0xFF3A3D49),
            primaryContainer = accent.copy(alpha = 0.18f), onPrimaryContainer = accent,
            background = base, onBackground = text,
            surface = panel, surfaceVariant = panel, surfaceContainerHigh = panel,
            onSurface = text, onSurfaceVariant = secondaryText,
        )
    }
}
