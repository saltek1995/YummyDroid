package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.data.*
import me.yummydroid.app.formatCommentTimestamp
import me.yummydroid.app.ui.theme.YummySpacing

internal class CollectionPageEdit(
    val edit: CollectionEdit,
    val animeId: Long? = null,
    val original: LoadState<ViewedCollection>? = null,
    val save: suspend (CollectionDraft) -> Long,
    val refresh: () -> Unit = {},
    val conflict: (ViewedCollection) -> Unit = {},
    val dismiss: () -> Unit,
    val saved: (Long) -> Unit,
)

internal class CollectionVoting(
    val shown: ViewedCollection,
    val submit: suspend (Int) -> ViewedCollection,
)

// The repository owns the session and pending votes. Window navigation and input stay with the host.
internal class ClientCollectionSource(
    val viewer: Long?,
    val feed: (owner: Long?, anime: Long?) -> ClientCollectionFeed,
    val load: suspend (Long) -> ViewedCollection,
    val save: suspend (ViewedCollection?, CollectionDraft) -> Long,
    val delete: suspend (ViewedCollection) -> Unit,
    val vote: @Composable (ViewedCollection, VoteTarget, (ViewedCollection) -> Unit) -> CollectionVoting?,
    val lookup: CollectionLookup,
    val loadTitle: suspend (Long) -> String,
    val inlineTitle: Boolean = false,
)

@Composable
internal fun ClientCollectionDetail(
    selected: ClientSelectedCollection,
    source: ClientCollectionSource,
    initialTitle: String,
    onVoted: (AnimeCollectionSummary) -> Unit = {},
    onChanged: () -> Unit,
    onOpenAnime: (Long) -> Unit,
    onOwner: ((Long) -> Unit)? = null,
    adding: CollectionEntry? = null,
    inPicker: Boolean = false,
    onDismiss: () -> Unit,
) {
    val scroll = rememberSaveable(saver = LazyGridState.Saver) { selected.scroll }
    var openedAnime by rememberSaveable { mutableStateOf(selected.lastOpenedAnime) }
    val loading = remember(selected) { mutableStateOf(selected.current == null) }
    val edit = rememberCollectionEditState()
    val state = remember(edit) { CollectionDetailState(edit) }
    val page = CollectionDetailPage(
        selected, source, state, loading, rememberCoroutineScope(), onChanged, adding, inPicker,
        writeError = uiText(R.string.collection_write_error),
        loadError = uiText(R.string.collection_load_error),
        changed = uiText(R.string.collection_changed_elsewhere),
    )
    if (page.loading) LaunchedEffect(selected) { page.load() }

    val title = page.viewed?.summary?.title?.takeIf(String::isNotBlank)
        ?: initialTitle.ifBlank { uiText(R.string.collection_untitled) }
    ClientCollectionFrame(
        page.heading(title), { if (!state.busy) onDismiss() }, dialog = inPicker, article = scroll.takeIf { inPicker },
    ) {
        val placeholder = if (inPicker) Modifier.fillMaxWidth() else Modifier.fillMaxSize()
        when {
            page.loading -> Box(placeholder, contentAlignment = Alignment.Center) { LoadingIndicator() }
            page.viewed == null -> BrowsePlaceholder(
                BrowsePlaceholderKind.Failure, page.loadError, uiText(R.string.ui_retry), page::reload, placeholder,
                actionModifier = Modifier.navigationEntryFocus(true),
            )
            state.added -> {
                Column(Modifier.weight(1f, fill = !inPicker).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                    CommunityCaption(title)
                    CollectionAddedMessage(uiText(R.string.collection_pages_added))
                }
                CollectionDoneButton(onDismiss)
            }
            else -> CollectionContents(
                page, page.viewed, title, scroll, remember(selected) { openedAnime },
                onOwner, onVoted, onDismiss,
            ) { id ->
                openedAnime = id
                selected.lastOpenedAnime = id
                onOpenAnime(id)
            }
        }
    }
    CollectionDetailDialogs(page, title, onDismiss)
}

private class CollectionDetailState(edit: MutableState<CollectionEdit?>) {
    var editing by edit
    var deleting by mutableStateOf(false)
    var added by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
}

// Keep the request and callbacks tied to the snapshot that initiated an operation.
private class CollectionDetailPage(
    val selected: ClientSelectedCollection,
    val source: ClientCollectionSource,
    val state: CollectionDetailState,
    loadingState: MutableState<Boolean>,
    private val scope: CoroutineScope,
    val onChanged: () -> Unit,
    val adding: CollectionEntry?,
    val inPicker: Boolean,
    private val writeError: String,
    val loadError: String,
    private val changed: String,
) {
    var loading by loadingState
        private set
    val viewed = selected.current
    val draft = viewed?.editable?.takeIf { viewed.canEdit(source.viewer) }
    val pick = inPicker && adding != null
    val already = draft?.entries?.any { it.id == adding?.id } == true
    val showAddCurrent = !pick && adding != null && draft != null && !already

    @Composable
    fun heading(title: String) = when {
        !inPicker -> title
        pick -> uiText(R.string.collection_pages_add)
        else -> uiText(R.string.collection_pages_title)
    }

    fun showLatest(latest: ViewedCollection) {
        if (latest.canEdit(source.viewer)) state.editing?.merge(checkNotNull(latest.editable))
        selected.update(latest)
    }

    fun reload() {
        state.message = null
        selected.update(null)
        loading = true
    }

    suspend fun load() {
        try {
            showLatest(source.load(selected.id))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            selected.update(null)
        }
        loading = false
    }

    fun submit(action: suspend () -> Unit) {
        if (state.busy) return
        state.busy = true
        state.message = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (conflict: CollectionConflictException) {
                onChanged()
                showLatest(conflict.latest)
                state.message = changed
            } catch (_: Exception) {
                state.message = writeError
            } finally {
                state.busy = false
            }
        }
    }

    fun addEntry() {
        if (viewed == null || draft == null || adding == null || already) return
        submit {
            val updated = draft.withEntry(adding)
            source.save(viewed, updated)
            onChanged()
            if (pick) {
                state.added = true
                selected.onCount(updated.entries.size)
            } else reload()
        }
    }

    fun canVote(viewed: ViewedCollection): Boolean =
        source.viewer != null && source.viewer == viewed.viewerId && selected.id > 0 && selected.id == viewed.summary.id
}

@Composable
private fun ColumnScope.CollectionContents(
    page: CollectionDetailPage, viewed: ViewedCollection, title: String, scroll: LazyGridState,
    returnId: Long?, onOwner: ((Long) -> Unit)?,
    onVoted: (AnimeCollectionSummary) -> Unit, onDismiss: () -> Unit, onOpenAnime: (Long) -> Unit,
) {
    val state = page.state
    val pick = page.pick
    val summary = viewed.summary
    fun applyVote(updated: ViewedCollection) {
        page.selected.update(updated)
        onVoted(updated.summary)
    }
    // Observe confirmations even after the actions have scrolled out of view.
    val voting = if (!pick && page.canVote(viewed)) {
        page.source.vote(viewed, VoteTarget(VoteKind.Collection, page.selected.id), ::applyVote)
    } else null
    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    state.message?.let {
        Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    CollectionAnimeGrid(page, summary, scroll, returnId, onOpenAnime) {
        CollectionHeader(page, viewed, title, onOwner, voting, ::applyVote)
    }
    if (pick) CollectionPickerActions(page, summary, checkNotNull(page.adding), onDismiss)
}

@Composable
private fun ColumnScope.CollectionAnimeGrid(
    page: CollectionDetailPage, summary: AnimeCollectionSummary, scroll: LazyGridState, returnId: Long?,
    onOpenAnime: (Long) -> Unit, header: @Composable () -> Unit,
) {
    val pick = page.pick
    val titles = remember(summary.animes) { summary.animes.filter { it.id > 0 }.distinctBy(Anime::id) }
    val descriptionVisible = !pick && summary.description.isNotBlank()
    val initial = returnId ?: titles.firstOrNull()?.id?.takeIf { !LocalClientInput.current.mouse && !pick }
    val focus = rememberShelfGridFocus(scroll, titles, initial, leading = if (descriptionVisible) 2 else 1)
    val modifier = Modifier.fillMaxWidth().weight(1f, fill = !page.inPicker).collectionEntryFocus(pick, returnId)
    ShelfGrid(scroll, modifier, fitContent = page.inPicker) { _, posterWidth ->
        item("collection-actions", span = { GridItemSpan(maxLineSpan) }) {
            header()
        }
        if (descriptionVisible) {
            item("collection-description", span = { GridItemSpan(maxLineSpan) }) {
                DetailsDescriptionSection(summary.description)
            }
        }
        if (titles.isEmpty()) collectionEmptyItem(page, summary)
        itemsIndexed(titles, key = { _, anime -> anime.id }) { index, anime ->
            AnimeCard(anime, posterWidth, Modifier.focusRequester(focus.requester(index)), enabled = !pick && !page.state.busy) {
                onOpenAnime(anime.id)
            }
        }
    }
}

@Composable
private fun Modifier.collectionEntryFocus(pick: Boolean, returnId: Long?): Modifier {
    // Never let an initial Enter press on a keyboard activate a vote.
    val neutral = if (LocalClientInput.current.mouse && !pick && returnId == null) {
        Modifier.navigationEntryFocus(true).focusable()
    } else Modifier
    return then(neutral)
}

private fun LazyGridScope.collectionEmptyItem(page: CollectionDetailPage, summary: AnimeCollectionSummary) {
    if (summary.animeCount != 0 && summary.ownerId == page.source.viewer) return
    item("collection-empty", span = { GridItemSpan(maxLineSpan) }) {
        if (summary.animeCount == 0) BrowsePlaceholderContent(
            BrowsePlaceholderKind.Catalog, uiText(R.string.collection_empty), collectionStatusModifier,
        ) {} else BrowsePlaceholder(
            BrowsePlaceholderKind.Failure, page.loadError, uiText(R.string.ui_retry), page::reload, collectionStatusModifier,
        )
    }
}

@Composable
private fun CollectionHeader(
    page: CollectionDetailPage, viewed: ViewedCollection, title: String,
    onOwner: ((Long) -> Unit)?, voting: CollectionVoting?, applyVote: (ViewedCollection) -> Unit,
) {
    val state = page.state
    Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        if (page.source.inlineTitle || page.inPicker) Text(title, style = MaterialTheme.typography.titleLarge)
        CollectionHeading(viewed.summary, onOwner, !state.busy)
        if (!page.pick) CollectionActions(
            viewed = voting?.shown ?: viewed, editable = page.draft != null, enabled = !state.busy,
            onVote = voting?.let { votes ->
                { action ->
                    page.submit {
                        val updated = votes.submit(action)
                        if (updated !== votes.shown) applyVote(updated)
                    }
                }
            },
            onEdit = { state.editing = CollectionEdit(checkNotNull(page.draft)) },
            onDelete = { state.deleting = true },
        )
        CollectionOwnerActions(page, viewed.summary)
    }
}

@Composable
private fun CollectionOwnerActions(page: CollectionDetailPage, summary: AnimeCollectionSummary) {
    val viewer = page.source.viewer
    val state = page.state
    if (state.editing == null && viewer != null && viewer == summary.ownerId && page.draft == null) {
        Text(uiText(R.string.collection_incomplete), color = MaterialTheme.colorScheme.error)
        DialogActionButton(uiText(R.string.ui_refresh), page::reload, enabled = !state.busy)
    }
    if (page.showAddCurrent) DialogActionButton(
        uiText(R.string.collection_add_current), page::addEntry, enabled = !state.busy,
    )
}

@Composable
private fun CollectionPickerActions(
    page: CollectionDetailPage, summary: AnimeCollectionSummary, adding: CollectionEntry, onDismiss: () -> Unit,
) {
    DialogMenuDivider()
    when {
        page.already -> {
            CollectionAddedMessage(uiText(R.string.collection_pages_already))
            CollectionDoneButton(onDismiss)
        }
        page.draft != null -> {
            Text(adding.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            DialogActionGroup {
                DialogActionButton(uiText(R.string.ui_cancel), onDismiss, enabled = !page.state.busy)
                DialogActionButton(uiText(R.string.ui_add), page::addEntry, Modifier.navigationEntryFocus(true),
                    primary = true, loading = page.state.busy)
            }
        }
        page.source.viewer != summary.ownerId -> Text(uiText(R.string.collection_pages_forbidden))
    }
}

@Composable
private fun CollectionDetailDialogs(page: CollectionDetailPage, title: String, onDismiss: () -> Unit) {
    if (page.source.viewer == null) return
    val viewed = page.viewed
    val state = page.state
    state.editing?.let { edit ->
        val original = when {
            page.loading -> LoadState.Loading
            viewed == null -> LoadState.Error(page.loadError)
            else -> LoadState.Ready(viewed)
        }
        CollectionEditor(page.source, CollectionPageEdit(
            edit = edit, original = original, save = { page.source.save(checkNotNull(viewed), it) },
            refresh = page::reload, conflict = { latest ->
                page.onChanged()
                page.showLatest(latest)
            },
            dismiss = { state.editing = null }, saved = {
                state.editing = null
                page.reload()
                page.onChanged()
            },
        ))
    }
    if (state.deleting && viewed != null && page.draft != null) ConfirmActionDialog(
        title = uiText(R.string.collection_delete), message = uiText(R.string.collection_delete_body, title),
        confirmText = uiText(R.string.ui_delete), dismiss = { state.deleting = false },
        confirm = {
            page.submit {
                page.source.delete(viewed)
                page.onChanged()
                onDismiss()
            }
        },
    )
}

@Composable
private fun CollectionHeading(summary: AnimeCollectionSummary, onOwner: ((Long) -> Unit)?, enabled: Boolean) {
    val visibility = when (summary.isPublic) {
        true -> uiText(R.string.collection_visible)
        false -> uiText(R.string.collection_private)
        null -> null
    }
    val meta = listOfNotNull(
        visibility, summary.animeCount?.let { uiText(R.string.collection_size, it) },
        summary.createdAtSeconds.takeIf { it > 0 }?.let(::formatCommentTimestamp),
    ).joinToString("   ·   ").takeIf { it.isNotBlank() }
    if (onOwner != null && summary.ownerId > 0) {
        DialogMenuRow(Icons.Default.Person, summary.ownerName.ifBlank { "ID ${summary.ownerId}" },
            subtitle = meta, enabled = enabled) { onOwner(summary.ownerId) }
    } else {
        if (summary.ownerName.isNotBlank()) Text(summary.ownerName, style = MaterialTheme.typography.titleSmall)
        if (meta != null) CommunityCaption(meta)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollectionActions(
    viewed: ViewedCollection,
    editable: Boolean,
    enabled: Boolean,
    onVote: ((Int) -> Unit)?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val hasVoteCounts = viewed.summary.likes != null || viewed.summary.dislikes != null
    if (!editable && onVote == null && !hasVoteCounts) return
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CollectionVoteAction(viewed, 1, enabled, onVote)
        CollectionVoteAction(viewed, -1, enabled, onVote)
        if (editable) {
            CatalogListAction(Icons.Default.Edit, uiText(R.string.collection_edit), onEdit, enabled = enabled)
            CatalogListAction(Icons.Default.Delete, uiText(R.string.collection_delete), onDelete, enabled = enabled)
        }
    }
}

@Composable
private fun CollectionVoteAction(viewed: ViewedCollection, vote: Int, enabled: Boolean, onVote: ((Int) -> Unit)?) {
    val likes = vote > 0
    val count = if (likes) viewed.summary.likes else viewed.summary.dislikes
    if (count == null && onVote == null) return
    val label = uiText(if (likes) R.string.collection_likes else R.string.collection_dislikes)
    val caption = if (count != null) "$label · ${localizedViews(count)}" else label
    if (onVote == null) CommunityCaption(caption)
    else DialogActionButton(
        caption, { onVote(vote) }, Modifier.semantics { selected = viewed.vote == vote },
        primary = viewed.vote == vote, enabled = enabled, compact = true,
    )
}

@Composable
private fun CollectionAddedMessage(message: String) {
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun CollectionDoneButton(onDismiss: () -> Unit) {
    DialogActionGroup {
        DialogActionButton(uiText(R.string.ui_done), onDismiss, Modifier.navigationEntryFocus(true), primary = true)
    }
}
