package me.yummydroid.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.INTERFACE_SCALE_STEP_PERCENT
import me.yummydroid.app.data.InterfaceScale
import me.yummydroid.app.data.MAX_INTERFACE_SCALE_PERCENT
import me.yummydroid.app.data.MIN_INTERFACE_SCALE_PERCENT
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.ui.theme.YummyRadii

@Composable
internal fun InterfaceScaleDialog(
    scale: InterfaceScale,
    onApply: (InterfaceScale) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedPercent by remember(scale.percent) {
        mutableIntStateOf(InterfaceScale.fromPercent(scale.percent).percent)
    }

    ShelfDialog(
        maxPanelWidth = 460.dp,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.ui_interface_scale),
        text = {
            SettingsSliderRow(
                title = uiText(R.string.ui_interface_scale),
                value = selectedPercent,
                valueRange = MIN_INTERFACE_SCALE_PERCENT..MAX_INTERFACE_SCALE_PERCENT,
                valueStep = INTERFACE_SCALE_STEP_PERCENT,
                valueText = { "$it%" },
                onValueChange = { selectedPercent = it },
            )
        },
        confirmButton = {
            DialogActionGroup {
                DialogActionButton(text = uiText(R.string.ui_cancel), onClick = onDismiss)
                DialogActionButton(
                    text = uiText(R.string.ui_apply),
                    primary = true,
                    onClick = { onApply(InterfaceScale.fromPercent(selectedPercent)) },
                )
            }
        },
    )
}

@Composable
internal fun AppAppearance.localizedTitle(): String = uiText(
    when (this) {
        AppAppearance.Classic -> R.string.appearance_classic
        AppAppearance.Oled -> R.string.appearance_oled
        AppAppearance.Midnight -> R.string.appearance_midnight
        AppAppearance.Light -> R.string.appearance_light
        AppAppearance.System -> R.string.appearance_system
    },
)

@Composable
internal fun AppearanceSwatch(appearance: AppAppearance) {
    AppAppearanceTheme(appearance) {
        val colors = MaterialTheme.colorScheme
        val shape = YummyRadii.smallShape
        Canvas(Modifier.size(44.dp, 30.dp).clip(shape).border(1.dp, colors.outline, shape)) {
            drawRect(colors.background)
            val radius = CornerRadius(2.dp.toPx())
            drawRoundRect(colors.surface, Offset(5.dp.toPx(), 5.dp.toPx()), Size(14.dp.toPx(), 20.dp.toPx()), radius)
            drawRoundRect(colors.onSurface, Offset(22.dp.toPx(), 8.dp.toPx()), Size(16.dp.toPx(), 2.dp.toPx()), radius)
            drawRoundRect(colors.onSurfaceVariant, Offset(22.dp.toPx(), 12.dp.toPx()), Size(10.dp.toPx(), 2.dp.toPx()), radius)
            drawRoundRect(colors.primary, Offset(22.dp.toPx(), 18.dp.toPx()), Size(16.dp.toPx(), 5.dp.toPx()), radius)
        }
    }
}

@Composable
internal fun PosterCardSize.localizedTitle(): String = uiText(
    when (this) {
        PosterCardSize.Compact -> R.string.ui_compact
        PosterCardSize.Standard -> R.string.ui_standard
        PosterCardSize.Large -> R.string.ui_large
    },
)
