package me.yummydroid.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

// The same destinations are used from the toolbar, the public menu and deep links.
internal fun ProfileArea.accountPage(viewer: Long? = null): ClientAccountPage = when (this) {
    ProfileArea.Accounts -> ClientAccountPage.Accounts
    ProfileArea.Pairing -> ClientAccountPage.PhoneLogin(false)
    ProfileArea.Messages -> ClientAccountPage.Chat()
    ProfileArea.Edit -> ClientAccountPage.Edit
    ProfileArea.Password -> ClientAccountPage.Form(AccountFormMode.Password)
    ProfileArea.Me, ProfileArea.Friends, ProfileArea.People ->
        ClientAccountPage.Person(initialUser(viewer), directory = this == ProfileArea.People)
    ProfileArea.Bloggers -> ClientAccountPage.Bloggers
    ProfileArea.News -> ClientAccountPage.Posts()
    ProfileArea.Reviews -> ClientAccountPage.Reviews()
    ProfileArea.Collections -> ClientAccountPage.PublicCollections()
    ProfileArea.Library -> ClientAccountPage.Library(checkNotNull(ClientCatalogRoute.profile(this)))
    ProfileArea.YummyId -> ClientAccountPage.YummyId
}

internal sealed class ClientAccountPage(
    val catalogRoute: ClientCatalogRoute? = null,
    val titleList: PeopleRoute.Titles? = null,
    val shortcut: ProfileMenuEntry? = null,
    val area: ProfileArea? = shortcut?.area,
) {
    constructor(area: ProfileArea) : this(ClientCatalogRoute.profile(area), shortcut = area.menuEntry, area = area)

    // Stable across recreation. Names, draft content and API responses never enter the navigation path.
    val pathKey: String
        get() = when (this) {
            is Person -> if (id == null) checkNotNull(area).name else "user/$id"
            is Chat -> if (id == null) ProfileArea.Messages.name else "chat/$id"
            is Posts -> when {
                animeId != null -> "titlePosts/$animeId"
                ownerId != null -> "posts/$ownerId"
                else -> ProfileArea.News.name
            }
            is Reviews -> when {
                animeId != null -> "titleReviews/$animeId"
                ownerId != null -> "reviews/$ownerId"
                else -> ProfileArea.Reviews.name
            }
            is TitleVideos -> "titleVideos/$animeId"
            is Collections -> "collections/$ownerId"
            is LinkedCollection -> "collection/$id"
            is UserTitles -> "titles/$ownerId/${titles.list}"
            is Form -> "form/${mode.name}"
            is SignIn -> when (rememberOutgoing) {
                null -> "login"
                true -> "login/keep"
                false -> "login/add"
            }
            Alerts -> "alerts"
            is Subscriptions -> "subscriptions"
            else -> checkNotNull(area).name
        }

    fun catalogEntry(owner: Long? = null, origin: CatalogOrigin = CatalogOrigin.Parent) = catalogRoute?.entry(owner, origin)

    class Person(val id: Long? = null, val directory: Boolean = false) :
        ClientAccountPage(when {
            id != null -> ProfileArea.Me
            directory -> ProfileArea.People
            else -> ProfileArea.Friends
        }) {
        var currentUser: Long? = id
        private var routes: PeopleNavigation? = null
        fun routes(viewerId: Long?, restored: PeopleNavigation? = null): PeopleNavigation = routes
            ?: (restored ?: PeopleNavigation(viewerId.takeUnless { directory }, id)).also { routes = it }
    }
    data object YummyId : ClientAccountPage(ProfileArea.YummyId)
    class Library(route: ClientCatalogRoute) : ClientAccountPage(route, shortcut = ProfileMenuEntry.Library)
    class UserTitles(val ownerId: Long, val titles: PeopleRoute.Titles) :
        ClientAccountPage(ClientCatalogRoute.userTitles(ownerId, titles.list), titles)
    class Chat(val id: Long? = null, val name: String = "") : ClientAccountPage(ProfileArea.Messages) {
        var currentPeer: Long? = id
    }
    data class Form(val mode: AccountFormMode) :
        ClientAccountPage(shortcut = ProfileArea.Password.menuEntry.takeIf { mode == AccountFormMode.Password })
    data object Accounts : ClientAccountPage(ProfileArea.Accounts)
    // null is the guest menu. A choice to keep the current viewer belongs to this visit only.
    data class SignIn(val rememberOutgoing: Boolean? = null) :
        ClientAccountPage(shortcut = ProfileMenuEntry.SignIn.takeIf { rememberOutgoing == null }) {
        // The guest menu already offers QR. The chooser also needs it for an additional account.
        fun phoneAction(canReceive: Boolean, show: (ClientAccountPage) -> Unit): ((Boolean) -> Unit)? =
            if (canReceive && rememberOutgoing != null) ({ remember -> show(PhoneLogin(remember, rememberOutgoing)) })
            else null
    }
    class PhoneLogin(val remember: Boolean, val rememberOutgoing: Boolean = false) :
        ClientAccountPage(ProfileArea.Pairing)
    data object Alerts : ClientAccountPage(shortcut = ProfileMenuEntry.Notifications)
    data object Edit : ClientAccountPage(ProfileArea.Edit)
    class Subscriptions : ClientAccountPage(ClientCatalogRoute.subscriptions, shortcut = ProfileMenuEntry.Subscriptions) {
        val browser by lazy { SubscriptionBrowser() }
    }
    data object Bloggers : ClientAccountPage(ProfileArea.Bloggers)
    data class TitleVideos(val animeId: Long) :
        ClientAccountPage(ClientCatalogRoute.titleMaterials(animeId, CatalogTarget.TitleVideos))
    class PublicCollections(val animeId: Long? = null) : ClientAccountPage(ClientCatalogRoute.collections(animeId), area = ProfileArea.Collections) {
        val browser = ClientCollectionsState(animeId)
    }
    // A direct link returns to its originating notification or feed without opening the collection list.
    data class LinkedCollection(val id: Long, val feed: PersonalFeedSession? = null) :
        ClientAccountPage(ClientCatalogRoute.collection(id)) {
        val selected = ClientSelectedCollection(id) { count -> feed?.counts?.set(id, count) }
    }
    data class Posts(val ownerId: Long? = null, val animeId: Long? = null) : ClientAccountPage(
        when {
            animeId != null -> ClientCatalogRoute.titleMaterials(animeId, CatalogTarget.TitleNews)
            ownerId != null -> ClientCatalogRoute.userWork(ownerId, UserWork.News)
            else -> ClientCatalogRoute.profile(ProfileArea.News)
        }, area = ProfileArea.News,
    ) {
        init { require(ownerId == null || animeId == null) }
        val browser = ReadingBrowserState()
    }
    data class Reviews(val ownerId: Long? = null, val animeId: Long? = null) : ClientAccountPage(
        when {
            animeId != null -> ClientCatalogRoute.titleMaterials(animeId, CatalogTarget.TitleReviews)
            ownerId != null -> ClientCatalogRoute.userWork(ownerId, UserWork.Reviews)
            else -> ClientCatalogRoute.profile(ProfileArea.Reviews)
        }, area = ProfileArea.Reviews,
    ) {
        init { require(ownerId == null || animeId == null) }
        val browser = ReadingBrowserState()
    }
    data class Collections(val ownerId: Long) :
        ClientAccountPage(ClientCatalogRoute.userWork(ownerId, UserWork.Collections)) {
        val collections = ClientCollectionListState()
    }
}

// One visit per entry point. CatalogNavigation owns full-window page order.
// Platform sessions can attach data to a visit but never select its next dialog.
internal open class ClientAccountNavigation(
    val origin: CatalogOrigin = CatalogOrigin.Profile,
    private val openPage: ((ClientAccountPage) -> Boolean)? = null,
    private val onEmpty: (() -> Unit)? = null,
) {
    val menuScroll by lazy { ScrollState(0) }
    var preferredMenuAction by mutableStateOf(SiteMenuAction.entries.first())
    var preferredProfileEntry by mutableStateOf(ProfileMenuEntry.Library)
    var preferYummyId by mutableStateOf(false)
        private set
    private val stack = mutableStateListOf<ClientAccountPage>()
    val pages: List<ClientAccountPage> get() = stack
    val current get() = stack.lastOrNull()
    val mainPage get() = stack.lastOrNull { it.catalogRoute != null }
    val showingPage get() = current?.catalogRoute != null
    val overlays: List<ClientAccountPage> get() = stack.drop(stack.indexOfLast { it.catalogRoute != null } + 1)

    protected open fun enter(page: ClientAccountPage) = openPage?.invoke(page) ?: true
    protected open fun leave(page: ClientAccountPage) {}
    protected open fun released(page: ClientAccountPage) {}
    protected open fun empty() { onEmpty?.invoke() }

    fun openLibrary(route: ClientCatalogRoute) = show(ClientAccountPage.Library(route))

    fun openTitles(ownerId: Long, titles: PeopleRoute.Titles) {
        if (ownerId > 0 && titles.owner == ownerId) show(ClientAccountPage.UserTitles(ownerId, titles))
    }

    fun userWork(owner: Long, work: UserWork) {
        if (owner <= 0) return
        show(when (work) {
            UserWork.News -> ClientAccountPage.Posts(owner)
            UserWork.Reviews -> ClientAccountPage.Reviews(owner)
            UserWork.Collections -> ClientAccountPage.Collections(owner)
        })
    }

    fun chat(id: Long, name: String, viewer: Long?) {
        if (viewer != null && viewer > 0 && id > 0 && id != viewer) show(ClientAccountPage.Chat(id, name))
    }

    fun backFromPage() {
        val page = stack.lastOrNull() ?: return
        val collections = when (page) {
            is ClientAccountPage.Collections -> page.collections
            is ClientAccountPage.PublicCollections -> page.browser.collections
            else -> null
        }
        when {
            collections?.selected != null -> collections.selected = null
            collections?.searchField?.close() == true -> Unit
            page is ClientAccountPage.Subscriptions && page.browser.searchField.close() -> Unit
            else -> dismiss(page)
        }
    }

    fun show(page: ClientAccountPage) {
        // Preserve the original profile shortcut when a nested route opens a person or chat.
        if (origin == CatalogOrigin.Profile && stack.isEmpty()) {
            preferYummyId = page === ClientAccountPage.YummyId
            page.shortcut?.let { preferredProfileEntry = it }
        }
        if (page.catalogRoute != null) {
            if (enter(page)) stack.add(page)
            return
        }
        // A directory may now show a different user, and an inbox can be inside a conversation.
        // Match what is actually visible there, not the ID that first opened the window.
        val index = stack.indexOfLast { entry ->
            when {
                entry is ClientAccountPage.Person && page is ClientAccountPage.Person && page.id != null ->
                    entry.currentUser == page.id
                entry is ClientAccountPage.Chat && page is ClientAccountPage.Chat && page.id != null ->
                    entry.currentPeer == page.id
                else -> entry == page
            }
        }
        if (index < 0) stack.add(page)
        else popTo(index)
    }

    fun reveal(page: ClientAccountPage) {
        val index = stack.indexOfLast { it === page }
        if (index >= 0) popTo(index)
        (page as? ClientAccountPage.PublicCollections)?.browser?.collections?.selected = null
    }

    private fun popTo(index: Int) {
        while (stack.lastIndex > index) dismiss(stack.last())
    }

    fun dismiss(page: ClientAccountPage) {
        if (stack.lastOrNull() !== page) return
        if (page.catalogRoute != null) leave(page)
        stack.removeAt(stack.lastIndex)
        released(page)
        if (stack.isEmpty()) empty()
    }

    fun person(id: Long) {
        if (id > 0) show(ClientAccountPage.Person(id))
    }

    fun savedPath(viewer: Long?) =
        listOf(viewer.toString(), preferredProfileEntry.name, preferYummyId.toString()) + stack.map { it.pathKey }

    // Restore only the dialog path. CatalogNavigation saves full-window entries and list filters.
    fun restore(path: List<String>, viewer: Long?): Boolean {
        check(stack.isEmpty())
        if (path.size < 3 || path[0] != viewer.toString()) return false
        val preferred = ProfileMenuEntry.entries.find { it.name == path[1] } ?: return false
        val restored = path.drop(3).map { key ->
            val id = key.substringAfter('/', "").toLongOrNull()?.takeIf { it > 0 }
            when (key.substringBefore('/')) {
                "user" -> ClientAccountPage.Person(id ?: return false)
                "chat" -> if (viewer != null && id != null && id != viewer) ClientAccountPage.Chat(id) else return false
                "posts" -> ClientAccountPage.Posts(id ?: return false)
                "reviews" -> ClientAccountPage.Reviews(id ?: return false)
                "titlePosts" -> ClientAccountPage.Posts(animeId = id ?: return false)
                "titleReviews" -> ClientAccountPage.Reviews(animeId = id ?: return false)
                "titleVideos" -> ClientAccountPage.TitleVideos(id ?: return false)
                "collections" -> ClientAccountPage.Collections(id ?: return false)
                "form" -> if (viewer != null && key == "form/Password") ProfileArea.Password.accountPage(viewer) else return false
                "login" -> when {
                    key == "login" && viewer == null -> ClientAccountPage.SignIn()
                    key == "login/add" -> ClientAccountPage.SignIn(false)
                    key == "login/keep" && viewer != null -> ClientAccountPage.SignIn(true)
                    else -> return false
                }
                "alerts" -> if (viewer != null) ClientAccountPage.Alerts else return false
                "subscriptions" -> if (viewer != null) ClientAccountPage.Subscriptions() else return false
                else -> ProfileArea.entries.find { it.name == key && it.availableFor(viewer) }
                    ?.accountPage(viewer) ?: return false
            }
        }
        stack.addAll(restored)
        preferredProfileEntry = preferred
        preferYummyId = path[2] == "true"
        return true
    }
}

@Composable
internal fun ClientAccountDialogs(
    navigation: ClientAccountNavigation,
    includeCatalogPages: Boolean = false,
    content: @Composable (ClientAccountPage, Boolean, () -> Unit) -> Unit,
) {
    val dialogs = if (includeCatalogPages) navigation.pages else navigation.overlays
    for ((index, page) in dialogs.withIndex()) key(index, page.pathKey) {
        content(page, navigation.current === page) { navigation.dismiss(page) }
    }
}
