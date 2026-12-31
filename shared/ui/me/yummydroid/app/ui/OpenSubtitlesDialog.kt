package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.R
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.OpenSubtitleException
import me.yummydroid.app.data.OpenSubtitleFailure
import me.yummydroid.app.data.OpenSubtitleMatch
import me.yummydroid.app.data.OpenSubtitlePage
import me.yummydroid.app.data.OpenSubtitleQuery
import me.yummydroid.app.data.OpenSubtitles
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun <T : Any> OpenSubtitlesDialog(
    service: OpenSubtitles,
    initialTitle: String,
    initialEpisode: String,
    initialLanguage: String,
    loadedId: Int?,
    decode: (ByteArray, String) -> T,
    onSelect: suspend (id: Int, file: SubtitleFile<T>?, remaining: Int?) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val select by rememberUpdatedState(onSelect)
    var hasKey by remember(service) { mutableStateOf(service.hasKey()) }
    var editingKey by remember { mutableStateOf(!hasKey) }
    var title by remember { mutableStateOf(initialTitle.take(200)) }
    var language by remember { mutableStateOf(initialLanguage) }
    var episode by remember {
        mutableStateOf(initialEpisode.trim().toIntOrNull()?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var series by remember { mutableStateOf(episode.isNotEmpty()) }
    var season by remember { mutableStateOf("1") }
    var results by remember { mutableStateOf<OpenSubtitlePage?>(null) }
    var page by remember { mutableIntStateOf(1) }
    var busy by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<Exception?>(null) }
    val query = OpenSubtitleQuery(
        title.trim(), language.trim().lowercase(),
        if (series) season.toIntOrNull() else null,
        if (series) episode.toIntOrNull() else null,
    )

    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure
            } finally {
                busy = false
                downloading = null
            }
        }
    }

    fun search(number: Int) = perform {
        results = service.search(query, number)
        page = number
    }

    fun download(match: OpenSubtitleMatch) = perform {
        if (match.fileId == loadedId) {
            select(match.fileId, null, null)
        } else {
            downloading = match.fileId
            val download = service.download(match.fileId)
            val file = withContext(Dispatchers.Default) {
                try {
                    SubtitleFile(
                        "${match.language.uppercase()} · ${match.name}",
                        decode(download.bytes, "online.srt"),
                    )
                } catch (_: RuntimeException) {
                    throw OpenSubtitleException(OpenSubtitleFailure.File)
                }
            }
            select(match.fileId, file, download.remaining)
        }
    }

    fun back() {
        error = null
        when {
            busy -> {
                scope.cancel()
                onBack()
            }
            results != null -> results = null
            editingKey && hasKey -> editingKey = false
            else -> onBack()
        }
    }

    ShelfDialog(
        maxPanelWidth = 500.dp,
        paneTitle = "OpenSubtitles",
        onDismissRequest = ::back,
        confirmButton = null,
        text = {
            val found = results
            Column(
                modifier = Modifier.fillMaxWidth().dialogVerticalScroll(
                    key(editingKey, found != null, page, error) { rememberScrollState() },
                ),
                verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            ) {
                error?.let { OpenSubtitleErrorText(it) }
                when {
                    editingKey -> OpenSubtitleKeyForm(
                        hasKey = hasKey,
                        busy = busy,
                        onSave = { value ->
                            perform {
                                service.saveKey(value)
                                hasKey = true
                                editingKey = false
                            }
                        },
                        onForget = {
                            perform {
                                service.forgetKey()
                                hasKey = false
                            }
                        },
                    )
                    found != null -> {
                        Text(
                            if (found.matches.isEmpty()) uiText(R.string.ui_nothing_found)
                            else uiText(R.string.open_subtitles_pick),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        DialogActionButton(text = uiText(R.string.open_subtitles_edit), enabled = !busy, onClick = ::back)
                        found.matches.forEach { match ->
                            val info = listOfNotNull(
                                match.language.uppercase(), match.title,
                                match.downloads?.let { uiText(R.string.open_subtitles_downloads, it) },
                            )
                            DialogMenuRow(
                                icon = if (loadedId == match.fileId) Icons.Default.Subtitles else Icons.Default.Download,
                                label = match.name,
                                subtitle = info.joinToString(" · "),
                                loading = downloading == match.fileId,
                                enabled = !busy,
                                onClick = { download(match) },
                            )
                        }
                        DialogActionGroup {
                            if (page > 1) DialogActionButton(
                                text = uiText(R.string.open_subtitles_previous),
                                enabled = !busy,
                                onClick = { search(page - 1) },
                            )
                            if (found.hasNext) DialogActionButton(
                                text = uiText(R.string.open_subtitles_next),
                                enabled = !busy,
                                loading = busy && downloading == null,
                                onClick = { search(page + 1) },
                            )
                        }
                    }
                    else -> {
                        Text(uiText(R.string.open_subtitles_privacy), style = MaterialTheme.typography.bodySmall)
                        OpenSubtitleField(title, uiText(R.string.open_subtitles_title), busy) { title = it.take(200) }
                        DialogActionGroup {
                            DialogActionButton(
                                text = uiText(R.string.open_subtitles_movie), primary = !series, enabled = !busy,
                                onClick = { series = false },
                            )
                            DialogActionButton(
                                text = uiText(R.string.open_subtitles_series), primary = series, enabled = !busy,
                                onClick = { series = true },
                            )
                        }
                        if (series) {
                            Row(horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                                OpenSubtitleField(season, uiText(R.string.open_subtitles_season), busy, Modifier.weight(1f), true) {
                                    season = it
                                }
                                OpenSubtitleField(episode, uiText(R.string.ui_episode), busy, Modifier.weight(1f), true) {
                                    episode = it
                                }
                            }
                        }
                        OpenSubtitleField(language, uiText(R.string.open_subtitles_language), busy) {
                            language = it.take(8)
                        }
                        DialogActionGroup {
                            ContentLanguage.entries.forEach { option ->
                                DialogActionButton(
                                    text = option.apiCode.uppercase(), primary = option.apiCode == query.language,
                                    enabled = !busy, compact = true, onClick = { language = option.apiCode },
                                )
                            }
                        }
                        DialogActionButton(
                            text = uiText(R.string.ui_search),
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy && query.valid && (!series || query.episode != null),
                            primary = true,
                            loading = busy,
                            onClick = { search(1) },
                        )
                        DialogActionButton(
                            text = uiText(R.string.open_subtitles_manage), enabled = !busy,
                            onClick = {
                                error = null
                                editingKey = true
                            },
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun OpenSubtitleField(
    value: String,
    label: String,
    busy: Boolean,
    modifier: Modifier = Modifier,
    numeric: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        shape = YummyRadii.actionShape,
        value = value,
        colors = shelfFieldColors(),
        onValueChange = { if (!numeric || (it.length <= 6 && it.all(Char::isDigit))) onChange(it) },
        modifier = modifier.fillMaxWidth().navigationFocusTarget(enabled = !busy, textInput = true),
        enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
        label = { Text(label) },
        singleLine = true,
    )
}

@Composable
private fun OpenSubtitleKeyForm(hasKey: Boolean, busy: Boolean, onSave: (String) -> Unit, onForget: () -> Unit) {
    // Keep typed secrets out of saved instance state. Never prefill a previously stored key.
    val key = remember { TextFieldState() }
    Text(uiText(R.string.open_subtitles_key_hint), style = MaterialTheme.typography.bodySmall)
    OutlinedSecureTextField(
        state = key,
        colors = shelfFieldColors(),
        enabled = !busy,
        textObfuscationMode = TextObfuscationMode.Hidden,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        label = { Text(uiText(R.string.open_subtitles_key)) },
        modifier = Modifier.fillMaxWidth().navigationFocusTarget(enabled = !busy, textInput = true),
    )
    DialogActionGroup {
        if (hasKey) DialogActionButton(
            text = uiText(R.string.open_subtitles_forget),
            enabled = !busy,
            onClick = {
                key.clearText()
                onForget()
            },
        )
        DialogActionButton(
            text = uiText(R.string.open_subtitles_save),
            enabled = !busy && key.text.isNotBlank(),
            primary = true,
            loading = busy,
            onClick = { onSave(key.text.toString()) },
        )
    }
}

@Composable
private fun OpenSubtitleErrorText(error: Exception) {
    val failure = error as? OpenSubtitleException
    val message = when (failure?.failure) {
        OpenSubtitleFailure.Key -> uiText(R.string.open_subtitles_key_error)
        OpenSubtitleFailure.Storage -> uiText(R.string.open_subtitles_storage_error)
        OpenSubtitleFailure.Quota -> uiText(R.string.open_subtitles_quota)
        OpenSubtitleFailure.Rate -> failure.retrySeconds?.let { uiText(R.string.open_subtitles_wait, it) }
            ?: uiText(R.string.open_subtitles_rate)
        OpenSubtitleFailure.File -> uiText(R.string.open_subtitles_file_error)
        else -> uiText(R.string.open_subtitles_error)
    }
    Text(message, color = MaterialTheme.colorScheme.error)
}
