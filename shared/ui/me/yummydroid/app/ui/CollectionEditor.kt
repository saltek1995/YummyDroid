package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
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
import me.yummydroid.app.ui.components.LocalFocusRow
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceColor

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
    val dialogTitle = uiText(if (creating) R.string.collection_create else R.string.collection_edit)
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
    val remote = LocalClientInput.current.remote
    val field = Modifier.navigationFocusTarget(textInput = true).fillMaxWidth().padding(1.dp)
    ShelfDialog(
        maxPanelWidth = DefaultShelfDialogWidth,
        onDismissRequest = ::dismiss,
        paneTitle = dialogTitle,
        text = {
            ClientList(
                scroll = list,
                indicateOverflow = true,
                modifier = Modifier.heightIn(max = 520.dp)
                    .onPreviewKeyEvent {
                        if (!it.isCtrlPressed || it.key != Key.Enter && it.key != Key.NumPadEnter) false
                        else {
                            if (it.type == KeyEventType.KeyUp) submit()
                            true
                        }
                    },
            ) {
                item {
                    OutlinedTextField(
                        value = draft.title,
                        colors = shelfFieldColors(),
                        onValueChange = { change(edit.draft.copy(title = it.replace('\n', ' ').replace('\r', ' '))) },
                        enabled = !saving,
                        singleLine = keyboard,
                        maxLines = if (keyboard) 1 else 4,
                        textStyle = MaterialTheme.typography.bodyMedium,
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
                        textStyle = MaterialTheme.typography.bodyMedium,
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
                item { CollectionEntriesHeader(draft.entries.size, !saving) { searching = true } }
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
                            if (keyboard || (remote && draft.entries.size == 1)) cancelFocus.requestFocusSafely()
                            change(edit.draft.withoutEntry(entry.id))
                        },
                    )
                }
            }
        },
        confirmButton = {
            val warning = when {
                conflict -> R.string.collection_conflict
                source == CollectionEditorSource.Failed -> R.string.collection_load_error
                source is CollectionEditorSource.Existing && unavailable ->
                    if (source.collection.editable == null) R.string.collection_incomplete else R.string.collection_edit_unavailable
                failed -> R.string.collection_write_error
                else -> null
            }
            val cancel = uiText(R.string.ui_cancel)
            val primary = uiText(when {
                conflict -> R.string.collection_review
                unavailable -> R.string.ui_refresh
                else -> R.string.collection_save
            })
            CollectionEditorActions(warning?.let { uiText(it) }, conflict) {
                DialogActionButton(cancel, ::dismiss, Modifier.focusRequester(cancelFocus), enabled = !saving)
                when {
                    conflict -> DialogActionButton(primary, { reviewing = true }, primary = true)
                    unavailable -> DialogActionButton(
                        primary, form.refresh, loading = source == CollectionEditorSource.Loading, primary = true,
                    )
                    else -> DialogActionButton(primary, ::submit, enabled = canSave, loading = saving, primary = true)
                }
            }
        },
    )
    if (discarding) {
        CollectionDiscardDialog(dialogTitle, keyboard, dismiss = { discarding = false }, confirm = form.dismiss)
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
private fun CollectionEditorActions(warning: String?, conflict: Boolean, buttons: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        val announcement = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
        if (conflict && warning != null) {
            Row(
                announcement.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            ) {
                Icon(Icons.Default.Info, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text(warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (warning != null) {
            InlineErrorMessage(warning, announcement)
        }
        DialogActionGroup(content = buttons)
    }
}

@Composable
private fun CollectionEntriesHeader(count: Int, enabled: Boolean, onAdd: () -> Unit) {
    val title = "${uiText(R.string.ui_anime)} · $count"
    val add = uiText(R.string.collection_add_anime)
    val heading: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
            Icon(Icons.Default.CollectionsBookmark, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < confirmationWidth(0.dp, title, add)) {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                heading()
                DialogActionButton(add, onAdd, Modifier.fillMaxWidth(), enabled = enabled, compact = true)
            }
        } else {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                heading()
                DialogActionButton(add, onAdd, enabled = enabled, compact = true)
            }
        }
    }
}

@Composable
private fun CollectionSettings(
    base: CollectionDraft,
    draft: CollectionDraft,
    enabled: Boolean,
    edit: (CollectionDraft) -> Unit,
) {
    val visibility: @Composable () -> Unit = {
        val choices = buildList<Pair<Boolean?, String>> {
            if (base.isPublic == null) add(null to uiText(R.string.collection_unspecified_visibility))
            add(false to uiText(R.string.collection_just_me))
            add(true to uiText(R.string.collection_everyone))
        }
        DialogChoiceGroup(uiText(R.string.collection_visibility), choices, draft.isPublic, enabled) {
            edit(draft.copy(isPublic = it))
        }
    }
    val language: @Composable () -> Unit = {
        val languages = buildList<Pair<ContentLanguage?, String>> {
            if (base.language == null) add(null to uiText(R.string.collection_unchanged))
            for (option in ContentLanguage.entries) add(option to option.collectionLabel())
        }
        DialogChoiceGroup(uiText(R.string.collection_language), languages, draft.language, enabled) {
            edit(draft.copy(language = it, unknownLanguage = if (it == null) base.unknownLanguage else null))
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 560.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.lg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) { visibility() }
                Box(Modifier.weight(1.5f)) { language() }
            }
        } else {
            Column(
                modifier = Modifier.padding(top = YummySpacing.sm),
                verticalArrangement = Arrangement.spacedBy(YummySpacing.lg),
            ) {
                visibility()
                language()
            }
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
    val row = remember(index) { BringIntoViewRequester() }
    Row(
        Modifier.fillMaxWidth().bringIntoViewRequester(row).focusGroup()
            .background(yummySurfaceColor(YummySurfaceRole.Panel), YummyRadii.actionShape)
            .padding(start = YummySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("${index + 1}.", Modifier.padding(end = YummySpacing.sm), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        CompositionLocalProvider(LocalFocusRow provides row) {
            if (last > 0) {
                DialogHeaderAction(
                    Icons.Default.KeyboardArrowUp, uiText(R.string.collection_move_up, name),
                    { onMove(-1) }, enabled = enabled && index > 0,
                )
                DialogHeaderAction(
                    Icons.Default.KeyboardArrowDown, uiText(R.string.collection_move_down, name),
                    { onMove(1) }, enabled = enabled && index < last,
                )
            }
            DialogActionIconButton(
                Icons.Default.DeleteOutline, uiText(R.string.collection_remove_anime, name), onRemove, enabled = enabled,
            )
        }
    }
}
