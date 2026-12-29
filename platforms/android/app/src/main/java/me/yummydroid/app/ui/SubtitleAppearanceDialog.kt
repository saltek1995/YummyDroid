package me.yummydroid.app.ui

import android.util.TypedValue
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import me.yummydroid.app.R
import me.yummydroid.app.data.SubtitleAppearance
import me.yummydroid.app.data.SubtitleBackground
import me.yummydroid.app.data.SubtitleEdge
import me.yummydroid.app.data.SubtitleForeground
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun SubtitleAppearanceDialog(
    appearance: SubtitleAppearance,
    onApply: (SubtitleAppearance) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(appearance) { mutableStateOf(appearance) }
    ShelfDialog(
        maxPanelWidth = 500.dp,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.subtitle_style_title),
        text = {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compact = maxHeight < 220.dp
                val previewHeight = minOf(maxHeight * 0.3f, 112.dp)
                Column {
                    if (!compact) SubtitlePreview(draft, previewHeight)
                    Column(
                        modifier = Modifier.navigationVerticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                    ) {
                        if (compact) SubtitlePreview(draft, 88.dp)
                        SettingsSliderRow(
                            title = uiText(R.string.subtitle_style_size),
                            value = draft.sizePercent,
                            valueRange = SubtitleAppearance.SizeRange,
                            valueStep = SubtitleAppearance.SIZE_STEP,
                            valueText = { "$it%" },
                            onValueChange = { draft = draft.copy(sizePercent = it) },
                        )
                        SettingsSliderRow(
                            title = uiText(R.string.subtitle_style_bottom_margin),
                            value = draft.bottomPaddingPercent,
                            valueRange = SubtitleAppearance.BottomPaddingRange,
                            valueText = { "$it%" },
                            onValueChange = { draft = draft.copy(bottomPaddingPercent = it) },
                        )
                        SubtitleChoices(
                            title = uiText(R.string.subtitle_style_foreground),
                            options = SubtitleForeground.entries,
                            current = draft.foreground,
                            label = { it.localizedTitle() },
                            onSelect = { draft = draft.copy(foreground = it) },
                        )
                        SubtitleChoices(
                            title = uiText(R.string.subtitle_style_background),
                            options = SubtitleBackground.entries,
                            current = draft.background,
                            label = { it.localizedTitle() },
                            onSelect = { draft = draft.copy(background = it) },
                        )
                        SubtitleChoices(
                            title = uiText(R.string.subtitle_style_edge),
                            options = SubtitleEdge.entries,
                            current = draft.edge,
                            label = { it.localizedTitle() },
                            onSelect = { draft = draft.copy(edge = it) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            DialogActionRow {
                DialogActionButton(text = uiText(UiStringKey.Reset), onClick = { draft = SubtitleAppearance() })
                DialogActionButton(text = uiText(UiStringKey.Cancel), onClick = onDismiss)
                DialogActionButton(text = uiText(UiStringKey.Apply), primary = true, onClick = { onApply(draft) })
            }
        },
    )
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun SubtitlePreview(appearance: SubtitleAppearance, height: Dp) {
    val sample = uiText(R.string.subtitle_style_sample)
    val cues = remember(sample) { listOf(Cue.Builder().setText(sample).build()) }
    val backdrop = remember { Brush.linearGradient(listOf(Color(0xFF849BB0), Color(0xFF253546))) }
    AndroidView(
        factory = { SubtitleView(it) },
        modifier = Modifier.fillMaxWidth().height(height).background(backdrop, YummyRadii.mediumShape),
        update = { view ->
            view.applySubtitleAppearance(appearance)
            // A small preview needs its own readable base size, independent of screen height.
            view.setFixedTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f * appearance.sizePercent / 100f)
            view.setCues(cues)
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> SubtitleChoices(
    title: String,
    options: List<T>,
    current: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = YummySpacing.md)) {
        SettingsSectionTitle(title)
        FlowRow(
            modifier = Modifier.selectableGroup().padding(vertical = YummySpacing.xs),
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
        ) {
            options.forEach { option ->
                DialogActionButton(
                    text = label(option),
                    modifier = Modifier.semantics {
                        role = Role.RadioButton
                        selected = option == current
                    },
                    primary = option == current,
                    compact = true,
                    onClick = { onSelect(option) },
                )
            }
        }
    }
}

@Composable
internal fun SubtitleForeground.localizedTitle(): String = uiText(
    when (this) {
        SubtitleForeground.White -> R.string.subtitle_style_white
        SubtitleForeground.Yellow -> R.string.subtitle_style_yellow
        SubtitleForeground.Cyan -> R.string.subtitle_style_cyan
    },
)

@Composable
private fun SubtitleBackground.localizedTitle(): String = uiText(
    when (this) {
        SubtitleBackground.Transparent -> R.string.subtitle_style_transparent
        SubtitleBackground.Translucent -> R.string.subtitle_style_translucent
        SubtitleBackground.Black -> R.string.subtitle_style_black
    },
)

@Composable
private fun SubtitleEdge.localizedTitle(): String = uiText(
    when (this) {
        SubtitleEdge.Outline -> R.string.subtitle_style_outline
        SubtitleEdge.Shadow -> R.string.subtitle_style_shadow
        SubtitleEdge.None -> R.string.subtitle_style_no_edge
    },
)
