package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import me.yummydroid.app.R
import me.yummydroid.app.data.OwnedPost
import me.yummydroid.app.data.PostCategory
import me.yummydroid.app.data.PostDraft
import me.yummydroid.app.data.ReadingAnime
import me.yummydroid.app.ui.theme.YummySpacing

private enum class PostFocus { Title, Body, AddAnime }

private val linkedAnimeSaver = listSaver<List<ReadingAnime>, Any>(
    // listSaver uses null for an empty list. Retain the difference between clearing links and never editing them.
    save = { entries -> listOf(entries.size) + entries.flatMap { listOf(it.id, it.title) } },
    restore = { values -> values.drop(1).chunked(2).map { ReadingAnime(it[0] as Long, it[1] as String) } },
)

@Composable
internal fun ReadingPostEditor(
    lookup: CollectionLookup, loadCategories: suspend () -> List<PostCategory>,
    original: OwnedPost?, anime: ReadingAnime?, onDismiss: () -> Unit, save: suspend (PostDraft) -> Unit,
) = key(original?.id, anime?.id) {
    val initial = remember { original?.original ?: PostDraft(anime = listOfNotNull(anime)) }
    PostEditorForm(lookup, loadCategories, initial, original == null, original?.formatted == true, onDismiss, save)
}

private class PostValidation(
    initial: PostDraft, current: PostDraft, categories: List<PostCategory>?, creating: Boolean,
) {
    // Match PostSession's PATCH semantics. A renamed anime is still the same link.
    val textChanged = current.text.trim() != initial.text.trim()
    val changed = current.title.trim() != initial.title.trim() || textChanged ||
        current.categoryId != initial.categoryId || current.anime.map { it.id } != initial.anime.map { it.id }
    private val blankTitle = current.title.isBlank()
    private val blankText = current.text.isBlank() && (creating || textChanged)
    private val validCategory = !creating && current.categoryId == initial.categoryId ||
        categories.orEmpty().any { it.id == current.categoryId }
    val valid = changed && !blankTitle && !blankText && validCategory
    val titleError = blankTitle && (current.title.isNotEmpty() || !creating)
    val textError = blankText && (current.text.isNotEmpty() || !creating)
}

private class PostCategoryCatalog {
    var categories by mutableStateOf<List<PostCategory>?>(null)
    var attempt by mutableIntStateOf(0)
}

// Load once per draft, including while a confirmation or anime lookup owns the dialog.
@Composable
private fun rememberPostCategories(loadCategories: suspend () -> List<PostCategory>): PostCategoryCatalog {
    val catalog = remember { PostCategoryCatalog() }
    LaunchedEffect(catalog.attempt) {
        catalog.categories = null
        catalog.categories = try {
            loadCategories()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }
    return catalog
}

@Composable
internal fun PostEditorForm(
    lookup: CollectionLookup, loadCategories: suspend () -> List<PostCategory>,
    initial: PostDraft, creating: Boolean, formatted: Boolean, onDismiss: () -> Unit,
    save: suspend (PostDraft) -> Unit,
) {
    var title by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(initial.title)) }
    var text by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(initial.text)) }
    var category by rememberSaveable { mutableStateOf(initial.categoryId) }
    var linked by rememberSaveable(stateSaver = linkedAnimeSaver) { mutableStateOf(initial.anime) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var lastFocus by remember { mutableStateOf(PostFocus.Title) }

    val catalog = rememberPostCategories(loadCategories)
    val validation = PostValidation(initial, PostDraft(title.text, text.text, category, linked), catalog.categories, creating)
    ReadingEditorDialog(
        kind = ReadingEditorKind.Post,
        creating = creating, changed = validation.changed, valid = validation.valid,
        replacesFormatting = formatted && validation.textChanged, onDismiss = onDismiss, searching = searching,
        save = { save(PostDraft(title.text, text.text, category, linked)) },
    ) { saving ->
        val entry = remember { lastFocus }
        fun Modifier.focus(field: PostFocus) = navigationEntryFocus(entry == field && !saving)
            .onFocusChanged { if (it.isFocused) lastFocus = field }
        ReadingTextField(
            title, { title = it }, uiText(R.string.reading_post_title), saving,
            isError = validation.titleError,
            modifier = Modifier.focus(PostFocus.Title), singleLine = true,
        )
        ReadingTextField(
            text, { text = it }, uiText(R.string.reading_post_text), saving,
            isError = validation.textError,
            modifier = Modifier.focus(PostFocus.Body),
        )
        PostCategories(
            catalog.categories, category, initial.categoryId, creating, saving,
            onSelect = { category = it }, onRetry = { catalog.attempt++ },
        )
        val keyboard = LocalSoftwareKeyboardController.current
        PostLinks(
            linked, saving,
            addAnime = { modifier ->
                DialogActionButton(
                    uiText(R.string.collection_add_anime),
                    onClick = { keyboard?.hide(); lastFocus = PostFocus.AddAnime; searching = true },
                    modifier = modifier.focus(PostFocus.AddAnime), enabled = !saving,
                )
            },
            onRemove = { linked = linked - it },
        )
    }
    if (searching) {
        val selected = remember(linked) { linked.mapTo(mutableSetOf(), ReadingAnime::id) }
        CollectionLookupDialog(
            lookup = lookup, selected = selected, onDismiss = { searching = false },
            onPick = { anime ->
                if (linked.none { it.id == anime.id }) linked = linked + ReadingAnime(anime.id, anime.title)
            },
        )
    }
}

// An existing post can keep its category even when that category is absent from the choices.
private fun List<PostCategory>?.needsOriginalCategory(initialId: Int?, compact: Boolean) =
    orEmpty().none { it.id == initialId } && (compact || !isNullOrEmpty())

@Composable
private fun CategoryLoadStatus(categories: List<PostCategory>?, compact: Boolean, onRetry: () -> Unit) {
    when {
        categories == null -> ReadingProgress()
        categories.isEmpty() -> if (compact) ReadingRetry(false, onRetry) else {
            ReadingError(uiText(R.string.reading_category_failed))
            DialogActionButton(uiText(R.string.ui_retry), onRetry, compact = true)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PostCategories(
    categories: List<PostCategory>?, selectedId: Int?, initialId: Int?, creating: Boolean, saving: Boolean,
    onSelect: (Int?) -> Unit, onRetry: () -> Unit,
) {
    val compact = currentWindowSizeDp().width < 560.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val label = uiText(R.string.reading_category)
    if (compact) Text(label, style = MaterialTheme.typography.labelLarge)
    FlowRow(
        Modifier.fillMaxWidth(),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else YummySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!compact) Text(label, style = MaterialTheme.typography.titleSmall)
        CategoryLoadStatus(categories, compact, onRetry)
        @Composable fun Choice(title: String, id: Int?) {
            val chosen = selectedId == id
            DialogActionButton(
                title, { onSelect(id) }, Modifier.semantics { selected = chosen },
                primary = chosen, enabled = !saving, compact = compact,
            )
        }
        if (!creating && categories.needsOriginalCategory(initialId, compact)) {
            Choice(uiText(R.string.reading_keep_category), initialId)
        }
        for (choice in categories.orEmpty()) Choice(choice.title, choice.id)
    }
}

@Composable
private fun PostLinks(
    linked: List<ReadingAnime>, saving: Boolean,
    addAnime: @Composable (Modifier) -> Unit, onRemove: (ReadingAnime) -> Unit,
) {
    val heading = currentWindowSizeDp().width >= 420.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    if (heading) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(uiText(R.string.reading_anime_count, linked.size), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            addAnime(Modifier)
        }
    }
    for (entry in linked) key(entry.id) {
        val name = entry.title.ifBlank { uiText(R.string.reading_anime_id, entry.id) }
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            DialogActionIconButton(
                Icons.Default.Close, uiText(R.string.reading_unlink_anime, name),
                onClick = { onRemove(entry) }, enabled = !saving,
            )
        }
    }
    if (!heading) addAnime(Modifier.fillMaxWidth())
}
