package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import me.yummydroid.app.data.*

@Composable
internal fun CommunityCollections(
    repository: YummyAnimeRepository,
    animeId: Long?,
    onOpenAnime: (Long) -> Unit,
    onDismiss: () -> Unit,
) = AndroidCollections(repository, animeId, null, onOpenAnime, onDismiss)

@Composable
internal fun UserCollections(
    repository: YummyAnimeRepository,
    ownerId: Long,
    openAnime: (Long) -> Unit,
    onDismiss: () -> Unit,
) = AndroidCollections(repository, null, ownerId, openAnime, onDismiss)

@Composable
internal fun OwnerCollectionPicker(
    repository: YummyAnimeRepository,
    viewerId: Long,
    adding: CollectionEntry,
    onAnime: (Long) -> Unit,
    onDismiss: () -> Unit,
) = AndroidCollections(repository, null, viewerId, onAnime, onDismiss, viewerId, adding)

@Composable
private fun AndroidCollections(
    repository: YummyAnimeRepository,
    animeId: Long?,
    ownerId: Long?,
    openAnime: (Long) -> Unit,
    onDismiss: () -> Unit,
    requestedViewer: Long? = LocalCommunity.current?.profile?.id,
    adding: CollectionEntry? = null,
) {
    val revision by repository.accountContentChanges.collectAsState()
    key(requestedViewer, animeId, ownerId, adding?.id) {
        // Resolve the credential off the UI thread before restoring any private tab.
        val viewerId by produceState<Long?>(if (requestedViewer == null) null else 0L, repository, revision) {
            if (requestedViewer != null) value = repository.collectionViewerId(requestedViewer)
        }
        if (viewerId != 0L) key(viewerId) {
            AndroidCollectionBrowser(repository, animeId, ownerId, openAnime, onDismiss, viewerId, adding)
        }
    }
}

@Composable
private fun AndroidCollectionBrowser(
    repository: YummyAnimeRepository,
    animeId: Long?,
    ownerId: Long?,
    openAnime: (Long) -> Unit,
    onDismiss: () -> Unit,
    viewerId: Long?,
    adding: CollectionEntry?,
) {
    // Restore only navigation and requested depth. Collection data is read again for this session.
    val browser = rememberSaveable(repository, saver = listSaver<ClientCollectionsState, Any?>(
        save = { state ->
            buildList {
                add(state.mine)
                for (list in listOfNotNull(state.publicCollections, state.personalCollections)) {
                    val saved = list.snapshot()
                    add(saved.query)
                    add(saved.loadedPages)
                    add(saved.index)
                    add(saved.offset)
                    add(saved.lastOpened)
                    add(saved.selection)
                }
            }
        },
        restore = { fields ->
            val values = fields.iterator()
            fun ClientCollectionListState.restorePage() = restore(
                CollectionListSnapshot(
                    values.next() as String?, values.next() as Int, values.next() as Int, values.next() as Int,
                    values.next() as Long?, values.next() as Long?,
                ),
            )
            val mine = values.next() as Boolean
            ClientCollectionsState(animeId, ownerId).apply {
                publicCollections.restorePage()
                if (values.hasNext() && viewerId != null && ownerId == null) {
                    showMine(viewerId, mine)
                    checkNotNull(personalCollections).restorePage()
                }
            }
        },
    )) { ClientCollectionsState(animeId, ownerId) }
    ClientCollections(browser, androidCollectionSource(repository, viewerId), openAnime, onDismiss, adding = adding)
}

@Composable
internal fun CollectionDialog(
    id: Long,
    initialTitle: String,
    repository: YummyAnimeRepository,
    viewerId: Long?,
    onVoted: (AnimeCollectionSummary) -> Unit,
    onChanged: () -> Unit,
    onOpenAnime: (Long) -> Unit,
    animeId: Long? = null,
    onCountLoaded: (Int) -> Unit = {},
    load: suspend () -> ViewedCollection = { repository.viewCollection(id, viewerId) },
    save: suspend (ViewedCollection, CollectionDraft) -> Long = { original, draft ->
        repository.saveCollection(checkNotNull(viewerId), original, draft)
    },
    onDismiss: () -> Unit,
) {
    key(id, viewerId) {
        val count by rememberUpdatedState(onCountLoaded)
        val selected = remember(repository, id, viewerId) { ClientSelectedCollection(id) { count(it) } }
        ClientCollectionDetail(
            selected, androidCollectionSource(repository, viewerId, load, save), initialTitle,
            onVoted, onChanged, onOpenAnime,
            adding = animeId?.takeIf { it > 0 }?.let { CollectionEntry(it, "#$it") },
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun androidCollectionSource(
    repository: YummyAnimeRepository,
    viewer: Long?,
    read: (suspend () -> ViewedCollection)? = null,
    write: (suspend (ViewedCollection, CollectionDraft) -> Long)? = null,
): ClientCollectionSource {
    return ClientCollectionSource(
        viewer = viewer,
        feed = { owner, anime ->
            val scope = CollectionFeedScope(owner, anime)
            ClientCollectionFeed { offset, limit ->
                loadCollectionsPage(
                    scope, offset, limit,
                    byOwner = { id, start, size -> repository.getOwnerCollectionsPage(id, viewer, start, size) },
                    byAnime = repository::getAnimeCollections, all = repository::getCollections,
                )
            }
        },
        load = { id -> read?.invoke() ?: repository.viewCollection(id, viewer) },
        save = { original, draft ->
            if (write != null && original != null) write(original, draft)
            else repository.saveCollection(checkNotNull(viewer), original, draft)
        },
        delete = { repository.deleteCollection(checkNotNull(viewer), it) },
        vote = { viewed, target, confirm ->
            repository.voteStatus(viewer)?.collection(viewed, target, confirm) { shown, action ->
                repository.voteCollection(checkNotNull(viewer), shown, action)
            }
        },
        lookup = collectionLookup(repository),
        loadTitle = { repository.getAnime(it).title },
    )
}

@Composable
internal fun CollectionPageHost(
    title: String, onBack: () -> Unit, pageTools: ShelfPageTools?,
    content: @Composable ColumnScope.() -> Unit,
) = CatalogPage(title, onBack, pageTools) { Column(Modifier.fillMaxSize(), content = content) }

@Composable
internal fun collectionLookup(repository: YummyAnimeRepository): CollectionLookup = remember(repository) {
    CollectionLookup { request ->
        repository.search(requireNotNull(request.query), request.filters, request.offset, request.limit)
    }
}
