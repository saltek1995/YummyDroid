package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.FeedSection
import me.yummydroid.app.PersonalFeedStorage
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.personalFeedSource
import me.yummydroid.app.readyDataOrNull

@Composable
internal fun PersonalFeedDialog(
    state: YummyDroidUiState,
    repository: YummyAnimeRepository,
    storage: PersonalFeedStorage,
    loadHistory: (Boolean) -> Unit,
    onOpenAnime: (Long) -> Unit,
    onSignIn: () -> Unit,
    onDismiss: () -> Unit,
    entry: CatalogEntry? = null,
    onOpenPrimary: (BrowseSection) -> Unit = {},
) {
    val viewer = state.auth.profile?.id
    key(viewer, state.contentSessionRevision) {
        val source = remember(repository) { repository.personalFeedSource(viewer) }
        val grid = rememberLazyGridState()
        val opened = rememberSaveable { mutableStateOf<Pair<FeedSection, Long>?>(null) }
        val editing = rememberSaveable { mutableStateOf(false) }
        val navigation = LocalCatalogNavigation.current
        val session = remember(source, navigation, entry) {
            if (navigation != null && entry != null) navigation.feedSession(entry) { PersonalFeedSession(grid, opened, editing) }
            else PersonalFeedSession(grid, opened, editing)
        }
        var collection by rememberSaveable { mutableStateOf<Pair<Long, String>?>(null) }
        val child = collection
        if (child != null) {
            val (id, title) = child
            CollectionDialog(
                id = id, initialTitle = title, repository = repository, viewerId = viewer,
                onVoted = { updated -> collection = updated.id to updated.title },
                onCountLoaded = { session.counts[id] = it },
                onChanged = { session.collectionChanged(id) },
                onOpenAnime = onOpenAnime, onDismiss = { collection = null },
            )
        } else CatalogPage(uiText(R.string.site_menu_home), onDismiss, session.toolbarTools()) {
            PersonalFeedScreen(
                session, source, storage, LocalUiLanguage.current.uiLocale(),
                state.schedule.readyDataOrNull(), state.historyAnime, state.historyProgress, loadHistory,
                onOpenAnime, onOpenCollection = { collection = it.id to it.title },
                onOpenSection = { section ->
                    val target = section.destination(entry?.owner, viewer, state.homeSection)
                    when {
                        target == null -> onSignIn()
                        target.primarySection != null -> {
                            navigation?.open(target.copy(owner = null))
                            onOpenPrimary(checkNotNull(target.primarySection))
                        }
                        else -> navigation?.open(target)
                    }
                },
            )
        }
    }
}
