package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.data.CollectionConflictException
import me.yummydroid.app.data.CollectionDraft
import me.yummydroid.app.data.CollectionEntry
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.ViewedCollection
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

internal val collectionEditSaver = listSaver<CollectionEdit?, Any?>(
    save = { edit ->
        if (edit == null) emptyList() else buildList {
            for (version in listOf(edit.baseline, edit.draft)) {
                add(version.title)
                add(version.description)
                add(version.isPublic)
                add(version.language?.name)
                add(version.unknownLanguage)
                add(LongArray(version.entries.size) { version.entries[it].id })
            }
            // Membership comparisons only need IDs. Store display labels once for the offline draft.
            edit.draft.entries.forEach { add(it.title) }
        }
    },
    restore = { fields ->
        val values = fields.iterator()
        fun readDraft(): CollectionDraft = CollectionDraft(
            title = values.next() as String,
            description = values.next() as String,
            isPublic = values.next() as Boolean?,
            language = (values.next() as String?)?.let(ContentLanguage::fromName),
            unknownLanguage = values.next() as String?,
            entries = (values.next() as LongArray).map { CollectionEntry(it, "") },
        )
        val baseline = readDraft()
        val draft = readDraft()
        CollectionEdit(baseline, draft.copy(entries = draft.entries.map { it.copy(title = values.next() as String) }))
    },
)

@Composable
internal fun rememberCollectionEditState() =
    rememberSaveable(stateSaver = collectionEditSaver) { mutableStateOf<CollectionEdit?>(null) }

internal class CollectionEdit(baseline: CollectionDraft, draft: CollectionDraft = baseline) {
    var baseline by mutableStateOf(baseline)
        private set
    var draft by mutableStateOf(draft)

    fun hasEdits(): Boolean =
        draft.copy(entries = baseline.entries) != baseline ||
            draft.entries.map(CollectionEntry::id) != baseline.entries.map(CollectionEntry::id)

    // On conflict leave both versions intact. Only the review dialog may replace the old baseline.
    fun merge(latest: CollectionDraft) {
        val merged = draft.rebase(baseline, latest) ?: return
        resolve(latest, merged)
    }

    fun resolve(latest: CollectionDraft, selected: CollectionDraft) {
        baseline = latest
        draft = selected
    }

    suspend fun resolveEntryTitle(animeId: Long?, load: suspend (Long) -> String) {
        if (animeId == null || draft.entries.none { it.id == animeId && it.title == "#$animeId" }) return
        val title = try {
            load(animeId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return
        }
        draft = draft.copy(entries = draft.entries.map {
            if (it.id == animeId && it.title == "#$animeId") it.copy(title = title) else it
        })
    }
}

internal sealed interface CollectionEditorSource {
    data object New : CollectionEditorSource
    data object Loading : CollectionEditorSource
    data object Failed : CollectionEditorSource
    data class Existing(val collection: ViewedCollection) : CollectionEditorSource
}

@Composable
internal fun CollectionEditor(client: ClientCollectionSource, form: CollectionPageEdit) {
    val viewerId = checkNotNull(client.viewer)
    val edit = form.edit
    val source = when (val original = form.original) {
        null -> CollectionEditorSource.New
        is LoadState.Ready -> CollectionEditorSource.Existing(original.data)
        is LoadState.Error -> CollectionEditorSource.Failed
        LoadState.Loading -> CollectionEditorSource.Loading
    }
    LaunchedEffect(edit, form.animeId) {
        edit.resolveEntryTitle(form.animeId, client.loadTitle)
    }
    val creating = source == CollectionEditorSource.New
    val current = (source as? CollectionEditorSource.Existing)?.collection?.takeIf { it.canEdit(viewerId) }
    val latest = current?.editable
    val conflict = latest != null && latest != edit.baseline
    val unavailable = !creating && latest == null
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var reviewing by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val list = rememberLazyListState()
    val cancelFocus = remember { FocusRequester() }
    val heading = uiText(if (creating) R.string.collection_create else R.string.collection_edit)
    val draft = edit.draft
    val canSave = !conflict && !unavailable && remember(draft, latest) { draft.canSaveOver(latest) }
    val publish by rememberUpdatedState(form.saved)
    val reportConflict by rememberUpdatedState(form.conflict)

    fun change(value: CollectionDraft) {
        if (saving) return
        edit.draft = value
        failed = false
    }

    fun dismiss() {
        if (saving) return
        if (edit.hasEdits()) discarding = true else form.dismiss()
    }

    fun submit() {
        if (saving || !canSave) return
        failed = false
        saving = true
    }

    LaunchedEffect(saving) {
        if (!saving) return@LaunchedEffect
        val id = try {
            form.save(draft)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (changed: CollectionConflictException) {
            coroutineContext.ensureActive()
            saving = false
            reportConflict(changed.latest)
            return@LaunchedEffect
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            saving = false
            failed = true
            return@LaunchedEffect
        }
        coroutineContext.ensureActive()
        publish(id)
    }

    val keyboard = LocalClientInput.current.mouse
    val field = Modifier.navigationFocusTarget(textInput = true).fillMaxWidth().padding(1.dp)
    ShelfDialog(
        maxPanelWidth = DefaultShelfDialogWidth,
        onDismissRequest = ::dismiss,
        paneTitle = heading,
        text = {
            LazyColumn(
                state = list,
                modifier = Modifier.navigationScrollRegion(list).fillMaxWidth().heightIn(max = 520.dp)
                    .onPreviewKeyEvent {
                        if (!it.isCtrlPressed || it.key != Key.Enter && it.key != Key.NumPadEnter) false
                        else {
                            if (it.type == KeyEventType.KeyUp) submit()
                            true
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            ) {
                item {
                    OutlinedTextField(
                        value = draft.title,
                        colors = shelfFieldColors(),
                        onValueChange = { change(edit.draft.copy(title = it.replace('\n', ' ').replace('\r', ' '))) },
                        enabled = !saving,
                        singleLine = keyboard,
                        maxLines = if (keyboard) 1 else 4,
                        isError = draft.title.isBlank() &&
                            (draft.title.isNotEmpty() || edit.baseline.title.isNotBlank()),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        label = { Text(uiText(R.string.collection_title)) },
                        modifier = field.navigationEntryFocus(keyboard),
                        shape = YummyRadii.actionShape,
                    )
                }
                item {
                    OutlinedTextField(
                        value = draft.description,
                        colors = shelfFieldColors(),
                        onValueChange = { change(edit.draft.copy(description = it)) },
                        enabled = !saving,
                        label = { Text(uiText(R.string.collection_description)) },
                        minLines = 2,
                        maxLines = 5,
                        modifier = field,
                        shape = YummyRadii.actionShape,
                    )
                }
                item { CollectionSettings(edit.baseline, draft, !saving, ::change) }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${uiText(R.string.ui_anime)} · ${draft.entries.size}",
                            Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                        )
                        DialogActionButton(
                            uiText(R.string.collection_add_anime), { searching = true },
                            enabled = !saving,
                        )
                    }
                }
                itemsIndexed(draft.entries, key = { _, entry -> entry.id }) { index, entry ->
                    CollectionEntryRow(
                        entry, index, draft.entries.lastIndex, !saving,
                        onMove = { step ->
                            val entries = edit.draft.entries.toMutableList()
                            val from = entries.indexOfFirst { it.id == entry.id }
                            if (from >= 0 && from + step in entries.indices) {
                                entries.add(from + step, entries.removeAt(from))
                                change(edit.draft.copy(entries = entries))
                            }
                        },
                        onRemove = {
                            // A row can disappear together with the last focus target in the viewport.
                            if (keyboard) cancelFocus.requestFocusSafely()
                            change(edit.draft.withoutEntry(entry.id))
                        },
                    )
                }
            }
        },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val warning = when {
                    conflict -> R.string.collection_conflict
                    source == CollectionEditorSource.Failed -> R.string.collection_load_error
                    source is CollectionEditorSource.Existing && unavailable ->
                        if (source.collection.editable == null) R.string.collection_incomplete else R.string.collection_edit_unavailable
                    failed -> R.string.collection_write_error
                    else -> null
                }
                if (warning != null) {
                    Text(uiText(warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                DialogActionRow {
                    DialogActionButton(uiText(R.string.ui_cancel), ::dismiss, Modifier.focusRequester(cancelFocus), enabled = !saving)
                    when {
                        conflict -> DialogActionButton(
                            uiText(R.string.collection_review), { reviewing = true }, primary = true,
                        )
                        unavailable -> DialogActionButton(
                            uiText(R.string.ui_refresh), form.refresh,
                            loading = source == CollectionEditorSource.Loading, primary = true,
                        )
                        else -> DialogActionButton(
                            uiText(R.string.collection_save), ::submit, enabled = canSave, loading = saving, primary = true,
                        )
                    }
                }
            }
        },
    )
    if (discarding) {
        CollectionDiscardDialog(heading, keyboard, dismiss = { discarding = false }, confirm = form.dismiss)
    }
    if (reviewing && conflict) {
        CollectionConflictReview(
            edit, latest, onDismiss = { reviewing = false },
            onResolve = {
                edit.resolve(latest, it)
                reviewing = false
                failed = false
                list.requestScrollToItem(0)
            },
        )
    }
    if (searching) {
        val selected = remember(draft.entries) { draft.entries.mapTo(mutableSetOf(), CollectionEntry::id) }
        CollectionLookupDialog(
            client.lookup, selected, onDismiss = { searching = false },
            onPick = { change(edit.draft.withEntry(CollectionEntry(it.id, it.title))) },
            onRemove = { change(edit.draft.withoutEntry(it)) },
        )
    }
}

@Composable
private fun CollectionSettings(
    base: CollectionDraft,
    draft: CollectionDraft,
    enabled: Boolean,
    edit: (CollectionDraft) -> Unit,
) {
    if (base.isPublic == null) {
        CollectionChoices(
            uiText(R.string.collection_visibility),
            listOf(
                null to uiText(R.string.collection_unspecified_visibility),
                false to uiText(R.string.collection_just_me),
                true to uiText(R.string.collection_everyone),
            ),
            draft.isPublic, enabled, compact = false,
        ) { edit(draft.copy(isPublic = it)) }
    } else {
        SettingsSwitchRow(uiText(R.string.collection_public), draft.isPublic == true, enabled, null) {
            edit(draft.copy(isPublic = it))
        }
    }
    val languages = buildList<Pair<ContentLanguage?, String>> {
        if (base.language == null) add(null to uiText(R.string.collection_unchanged))
        for (language in ContentLanguage.entries) add(language to language.collectionLabel())
    }
    CollectionChoices(
        uiText(R.string.collection_language), languages, draft.language, enabled, compact = !LocalClientInput.current.mouse,
    ) {
        edit(draft.copy(language = it, unknownLanguage = if (it == null) base.unknownLanguage else null))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> CollectionChoices(
    title: String, choices: List<Pair<T, String>>, value: T, enabled: Boolean, compact: Boolean, pick: (T) -> Unit,
) {
    if (compact) Text(title, style = MaterialTheme.typography.labelLarge)
    val gap = if (compact) 6.dp else YummySpacing.sm
    FlowRow(
        Modifier.fillMaxWidth(),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        if (!compact) Text(title, style = MaterialTheme.typography.titleSmall)
        for ((option, label) in choices) {
            val chosen = value == option
            DialogActionButton(
                label, { pick(option) }, Modifier.semantics { selected = chosen },
                primary = chosen, compact = compact, enabled = enabled,
            )
        }
    }
}

@Composable
internal fun ContentLanguage.collectionLabel(): String = uiText(
    when (this) {
        ContentLanguage.Russian -> R.string.ui_language_russian
        ContentLanguage.English -> R.string.collection_language_english
        ContentLanguage.Ukrainian -> R.string.collection_language_ukrainian
    },
)

@Composable
private fun CollectionEntryRow(
    entry: CollectionEntry, index: Int, last: Int, enabled: Boolean,
    onMove: (Int) -> Unit, onRemove: () -> Unit,
) {
    val name = entry.title.ifBlank { "#${entry.id}" }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("${index + 1}.", Modifier.padding(end = YummySpacing.sm), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        DialogHeaderAction(
            Icons.Default.KeyboardArrowUp, uiText(R.string.collection_move_up, name),
            { onMove(-1) }, enabled = enabled && index > 0,
        )
        DialogHeaderAction(
            Icons.Default.KeyboardArrowDown, uiText(R.string.collection_move_down, name),
            { onMove(1) }, enabled = enabled && index < last,
        )
        DialogActionIconButton(
            Icons.Default.Close, uiText(R.string.collection_remove_anime, name), onRemove, enabled = enabled,
        )
    }
}
