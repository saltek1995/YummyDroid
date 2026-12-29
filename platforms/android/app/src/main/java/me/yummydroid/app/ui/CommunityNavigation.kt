package me.yummydroid.app.ui

import me.yummydroid.app.isTelevisionDevice
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.CollectionEntry
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository

internal class CommunityContext(
    val repository: YummyAnimeRepository,
    val profile: UserProfile?,
    val onMessagesRead: (Long, Int) -> Unit = { _, _ -> },
    val onCommentAdded: (Long, AnimeComment) -> Unit = { _, _ -> },
    val onCommentChanged: (Long, AnimeComment) -> Unit,
)

internal val LocalCommunity = compositionLocalOf<CommunityContext?> { null }
internal val LocalOpenCommunityAnime = compositionLocalOf<((Long) -> Unit)?> { null }

@Composable
internal fun rememberAccountVisit(
    viewer: Long?,
    initial: ClientAccountPage? = null,
    origin: CatalogOrigin = CatalogOrigin.Profile,
    onEmpty: () -> Unit = {},
): ClientAccountNavigation {
    val catalog by rememberUpdatedState(LocalCatalogNavigation.current)
    val empty by rememberUpdatedState(onEmpty)
    fun visit() = ClientAccountNavigation(
        origin = origin,
        openPage = { page ->
            val pages = catalog
            if (pages == null) true else {
                pages.open(checkNotNull(page.catalogRoute), origin, titles = page.titleList)
                false
            }
        },
        onEmpty = { empty() },
    )
    return rememberSaveable(viewer, initial?.pathKey, origin, saver = listSaver(
        save = { visit: ClientAccountNavigation -> visit.savedPath(viewer) },
        restore = { path -> visit().takeIf { it.restore(path, viewer) } },
    )) {
        visit().apply { initial?.let(::show) }
    }
}

@Composable
internal fun AndroidCommunityVisit(
    repository: YummyAnimeRepository,
    viewerId: Long?,
    initial: ClientAccountPage,
    onDismiss: () -> Unit,
) = key(viewerId, initial.pathKey) {
    val navigation = rememberAccountVisit(viewerId, initial, CatalogOrigin.Parent, onDismiss)
    ClientAccountDialogs(navigation, includeCatalogPages = true) { page, visible, dismiss ->
        AndroidCommunityPage(repository, viewerId, page, navigation, visible, dismiss)
    }
}

@Composable
internal fun AndroidCommunityPage(
    repository: YummyAnimeRepository,
    viewerId: Long?,
    page: ClientAccountPage,
    navigation: ClientAccountNavigation,
    visible: Boolean,
    dismiss: () -> Unit,
) {
    when (page) {
        is ClientAccountPage.Person -> AndroidPersonPage(repository, viewerId, page, navigation, dismiss)
        is ClientAccountPage.Chat -> if (viewerId != null) {
            AndroidChatPage(repository, viewerId, page, navigation, visible, dismiss)
        } else LaunchedEffect(page) { dismiss() }
        is ClientAccountPage.Posts -> ReadingBrowser(
            repository, news = true, animeId = page.animeId, ownerId = page.ownerId, browser = page.browser,
            onAuthor = navigation::person, onDismiss = dismiss,
        )
        is ClientAccountPage.Reviews -> ReadingBrowser(
            repository, news = false, animeId = page.animeId, ownerId = page.ownerId, browser = page.browser,
            onAuthor = navigation::person, onDismiss = dismiss,
        )
        is ClientAccountPage.TitleVideos -> AnimeBloggerVideos(repository, page.animeId, viewerId, dismiss)
        is ClientAccountPage.Collections -> LocalOpenCommunityAnime.current?.let {
            UserCollections(repository, page.ownerId, it, dismiss)
        }
        else -> LaunchedEffect(page) { dismiss() }
    }
}

@Composable
internal fun AndroidProfilePage(
    page: ClientAccountPage,
    navigation: ClientAccountNavigation,
    visible: Boolean,
    state: YummyDroidUiState,
    actions: YummyDroidAppActions,
    openAnime: (Long) -> Unit,
    dismiss: () -> Unit,
) {
    val repository = actions.communityRepository ?: return
    val profile = state.auth.profile
    when (page) {
        is ClientAccountPage.Library -> if (profile != null) LibraryDialog(
            state = state,
            loadPage = { filters, offset, limit -> repository.getLibraryPage(profile.id, filters, offset, limit) },
            onOpenAnime = openAnime,
            onDismiss = dismiss,
            onLibraryIndex = actions.onLibraryIndex,
            onLibraryMarkChanged = actions.onLibraryMarkChanged,
        )
        ClientAccountPage.Accounts -> SavedAccountsDialog(repository, profile, actions.onSessionActivated, navigation::show, dismiss)
        is ClientAccountPage.SignIn -> AndroidLoginDialog(
            state, actions, dismiss,
            onPhoneLogin = page.phoneAction(profile == null && LocalContext.current.isTelevisionDevice(), navigation::show),
        )
        is ClientAccountPage.PhoneLogin -> TvPairingDialog(repository, profile?.id, actions.onSessionActivated, dismiss)
        ClientAccountPage.YummyId -> if (profile != null) YummyIdAccountDialog {
            actions.onYummyIdReturn()
            dismiss()
        }
        is ClientAccountPage.Form -> AndroidAccountDialog(
            repository, page.mode, state.siteBaseUrl, profile?.id, onSessionEnded = actions.onSessionEnded,
        ) { dismiss() }
        ClientAccountPage.Bloggers -> CommunityBloggers(repository, profile?.id, dismiss)
        is ClientAccountPage.PublicCollections -> CommunityCollections(repository, page.animeId, openAnime, dismiss)
        ClientAccountPage.Edit -> if (profile != null) CommunityProfileEdit(repository, profile, {
            actions.onProfileSaved(it)
            dismiss()
        }, dismiss)
        else -> AndroidCommunityPage(repository, profile?.id, page, navigation, visible, dismiss)
    }
}

@Composable
internal fun androidTitleMaterials(
    details: AnimeDetails,
    rating: AnimeRatingSummary,
    onSetRating: (Int?) -> Unit,
    onDiscussionVisibility: (Boolean) -> Unit,
): TitleMaterialBindings? {
    val community = LocalCommunity.current ?: return null
    val animeId = details.id
    val owner = community.profile?.id
    val context = LocalContext.current
    val siteError = uiText(R.string.ui_could_not_open_the_site)
    val pages = LocalCatalogNavigation.current
    val repository = community.repository
    fun dialog(content: @Composable (back: () -> Unit, openAnime: (Long) -> Unit) -> Unit) =
        TitleMaterial.Dialog { back, open ->
            CompositionLocalProvider(LocalOpenCommunityAnime provides open) { content(back, open) }
        }
    return TitleMaterialBindings(
        ownerId = owner,
        score = details.rating,
        pages = if (pages != null) {
            TitleMaterialPages.Navigator { page -> pages.open(checkNotNull(page.catalogRoute)) }
        } else TitleMaterialPages.Dialogs(
            collections = dialog { back, open -> CommunityCollections(repository, animeId, open, back) },
            reviews = dialog { back, _ -> CommunityReading(repository, animeId, back) },
            news = dialog { back, _ -> AnimeNews(repository, animeId, back) },
            bloggers = dialog { back, _ -> AnimeBloggerVideos(repository, animeId, LocalViewerId.current, back) },
        ),
        trailers = dialog { back, _ -> AnimeTrailers(repository, animeId, back) },
        discussion = dialog { back, _ ->
            DisposableEffect(animeId, owner) {
                onDiscussionVisibility(true)
                onDispose { onDiscussionVisibility(false) }
            }
            CommentDirectory(animeId, back)
        },
        lists = dialog { back, _ -> AnimeListStatisticsDialog(repository, animeId, back) },
        rating = dialog { back, _ ->
            DetailsHeroRatingDialog(true, animeId, rating, back) { value ->
                back()
                onSetRating(value)
            }
        },
        addToCollection = if (owner == null) null else dialog { back, open ->
            OwnerCollectionPicker(repository, owner, CollectionEntry(animeId, details.title), open, back)
        },
        onSite = { url -> openExternalUrl(context, url, siteError, excludeApp = true) },
    )
}
