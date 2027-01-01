package me.yummydroid.app.ui

import me.yummydroid.app.data.ContentLanguage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import me.yummydroid.app.R
import me.yummydroid.app.data.YummyAnimeApi

internal fun ClientAccountPage.mainTitle(viewerId: Long?, language: ContentLanguage): String? = when (this) {
    is ClientAccountPage.Subscriptions -> desktopText(language, R.string.ui_subscriptions)
    is ClientAccountPage.UserTitles -> titles.title
    is ClientAccountPage.LinkedCollection -> desktopText(language, R.string.collection_pages_title)
    is ClientAccountPage.Collections -> when {
        collections.selected != null -> desktopText(language, R.string.collection_pages_title)
        ownerId == viewerId -> desktopText(language, R.string.collections_mine)
        else -> desktopText(language, R.string.user_public_collections)
    }
    is ClientAccountPage.PublicCollections -> when {
        browser.collections.selected != null -> desktopText(language, R.string.collection_pages_title)
        animeId != null -> desktopText(language, R.string.anime_collections)
        else -> desktopText(language, R.string.community_collections)
    }
    else -> null
}

internal class DesktopAccountNavigation(
    val panel: DesktopPanel = DesktopPanel.Profile,
    // A toolbar action can open its own panel while an account list remains in the window.
    val source: DesktopAccountNavigation? = null,
    private val enterPage: ((DesktopAccountNavigation, ClientAccountPage) -> Boolean)? = null,
    private val leavePage: ((DesktopAccountNavigation, ClientAccountPage) -> Unit)? = null,
    onEmpty: (() -> Unit)? = null,
) : ClientAccountNavigation(
    origin = when (panel) {
        DesktopPanel.Shortcuts -> CatalogOrigin.Menu
        DesktopPanel.Profile -> CatalogOrigin.Profile
        else -> CatalogOrigin.Parent
    },
    onEmpty = onEmpty,
) {
    override fun enter(page: ClientAccountPage) = enterPage?.invoke(this, page) != false
    override fun leave(page: ClientAccountPage) { leavePage?.invoke(this, page) }
    override fun released(page: ClientAccountPage) {
        if (page == ClientAccountPage.Alerts) {
            alerts?.release()
            alerts = null
        }
        if (page is ClientAccountPage.Subscriptions) subscriptions.remove(page)
    }

    private val subscriptions = mutableMapOf<ClientAccountPage.Subscriptions, DesktopSubscriptionInbox>()
    fun subscriptions(page: ClientAccountPage.Subscriptions, api: YummyAnimeApi, token: String, viewerId: Long,
                      language: ContentLanguage) =
        subscriptions[page]?.takeIf { it.belongsTo(api, token, viewerId) && it.language == language }
            ?: DesktopSubscriptionInbox(api, token, viewerId, language, page.browser).also { subscriptions[page] = it }

    private var alerts: DesktopNotificationInbox? = null

    fun notifications(
        api: YummyAnimeApi, token: String, viewerId: Long, revision: Long = 0, onUnread: (Int) -> Unit,
    ): DesktopNotificationInbox {
        alerts?.takeIf { it.belongsTo(api, token, viewerId, revision) }?.let { return it }
        alerts?.release()
        return DesktopNotificationInbox(api, token, viewerId, revision, onUnread).also { alerts = it }
    }

    // The profile can be opened from the toolbar over an existing collections page.
    fun collectionChanged(id: Long) {
        val selected = when (val page = mainPage) {
            is ClientAccountPage.PublicCollections -> {
                page.browser.invalidateCollections()
                page.browser.collections.selected
            }
            is ClientAccountPage.Collections -> {
                page.collections.invalidate()
                page.collections.selected
            }
            is ClientAccountPage.LinkedCollection -> {
                page.feed?.collectionChanged(id)
                page.selected
            }
            else -> null
        }
        selected?.takeIf { it.id == id }?.update(null)
        source?.collectionChanged(id)
    }
}

@Composable
internal fun DesktopAccountContent(
    state: DesktopState, navigation: DesktopAccountNavigation, page: ClientAccountPage,
) = key(navigation, page) {
    val profile = state.profile
    val token = state.token
    val revision = state.sessionRevision
    val api = state.catalog.api
    val openAnime: (Long) -> Unit = { state.openFromAccount(it, navigation) }
    val openChat: (Long) -> Unit = {
        if (token != null) navigation.chat(it, "", profile?.id)
    }
    val close = { navigation.dismiss(page) }
    when (page) {
        is ClientAccountPage.UserTitles -> DesktopUserTitles(api, token, profile?.id, page.titles, openAnime)
        is ClientAccountPage.Person -> DesktopPersonPage(api, token, profile?.id, page, navigation, openAnime, close)
        is ClientAccountPage.Chat -> if (profile != null && token != null) DesktopChatPage(
            api, token, profile.id, page, navigation, navigation.current === page, { state.messagesRead(revision) }, close,
        )
        is ClientAccountPage.Library, ClientAccountPage.YummyId -> error("Handled by the window before presentation")
        is ClientAccountPage.Form -> DesktopAccountForms(
            api, page.mode, token, profile?.id,
            onPasswordChanged = { state.passwordChanged(revision, it) }, onDismiss = { close() },
        )
        is ClientAccountPage.SignIn -> DesktopLoginDialog(state, page, navigation::show, close)
        ClientAccountPage.Accounts -> DesktopAccounts(state, close, navigation::show)
        is ClientAccountPage.PhoneLogin -> DesktopPhoneLogin(state::phonePairing, page, close)
        ClientAccountPage.Alerts -> if (profile != null && token != null) {
            val inbox = navigation.notifications(api, token, profile.id, revision) { state.notificationsChanged(revision, it) }
            key(inbox) {
                DesktopNotifications(
                    inbox, navigation::person, openChat, openAnime,
                    onCollection = { navigation.show(ClientAccountPage.LinkedCollection(it)) },
                    active = navigation.pages.lastOrNull() == page, onDismiss = close,
                )
            }
        }
        ClientAccountPage.Edit -> if (profile != null && token != null) DesktopProfileEditor(
            api, token, profile, { state.profileEdited(revision, it) }, close,
        )
        is ClientAccountPage.Subscriptions -> if (profile != null && token != null) DesktopSubscriptions(
            navigation.subscriptions(page, api, token, profile.id, LocalUiLanguage.current), openAnime,
        )
        is ClientAccountPage.Posts -> page.browser.News(
            api, token, profile?.id, openAnime, navigation::person, close, ownerId = page.ownerId,
            anime = page.animeId?.let { me.yummydroid.app.data.ReadingAnime(it, state.details?.info?.title.orEmpty()) },
        )
        is ClientAccountPage.Reviews -> page.browser.Reviews(
            api, page.animeId, page.ownerId, token, profile?.id, openAnime.takeIf { page.animeId == null }, navigation::person, close,
        )
        is ClientAccountPage.Collections -> DesktopOwnerCollections(
            api, token, profile?.id, page.ownerId, openAnime, close, collections = page.collections,
        )
        ClientAccountPage.Bloggers, is ClientAccountPage.TitleVideos -> DesktopBloggerHost(
            api, token, profile?.id, (page as? ClientAccountPage.TitleVideos)?.animeId,
            state.currentPage?.let(state.catalogPages::communitySession), close,
        )
        is ClientAccountPage.PublicCollections -> DesktopCommunity(
            api, null, token, openAnime, close, profile?.id, navigation::person, page.browser,
        )
        is ClientAccountPage.LinkedCollection -> DesktopCollectionViewer(
            api, token, profile?.id, page.selected, openAnime,
            onChanged = {
                page.feed?.collectionChanged(page.id)
                navigation.source?.collectionChanged(page.id)
            },
            onDismiss = close, onOwner = navigation::person,
        )
    }
}
