package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

internal fun matchesSubtitleQuery(label: String, language: String?, query: String, locale: Locale): Boolean {
    val needle = query.trim()
    if (needle.isEmpty() || label.contains(needle, ignoreCase = true)) return true
    if (language.isNullOrBlank()) return false
    val trackLocale = Locale.forLanguageTag(language.replace('_', '-'))
    return language.contains(needle, ignoreCase = true) ||
        trackLocale.getDisplayLanguage(locale).contains(needle, ignoreCase = true) ||
        trackLocale.getDisplayLanguage(trackLocale).contains(needle, ignoreCase = true) ||
        trackLocale.getDisplayLanguage(Locale.ENGLISH).contains(needle, ignoreCase = true)
}

@Composable
internal fun SubtitleToolsDialog(
    options: List<SubtitleRow>,
    off: Boolean,
    fileName: String?,
    fileSelected: Boolean,
    delayMs: Int,
    onDelay: (Int) -> Unit,
    loading: Boolean,
    importing: Boolean,
    failure: SubtitleFailure?,
    onSelect: (SubtitleRow?) -> Unit,
    onSelectFile: () -> Unit,
    onOpenDocument: () -> Unit,
    onOpenSearch: (() -> Unit)?,
    retry: (() -> Unit)?,
    onDismiss: () -> Unit,
    onlineFile: Boolean = false,
    downloadsLeft: Int? = null,
) {
    var query by remember { mutableStateOf("") }
    val locale = LocalUiLanguage.current.locale
    val filtered = remember(options, query, locale) {
        options.filter { matchesSubtitleQuery(it.label, it.language, query, locale) }
    }
    val localLabel = fileName?.ifBlank { uiText(R.string.subtitle_local_file) }
    val visibleFile = localLabel?.takeIf { matchesSubtitleQuery(it, null, query, locale) }
    val title = uiText(R.string.ui_subtitles)
    val subtitlesEnabled = fileSelected || !off
    ShelfDialog(
        title = title,
        onDismiss = onDismiss,
        modifier = Modifier.dialogVerticalScroll(rememberScrollState()),
        maxPanelWidth = 480.dp,
    ) {
        Text(
            title,
            modifier = Modifier.padding(horizontal = YummySpacing.sm, vertical = YummySpacing.xs).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        if (options.isNotEmpty() || localLabel != null) {
            SubtitleTrackSearch(query) { query = it }
        }
        SubtitleTrackPicker(
            filtered, locale, query, subtitlesEnabled, visibleFile, fileSelected,
            onlineFile, downloadsLeft, onSelect, onSelectFile,
        )
        if (failure == SubtitleFailure.Track) {
            Text(uiText(R.string.subtitle_track_error), color = MaterialTheme.colorScheme.error)
        }
        if (loading) Text(uiText(R.string.ux_subtitles_loading))
        if (retry != null) {
            DialogMenuRow(Icons.Default.Refresh, uiText(R.string.ux_retry_subtitles), enabled = !importing) {
                onDismiss()
                retry()
            }
        }
        val divider = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
        if (subtitlesEnabled) {
            HorizontalDivider(color = divider)
            SubtitleDelayControl(delayMs, onDelay)
        }
        HorizontalDivider(color = divider)
        SubtitleImportActions(importing, failure, onOpenDocument, onOpenSearch)
    }
}

@Composable
private fun SubtitleTrackSearch(query: String, onChange: (String) -> Unit) {
    val searchLabel = uiText(R.string.subtitle_search)
    OutlinedTextField(
        colors = shelfFieldColors(),
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().navigationFocusTarget(textInput = true)
            .semantics { contentDescription = searchLabel },
        shape = YummyRadii.actionShape,
        placeholder = { Text(searchLabel, style = MaterialTheme.typography.bodyMedium) },
        singleLine = true,
    )
}

@Composable
private fun SubtitleTrackPicker(
    filtered: List<SubtitleRow>,
    locale: Locale,
    query: String,
    subtitlesEnabled: Boolean,
    visibleFile: String?,
    fileSelected: Boolean,
    onlineFile: Boolean,
    downloadsLeft: Int?,
    onSelect: (SubtitleRow?) -> Unit,
    onSelectFile: () -> Unit,
) {
    DialogRadioRow(
        title = uiText(R.string.ui_off),
        selected = !subtitlesEnabled,
        onClick = { onSelect(null) },
    )
    if (visibleFile != null) {
        DialogRadioRow(
            title = visibleFile,
            subtitle = subtitleFileDescription(onlineFile, downloadsLeft),
            selected = fileSelected,
            onClick = onSelectFile,
        )
    }
    if (query.isNotBlank() && filtered.isEmpty() && visibleFile == null) Text(uiText(R.string.ui_nothing_found))
    SubtitleTrackRows(filtered, locale, fileSelected, onSelect)
}

@Composable
private fun subtitleFileDescription(online: Boolean, downloadsLeft: Int?) = when {
    !online -> uiText(R.string.subtitle_local_file)
    downloadsLeft != null -> uiText(R.string.open_subtitles_remaining, downloadsLeft)
    else -> "OpenSubtitles"
}

@Composable
private fun SubtitleTrackRows(
    filtered: List<SubtitleRow>, locale: Locale, fileSelected: Boolean, onSelect: (SubtitleRow) -> Unit,
) {
    filtered.forEach { track ->
        val language = track.language?.let { Locale.forLanguageTag(it).getDisplayLanguage(locale) }
        DialogRadioRow(
            title = track.label,
            subtitle = language?.takeUnless { track.label.contains(it, ignoreCase = true) },
            selected = !fileSelected && track.selected,
            onClick = { onSelect(track) },
        )
    }
}

@Composable
private fun SubtitleImportActions(
    importing: Boolean, failure: SubtitleFailure?, onOpenDocument: () -> Unit, onOpenSearch: (() -> Unit)?,
) {
    DialogMenuRow(
        icon = Icons.Default.FolderOpen,
        label = uiText(R.string.subtitle_open_file),
        enabled = !importing,
        loading = importing,
        onClick = onOpenDocument,
    )
    if (failure == SubtitleFailure.File) {
        Text(uiText(R.string.subtitle_file_error), color = MaterialTheme.colorScheme.error)
    }
    if (onOpenSearch != null) DialogMenuRow(
        icon = Icons.Default.Search,
        label = uiText(R.string.open_subtitles_search),
        enabled = !importing,
        onClick = onOpenSearch,
    )
}

@Composable
private fun SubtitleDelayControl(delayMs: Int, onDelay: (Int) -> Unit) {
    val signed = if (delayMs > 0) "+$delayMs" else delayMs.toString()
    val delayText = uiText(R.string.subtitle_milliseconds, signed)
    SettingsSliderRow(
        title = uiText(R.string.subtitle_delay),
        value = delayMs,
        valueRange = subtitleDelayRangeMs,
        valueStep = SUBTITLE_DELAY_STEP_MS,
        valueText = { delayText },
        slimCentered = true,
        onValueChange = onDelay,
    )
    @Composable
    fun Actions(modifier: Modifier) {
        DialogActionButton(
            text = uiText(R.string.subtitle_earlier),
            modifier = modifier,
            enabled = delayMs > subtitleDelayRangeMs.first,
            compact = true,
            onClick = { onDelay(delayMs - SUBTITLE_DELAY_STEP_MS) },
        )
        DialogActionButton(text = uiText(R.string.ui_reset), modifier = modifier, compact = true, onClick = { onDelay(0) })
        DialogActionButton(
            text = uiText(R.string.subtitle_later),
            modifier = modifier,
            enabled = delayMs < subtitleDelayRangeMs.last,
            compact = true,
            onClick = { onDelay(delayMs + SUBTITLE_DELAY_STEP_MS) },
        )
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val spacing = Arrangement.spacedBy(YummySpacing.sm)
        if (maxWidth < 252.dp * LocalDensity.current.fontScale) {
            Column(verticalArrangement = spacing) { Actions(Modifier.fillMaxWidth()) }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = spacing) { Actions(Modifier.weight(1f)) }
        }
    }
}
