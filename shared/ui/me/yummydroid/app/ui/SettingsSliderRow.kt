package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.components.focusRing

@Composable
internal fun SettingsSliderRow(
    title: String?,
    value: Int,
    valueRange: IntRange,
    valueStep: Int = 1,
    valueText: (Int) -> String = { it.toString() },
    slimCentered: Boolean = false,
    onValueChange: (Int) -> Unit,
) {
    val coercedValue = normalizeSliderValue(value, valueRange, valueStep)
    val label = valueText(coercedValue)
    val shape = YummyRadii.actionShape
    val inPanel = LocalDialogPanel.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
    ) {
        Column(
            modifier = when {
                slimCentered -> Modifier.padding(horizontal = YummySpacing.sm)
                inPanel -> Modifier.padding(horizontal = YummySpacing.md, vertical = YummySpacing.xs)
                else -> Modifier.padding(horizontal = YummySpacing.md, vertical = YummySpacing.sm)
            },
            verticalArrangement = Arrangement.spacedBy(if (slimCentered || inPanel) 0.dp else 6.dp),
        ) {
            SettingsSliderLabels(title, label)
            SettingsSliderControl(
                value = coercedValue,
                valueRange = valueRange,
                valueStep = valueStep,
                slimCentered = slimCentered,
                modifier = Modifier.focusRing(shape).semantics {
                    if (title != null) contentDescription = title
                    stateDescription = label
                },
                onValueChange = onValueChange,
            )
        }
    }
}

@Composable
private fun SettingsSliderLabels(title: String?, value: String) {
    if (title == null) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
        )
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun SettingsSliderControl(
    value: Int,
    valueRange: IntRange,
    valueStep: Int,
    slimCentered: Boolean,
    modifier: Modifier,
    onValueChange: (Int) -> Unit,
) {
    val slider = remember(valueRange, valueStep) {
        SliderState(value.toFloat(), sliderStepCount(valueRange, valueStep), valueRange.first.toFloat()..valueRange.last.toFloat())
    }
    SideEffect {
        if (slider.value != value.toFloat()) slider.value = value.toFloat()
    }
    val change = { raw: Float -> onValueChange(normalizeSliderValue(raw.roundToInt(), valueRange, valueStep)) }
    val colors = SliderDefaults.colors(
        activeTickColor = Color.Transparent,
        inactiveTickColor = Color.Transparent,
        inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant,
    )
    val target = modifier.fillMaxWidth().navigationKeyPolicy { event ->
        handleSettingsSliderKeyEvent(event, value, valueRange, valueStep, onValueChange)
    }
    Slider(
        state = slider, onValueChange = change, colors = colors, modifier = target,
        thumb = {
            // Material measures the focusable slider from the thumb and track, inside its outer padding.
            Box(Modifier.size(16.dp, YummySizes.actionSize), contentAlignment = Alignment.Center) {
                Spacer(Modifier.size(16.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
            }
        },
        track = { state ->
            if (slimCentered) {
                SliderDefaults.CenteredTrack(
                    sliderState = state, modifier = Modifier.height(4.dp), colors = colors,
                    thumbTrackGapSize = 0.dp, drawStopIndicator = null,
                )
            } else {
                SliderDefaults.Track(
                    sliderState = state, modifier = Modifier.height(4.dp), colors = colors,
                    thumbTrackGapSize = 0.dp, drawStopIndicator = null,
                )
            }
        },
    )
}

private fun handleSettingsSliderKeyEvent(
    event: KeyEvent,
    value: Int,
    valueRange: IntRange,
    valueStep: Int,
    onValueChange: (Int) -> Unit,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    return when (event.key) {
        Key.DirectionLeft -> {
            onValueChange(normalizeSliderValue(value - valueStep, valueRange, valueStep))
            true
        }
        Key.DirectionRight -> {
            onValueChange(normalizeSliderValue(value + valueStep, valueRange, valueStep))
            true
        }
        else -> false
    }
}

internal fun normalizeSliderValue(value: Int, valueRange: IntRange, valueStep: Int): Int {
    require(!valueRange.isEmpty()) { "valueRange must not be empty" }
    require(valueStep > 0) { "valueStep must be positive" }
    require((valueRange.last - valueRange.first) % valueStep == 0) {
        "valueStep must divide valueRange evenly"
    }
    val clamped = value.coerceIn(valueRange.first, valueRange.last)
    val stepOffset = clamped - valueRange.first
    val normalizedStep = (stepOffset + valueStep / 2) / valueStep
    return valueRange.first + normalizedStep * valueStep
}

internal fun sliderStepCount(valueRange: IntRange, valueStep: Int): Int {
    normalizeSliderValue(valueRange.first, valueRange, valueStep)
    return ((valueRange.last - valueRange.first) / valueStep - 1).coerceAtLeast(0)
}
