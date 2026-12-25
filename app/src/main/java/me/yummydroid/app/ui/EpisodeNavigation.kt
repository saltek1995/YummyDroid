package me.yummydroid.app.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.matchingVoiceTitle
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.yummyActionSurfaceColor

internal fun episodeJumpIndex(videos: List<VideoVariant>, input: String): Int? {
    val number = input.trim().replace(',', '.')
    if (number.isEmpty()) return null
    return videos.indices.firstOrNull {
        videos.episodeNumberAt(it).replace(',', '.').equals(number, ignoreCase = true)
    }
}

@Composable
internal fun EpisodeJumpDialog(
    videos: List<VideoVariant>,
    layout: EpisodeGridLayout,
    onSelect: (Int) -> Unit,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    val television = LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    var focusRange by remember { mutableStateOf(television) }
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = layout.normalizedPage)
    val choose = {
        val target = episodeJumpIndex(videos, query)
        if (target == null) invalid = true else onSelect(target)
    }
    ShelfDialog(
        title = { Text(uiText(R.string.ux_jump_episode)) },
        icon = Icons.AutoMirrored.Filled.PlaylistPlay,
        maxPanelWidth = 540.dp,
        onDismissRequest = onClose,
        text = {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Keep a row of ranges reachable when the keyboard shortens the viewport.
                val viewport = constraints.maxHeight
                val scroll = rememberScrollState()
                Layout(modifier = Modifier.navigationVerticalScroll(scroll), content = {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it; invalid = false },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                            .onFocusChanged { if (it.hasFocus) focusRange = false }
                            .navigationKeyPolicy { event ->
                                if (event.key != Key.Enter && event.key != Key.NumPadEnter) false else {
                                    if (event.type == KeyEventType.KeyDown) choose()
                                    true
                                }
                            }.navigationFocusTarget(textInput = true),
                        label = { Text(uiText(R.string.ux_episode_number)) },
                        trailingIcon = {
                            IconButton(
                                onClick = choose,
                                enabled = query.isNotBlank(),
                                shape = YummyRadii.actionShape,
                                modifier = Modifier.navigationFocusTarget(enabled = query.isNotBlank()),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, uiText(R.string.ux_jump_episode))
                            }
                        },
                        isError = invalid,
                        supportingText = if (invalid) { { Text(uiText(R.string.ux_episode_missing)) } } else null,
                        keyboardActions = KeyboardActions(onGo = { choose() }),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Go),
                    )
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(104.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)),
                        state = grid,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth().navigationScrollRegion(grid).heightIn(max = 300.dp),
                    ) {
                        items(layout.pageCount) { page ->
                            val start = page * layout.pageSize
                            val end = minOf(start + layout.pageSize, videos.size) - 1
                            val first = videos.episodeNumberAt(start)
                            val last = videos.episodeNumberAt(end)
                            DialogActionButton(
                                text = if (start == end) first else "$first–$last",
                                primary = page == layout.normalizedPage,
                                modifier = Modifier.navigationEntryFocus(focusRange && page == layout.normalizedPage, page),
                                compact = true,
                                onClick = { onSelect(start) },
                            )
                        }
                    }
                }) { children, constraints ->
                    // Keep the input mounted and focused while the IME changes the available height.
                    val width = constraints.maxWidth
                    val inline = viewport < 170.dp.roundToPx() && width >= 420.dp.roundToPx()
                    val fieldWidth = if (inline) {
                        // Leave space for the label, its insets and the Go button at larger text sizes.
                        (72.dp.toPx() + 110.dp.toPx() * fontScale).toInt().coerceIn(
                            (width * 0.43f).toInt(), (width * 0.56f).toInt(),
                        )
                    } else width
                    val field = children[0].measure(constraints.copy(minWidth = 0, maxWidth = fieldWidth))
                    val x = if (inline) field.width + 12.dp.roundToPx() else 0
                    val y = if (inline) 0 else field.height + 8.dp.roundToPx()
                    val ranges = children[1].measure(
                        constraints.copy(minWidth = 0, maxWidth = width - x, minHeight = 0, maxHeight = (viewport - y).coerceAtLeast(64.dp.roundToPx())),
                    )
                    layout(width, maxOf(field.height, y + ranges.height)) {
                        field.placeRelative(0, 0)
                        ranges.placeRelative(x, y)
                    }
                }
            }
        },
        confirmButton = null,
    )
}

@Composable
internal fun EpisodeVoiceSelector(
    videos: List<VideoVariant>,
    selectedVoice: String,
    modifier: Modifier,
    onSelectGroup: (String) -> Unit,
) {
    val voices = remember(videos) { videos.groupBy(VideoVariant::downloadPlanVoiceKey) }
    val active = voices[selectedVoice] ?: voices.values.first()
    var open by remember { mutableStateOf(false) }
    @Composable
    fun voiceLabel(variants: List<VideoVariant>): String {
        val first = variants.first()
        val external = remember(variants) { variants.all { it.isExternalYouTube } }
        return first.matchingVoiceTitle + " · " + first.downloadVoiceSubtitle(variants) +
            if (external) " · YouTube ↗" else ""
    }
    val label = voiceLabel(active)
    if (voices.size > 1) {
        val description = uiText(R.string.ux_voice, label)
        Row(modifier.background(yummyActionSurfaceColor(), YummyRadii.actionShape)
            .dpadClickable(YummyRadii.actionShape) { open = true }
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.RecordVoiceOver, description, tint = MaterialTheme.colorScheme.primary)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Icon(Icons.Default.ExpandMore, null)
        }
        if (open) SettingsPickerDialog(
            title = uiText(UiStringKey.ChooseVoice), options = voices.keys.toList(), selected = selectedVoice,
            optionTitle = { key -> voiceLabel(voices.getValue(key)) },
            onSelected = { key -> if (key != selectedVoice) onSelectGroup(voices.getValue(key).first().groupKey) },
            onDismiss = { open = false },
        )
    } else Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
