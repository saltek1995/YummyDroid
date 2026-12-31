package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.CatalogPageRequest
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.isValidCatalogQuery
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

internal class CollectionLookup(
    val load: suspend (CatalogPageRequest) -> RepositoryContent<List<Anime>>,
)

internal class CollectionLookupState(private val lookup: CollectionLookup, initialQuery: String = "") {
    var query by mutableStateOf(initialQuery)
        private set
    var results by mutableStateOf<CommunityFeed<Anime>?>(null)
        private set
    val canSearch get() = query.isNotBlank() && isValidCatalogQuery(query) && results?.loading != true

    fun edit(value: String) {
        if (value.trim() != query.trim()) results = null
        query = value
    }

    fun search() {
        if (!canSearch) return
        // A late response can update only its own feed. Offsets count even hidden and invalid rows.
        val term = query.trim()
        val received = mutableSetOf<Long>()
        results = CommunityFeed(Anime::id) { offset ->
            val response = lookup.load(CatalogPageRequest(term, BrowseFilters(), offset, SitePageSize))
            val rows = response.value
            val next = response.page?.nextOffset ?: (offset + rows.size)
            val more = response.page?.canLoadMore ?: (rows.size >= SitePageSize)
            // A filtered page can be empty, but a server repeating the same page must stop.
            val progress = rows.isEmpty() || received.addAll(rows.map(Anime::id))
            CommunityBatch(rows.filter { it.title.isNotBlank() }, next.takeIf { more && progress })
        }
    }
}

@Composable
internal fun CollectionLookupDialog(
    lookup: CollectionLookup,
    selected: Set<Long>,
    onDismiss: () -> Unit,
    onPick: (Anime) -> Unit,
    onRemove: ((Long) -> Unit)? = null,
) {
    val state = rememberSaveable(lookup, saver = Saver<CollectionLookupState, String>(
        save = { it.query },
        restore = { CollectionLookupState(lookup, it) },
    )) { CollectionLookupState(lookup) }
    // Only entries added during this visit can be toggled. Keep them visible across searches and rotation.
    val original = rememberSaveable(lookup) { if (onRemove != null) selected.toLongArray() else longArrayOf() }
    val excluded = remember(original) { original.toSet() }
    val selectedLabel = uiText(if (onRemove != null) R.string.lookup_in_collection else R.string.lookup_in_post)
    LaunchedEffect(state, state.query.trim()) {
        if (state.canSearch && state.results == null) {
            delay(300)
            if (state.results == null) state.search()
        }
    }
    val feed = state.results
    val rows = remember(feed?.rows, excluded) { feed?.rows.orEmpty().filterNot { it.id in excluded } }
    val columns = rows.size.coerceIn(2, 4)
    val cellWidth = 154.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.65f)
    val width = cellWidth * columns + CatalogGridGap * (columns - 1) + YummySpacing.lg * 2
    ShelfDialog(uiText(R.string.collection_add_anime), onDismiss, maxPanelWidth = minOf(width, DefaultShelfDialogWidth)) {
        LookupField(state)
        val viewport = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 400.dp)
        if (feed == null) {
            Box(viewport) {
                CommunityCaption(uiText(if (state.canSearch) R.string.lookup_searching else R.string.ui_search_minimum_length))
            }
        } else {
            if (feed.loading) LaunchedEffect(feed) { feed.load() }
            val grid = remember(feed) { LazyGridState() }
            ShelfGrid(grid, viewport, fitContent = true) { _, posterWidth ->
                items(rows, key = Anime::id) { anime ->
                    val added = anime.id in selected
                    AnimeCard(
                        anime, posterWidth, modifier = Modifier.semantics { this.selected = added },
                        enabled = !added || onRemove != null,
                        extra = { LookupBadge(added, selectedLabel) },
                    ) {
                        if (added) onRemove?.invoke(anime.id)
                        else {
                            onPick(anime)
                            if (onRemove == null) onDismiss()
                        }
                    }
                }
                if (rows.isEmpty() || feed.loading || feed.failed || feed.nextOffset != null) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        LookupFooter(feed, rows.isEmpty())
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
            Box(Modifier.weight(1f)) { CommunityCaption("$selectedLabel · ${selected.size}") }
            DialogActionButton(
                uiText(if (onRemove != null) R.string.ui_done else R.string.ui_cancel), onDismiss, primary = true,
            )
        }
    }
}

@Composable
private fun LookupField(state: CollectionLookupState) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() {
        keyboard?.hide()
        state.search()
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        OutlinedTextField(
            state.query, state::edit,
            colors = shelfFieldColors(),
            modifier = Modifier.weight(1f).focusRequester(focus).navigationEntryFocus(true).navigationFocusTarget(textInput = true)
                .onPreviewKeyEvent {
                    if (it.key != Key.Enter && it.key != Key.NumPadEnter ||
                        it.isAltPressed || it.isCtrlPressed || it.isMetaPressed || it.isShiftPressed
                    ) return@onPreviewKeyEvent false
                    if (it.type == KeyEventType.KeyDown) submit()
                    true
                },
            singleLine = true,
            shape = YummyRadii.actionShape,
            label = { Text(uiText(R.string.lookup_anime_title)) },
            trailingIcon = {
                if (state.query.isNotEmpty()) FieldAction(Icons.Default.Clear, uiText(R.string.ui_clear), {
                    state.edit("")
                    focus.requestFocusSafely()
                })
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
        )
        DialogActionIconButton(
            Icons.Default.Search, uiText(R.string.people_find), ::submit,
            modifier = Modifier.padding(top = YummySpacing.sm), enabled = state.canSearch,
        )
    }
}

@Composable
private fun LookupFooter(feed: CommunityFeed<Anime>, empty: Boolean) {
    when {
        feed.loading -> Row(
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        ) {
            LoadingIndicator()
            CommunityCaption(uiText(R.string.lookup_searching))
        }
        feed.failed -> Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
            Text(uiText(R.string.collection_search_error), color = MaterialTheme.colorScheme.error)
            DialogActionButton(uiText(R.string.ui_retry), { feed.loading = true })
        }
        feed.nextOffset != null -> LaunchedEffect(feed, feed.nextOffset) { feed.loading = true }
        empty -> Text(uiText(R.string.ui_nothing_found))
    }
}

@Composable
private fun LookupBadge(added: Boolean, selectedLabel: String) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = YummyRadii.smallShape,
        color = if (added) colors.surfaceVariant else colors.primary,
        contentColor = if (added) colors.onSurfaceVariant else colors.onPrimary,
    ) {
        Text(
            if (added) selectedLabel else uiText(R.string.ui_add),
            Modifier.padding(horizontal = YummySpacing.sm, vertical = YummySpacing.xs),
            style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}
