package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.yummydroid.app.R
import me.yummydroid.app.data.*

@Composable
internal fun DesktopOwnerCollections(
    api: YummyAnimeApi,
    token: String?,
    viewerId: Long?,
    ownerId: Long,
    onAnime: (Long) -> Unit,
    onDismiss: () -> Unit,
    adding: CollectionEntry? = null,
    collections: DesktopCollectionListState? = null,
) = key(api, token, viewerId, ownerId, adding?.id) {
    val list = collections ?: remember { DesktopCollectionListState() }
    val browser = remember(list) { ClientCollectionsState(ownerId = ownerId, publicCollections = list) }
    ClientCollections(browser, desktopCollectionSource(api, token, viewerId), onAnime, onDismiss, adding = adding)
}

@Composable
internal fun DesktopCollectionViewer(
    api: YummyAnimeApi,
    token: String?,
    viewerId: Long?,
    selected: DesktopSelectedCollection,
    onAnime: (Long) -> Unit,
    onChanged: () -> Unit,
    onDismiss: () -> Unit,
    onOwner: ((Long) -> Unit)? = null,
    adding: CollectionEntry? = null,
    inPicker: Boolean = adding != null,
) = key(api, viewerId, token, selected, adding?.id) {
    ClientCollectionDetail(
        selected, desktopCollectionSource(api, token, viewerId), uiText(R.string.collection_pages_title),
        onChanged = onChanged, onOpenAnime = onAnime, onOwner = onOwner,
        adding = adding, inPicker = inPicker, onDismiss = onDismiss,
    )
}

@Composable
internal fun desktopCollectionSource(
    api: YummyAnimeApi, token: String?, viewerId: Long?,
): ClientCollectionSource {
    val access = CollectionAccess(viewerId, token)
    val viewer = access.viewerId
    return ClientCollectionSource(
        viewer = viewer,
        feed = { owner, anime -> api.desktopCollectionFeed(owner, access, anime) },
        load = { api.readCollection(it, viewer, access.token) },
        save = { original, draft ->
            val context = currentCoroutineContext()
            api.writeCollection(checkNotNull(viewer), checkNotNull(access.token), original, draft) { context.ensureActive() }
        },
        delete = { viewed ->
            withContext(Dispatchers.IO) { api.removeCollection(checkNotNull(viewer), checkNotNull(access.token), viewed) }
        },
        vote = { viewed, target, confirm ->
            val session = LocalDesktopVotes.current
            when {
                viewer == null -> null
                session == null -> CollectionVoting(viewed) { action ->
                    withContext(Dispatchers.IO) {
                        api.rateCollection(viewer, checkNotNull(access.token), viewed, action)
                    }
                }
                session.owner != viewer -> null
                else -> session.voteStatus.collection(viewed, target, confirm) { shown, action ->
                    shown.submitVote(viewer, action, session::submit)
                }
            }
        },
        lookup = collectionLookup(api, access.token),
        loadTitle = { api.getAnime(it, access.token).title },
        inlineTitle = true,
    )
}

@Composable
internal fun CollectionPageHost(
    title: String, onBack: () -> Unit, pageTools: ShelfPageTools?,
    content: @Composable ColumnScope.() -> Unit,
) {
    val header = LocalDesktopSectionHeader.current
    if (header != null) {
        DisposableEffect(header, pageTools) {
            header.tools = pageTools
            onDispose { header.tools = null }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (header == null && pageTools != null) androidx.compose.foundation.layout.Row {
            ShelfPageButtons(pageTools, Modifier)
        }
        content()
    }
}
