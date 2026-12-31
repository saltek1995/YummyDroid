package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
    val viewer = source.viewer
    val id = selected.id
    val scroll = rememberSaveable(saver = LazyGridState.Saver) { selected.scroll }
    var openedAnime by rememberSaveable { mutableStateOf(selected.lastOpenedAnime) }
    var loading by remember(selected) { mutableStateOf(selected.current == null) }
    var editing by rememberCollectionEditState()
    var deleting by remember { mutableStateOf(false) }
    var added by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val writeError = uiText(R.string.collection_write_error)
    val loadError = uiText(R.string.collection_load_error)
    val changed = uiText(R.string.collection_changed_elsewhere)
    fun showLatest(latest: ViewedCollection) {
        if (latest.canEdit(viewer)) editing?.merge(checkNotNull(latest.editable))
        selected.update(latest)
    }
    fun reload() {
        message = null
        selected.update(null)
        loading = true
    }
    fun submit(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (conflict: CollectionConflictException) {
                onChanged()
                showLatest(conflict.latest)
                message = changed
            } catch (_: Exception) {
                message = writeError
            } finally {
                busy = false
            }
        }
    }
    if (loading) LaunchedEffect(selected) {
        try {
            showLatest(source.load(id))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            selected.update(null)
        }
        loading = false
    }

    val viewed = selected.current
    val title = viewed?.summary?.title?.takeIf(String::isNotBlank) ?: initialTitle.ifBlank { uiText(R.string.collection_untitled) }
    val pick = inPicker && adding != null
    val draft = viewed?.editable?.takeIf { viewed.canEdit(viewer) }
    val already = draft?.entries?.any { it.id == adding?.id } == true
    fun addEntry() {
        if (viewed == null || draft == null || adding == null || already) return
        submit {
            val updated = draft.withEntry(adding)
            source.save(viewed, updated)
            onChanged()
            if (pick) {
                added = true
                selected.onCount(updated.entries.size)
            } else reload()
        }
    }
    val heading = if (!inPicker) title else uiText(
        if (pick) R.string.collection_pages_add else R.string.collection_pages_title,
    )
    ClientCollectionFrame(
        heading, { if (!busy) onDismiss() }, dialog = inPicker, article = scroll.takeIf { inPicker },
    ) {
        val placeholder = if (inPicker) Modifier.fillMaxWidth() else Modifier.fillMaxSize()
        when {
            loading -> Box(placeholder, contentAlignment = Alignment.Center) { LoadingIndicator() }
            viewed == null -> BrowsePlaceholder(
                BrowsePlaceholderKind.Failure, loadError, uiText(R.string.ui_retry), ::reload, placeholder,
                actionModifier = Modifier.navigationEntryFocus(true),
            )
            added -> {
                Column(Modifier.weight(1f, fill = !inPicker).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                    CommunityCaption(title)
                    CollectionAddedMessage(uiText(R.string.collection_pages_added))
                }
                CollectionDoneButton(onDismiss)
            }
            else -> {
                val summary = viewed.summary
                fun applyVote(updated: ViewedCollection) {
                    selected.update(updated)
                    onVoted(updated.summary)
                }
                // Observe confirmations even after the actions have scrolled out of view.
                val voting = if (!pick && viewer != null && viewer == viewed.viewerId && id > 0 && id == summary.id) {
                    source.vote(viewed, VoteTarget(VoteKind.Collection, id), ::applyVote)
                } else null
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                message?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val titles = remember(summary.animes) { summary.animes.filter { it.id > 0 }.distinctBy(Anime::id) }
                val returnId = remember(selected) { openedAnime }
                val descriptionVisible = !pick && summary.description.isNotBlank()
                val initial = returnId ?: titles.firstOrNull()?.id?.takeIf { !LocalClientInput.current.mouse && !pick }
                val focus = rememberShelfGridFocus(
                    scroll, titles, initial, leading = if (descriptionVisible) 2 else 1,
                )
                // Never let an initial Enter press on a keyboard activate a vote.
                val neutral = if (LocalClientInput.current.mouse && !pick && returnId == null) {
                    Modifier.navigationEntryFocus(true).focusable()
                } else Modifier
                ShelfGrid(scroll, Modifier.fillMaxWidth().weight(1f, fill = !inPicker).then(neutral), fitContent = inPicker) { _, posterWidth ->
                    item("collection-actions", span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                            if (source.inlineTitle || inPicker) Text(title, style = MaterialTheme.typography.titleLarge)
                            CollectionHeading(summary, onOwner, !busy)
                            if (!pick) CollectionActions(
                                viewed = voting?.shown ?: viewed, editable = draft != null, enabled = !busy,
                                onVote = voting?.let { votes ->
                                    { action ->
                                        submit {
                                            val updated = votes.submit(action)
                                            if (updated !== votes.shown) applyVote(updated)
                                        }
                                    }
                                },
                                onEdit = { editing = CollectionEdit(checkNotNull(draft)) },
                                onDelete = { deleting = true },
                            )
                            if (editing == null && viewer != null && viewer == summary.ownerId && draft == null) {
                                Text(uiText(R.string.collection_incomplete), color = MaterialTheme.colorScheme.error)
                                DialogActionButton(uiText(R.string.ui_refresh), ::reload, enabled = !busy)
                            }
                            if (!pick && adding != null && draft != null && !already) DialogActionButton(
                                uiText(R.string.collection_add_current), ::addEntry, enabled = !busy,
                            )
                        }
                    }
                    if (descriptionVisible) {
                        item("collection-description", span = { GridItemSpan(maxLineSpan) }) {
                            DetailsDescriptionSection(summary.description)
                        }
                    }
                    if (titles.isEmpty() && (summary.animeCount == 0 || summary.ownerId != viewer)) {
                        item("collection-empty", span = { GridItemSpan(maxLineSpan) }) {
                            if (summary.animeCount == 0) BrowsePlaceholderContent(
                                BrowsePlaceholderKind.Catalog, uiText(R.string.collection_empty), collectionStatusModifier,
                            ) {} else BrowsePlaceholder(
                                BrowsePlaceholderKind.Failure, loadError, uiText(R.string.ui_retry), ::reload, collectionStatusModifier,
                            )
                        }
                    }
                    itemsIndexed(titles, key = { _, anime -> anime.id }) { index, anime ->
                        AnimeCard(anime, posterWidth, Modifier.focusRequester(focus.requester(index)), enabled = !pick && !busy) {
                            openedAnime = anime.id
                            selected.lastOpenedAnime = anime.id
                            onOpenAnime(anime.id)
                        }
                    }
                }
                if (pick) {
                    DialogMenuDivider()
                    when {
                        already -> {
                            CollectionAddedMessage(uiText(R.string.collection_pages_already))
                            CollectionDoneButton(onDismiss)
                        }
                        draft != null -> {
                            Text(adding.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                            DialogActionGroup {
                                DialogActionButton(uiText(R.string.ui_cancel), onDismiss, enabled = !busy)
                                DialogActionButton(uiText(R.string.ui_add), ::addEntry, Modifier.navigationEntryFocus(true),
                                    primary = true, loading = busy)
                            }
                        }
                        viewer != summary.ownerId -> Text(uiText(R.string.collection_pages_forbidden))
                    }
                }
            }
        }
    }
    if (viewer != null) editing?.let { edit ->
        val original = when {
            loading -> LoadState.Loading
            viewed == null -> LoadState.Error(loadError)
            else -> LoadState.Ready(viewed)
        }
        CollectionEditor(source, CollectionPageEdit(
            edit = edit, original = original, save = { source.save(checkNotNull(viewed), it) },
            refresh = ::reload, conflict = { latest ->
                onChanged()
                showLatest(latest)
            },
            dismiss = { editing = null }, saved = {
                editing = null
                reload()
                onChanged()
            },
        ))
    }
    if (deleting && viewer != null && viewed != null && draft != null) ConfirmActionDialog(
        title = uiText(R.string.collection_delete), message = uiText(R.string.collection_delete_body, title),
        confirmText = uiText(R.string.ui_delete), dismiss = { deleting = false },
        confirm = {
            submit {
                source.delete(viewed)
                onChanged()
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
    if (!editable && onVote == null && viewed.summary.likes == null && viewed.summary.dislikes == null) return
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (vote in listOf(1, -1)) {
            val likes = vote > 0
            val count = if (likes) viewed.summary.likes else viewed.summary.dislikes
            if (count == null && onVote == null) continue
            val label = uiText(if (likes) R.string.collection_likes else R.string.collection_dislikes)
            val caption = if (count != null) "$label · ${localizedViews(count)}" else label
            if (onVote == null) CommunityCaption(caption)
            else DialogActionButton(
                caption, { onVote(vote) }, Modifier.semantics { selected = viewed.vote == vote },
                primary = viewed.vote == vote, enabled = enabled, compact = true,
            )
        }
        if (editable) {
            CatalogListAction(Icons.Default.Edit, uiText(R.string.collection_edit), onEdit, enabled = enabled)
            CatalogListAction(Icons.Default.Delete, uiText(R.string.collection_delete), onDelete, enabled = enabled)
        }
    }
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
