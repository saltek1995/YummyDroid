package me.yummydroid.app.ui

import me.yummydroid.app.data.CatalogPageRequest
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.FeedSection
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.PersonalFeedPreferences
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.writeJson
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopStateTest {
    @get:Rule val temporary = TemporaryFolder()
    private val shelfRoot by lazy { temporary.newFolder() }
    private val shelf by lazy { DesktopShelf(shelfRoot) }
    private val account = UserProfile(42, "Viewer", "")

    @Test
    fun startupFeedYieldsToTabSelectedWhileTheSessionIsCommitted() = runBlocking<Unit> {
        val api = offlineCommunityApi { "[]" }
        val state = DesktopState(
            this, DesktopCatalog(api), shelf, DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.preferences.feed.save(null, PersonalFeedPreferences(onLaunch = true))
        state.adopt(null, null, restoring = true) {
            state.select(BrowseSection.History)
        }
        state.awaitLoad()
        assertEquals(BrowseSection.History, state.section)
        assertEquals(CatalogTarget.All, state.list)
        assertNull(state.currentPage)
    }

    @Test
    fun titleFilterRestoresBothTitlesAndTheUnderlyingHistoryWithoutReopeningAnEditor() = runBlocking<Unit> {
        runActions {
            awaitLoad()
            val original = BrowseFilters(fromYear = 2024)
            query = "Old"
            applyFilters(original)
            awaitLoad()
            select(BrowseSection.History)
            val historyGrid = grid
            open(1)
            awaitLoad()
            val first = details
            val firstScroll = detailsScroll
            open(2)
            awaitLoad()
            val second = details
            val secondScroll = detailsScroll
            titleCatalogFilters { openTitleCatalog(2, it) }.onGenre(me.yummydroid.app.data.FilterOption("Драма", "drama"))
            awaitLoad()
            assertNull(panel)
            assertNull(visibleTitle)
            assertEquals(BrowseSection.Catalog, section)
            assertEquals("", query)
            assertEquals(BrowseFilters(genres = setOf("drama")), filters)
            applyFilters(BrowseFilters(fromYear = 2000))
            awaitLoad()
            back()
            assertEquals(2L, visibleTitle)
            assertSame(second, details)
            assertSame(secondScroll, detailsScroll)
            assertEquals("Old", query)
            assertEquals(original, filters)
            back()
            assertEquals(1L, visibleTitle)
            assertSame(first, details)
            assertSame(firstScroll, detailsScroll)
            back()
            assertNull(selected)
            assertEquals(BrowseSection.History, section)
            assertSame(historyGrid, grid)
        }
    }

    @Test
    fun titleFilterCanOpenItsOwnerAgainAndPrimarySelectionDiscardsTheTrail() = runBlocking<Unit> {
        runActions {
            awaitLoad()
            open(1)
            awaitLoad()
            val owner = details
            openTitleCatalog(1, BrowseFilters(fromYear = 2024))
            awaitLoad()
            open(1)
            assertSame(owner, details)
            openTitleCatalog(1, BrowseFilters(toYear = 2020))
            awaitLoad()
            assertEquals(1, catalogPages.stack.size)
            assertEquals(BrowseFilters(toYear = 2020), filters)
            select(BrowseSection.History)
            assertTrue(catalogPages.stack.isEmpty())
            back()
            assertNull(selected)
            assertEquals(BrowseSection.Catalog, section)
        }
    }

    @Test
    fun feedHeadingsRestoreTheSameGridAndDoNotChangeTheUnderlyingCatalog() = runBlocking<Unit> {
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime", "/anime/schedule" -> "[]"
                else -> throw AssertionError(path)
            }
        }
        runActions(api) {
            awaitLoad()
            val savedFilters = filters
            select(BrowseSection.Catalog, CatalogTarget.Feed)
            val original = feed
            assertNull(feedScheduleRows)
            for ((heading, target) in listOf(
                FeedSection.Recommendations to CatalogTarget.Recommendations,
                FeedSection.Upcoming to CatalogTarget.Announcements,
                FeedSection.Latest to CatalogTarget.Latest,
                FeedSection.Collections to CatalogTarget.Collections,
                FeedSection.Schedule to CatalogTarget.All,
                FeedSection.History to CatalogTarget.All,
            )) {
                feed.openedSection = heading
                openFeedSection(heading)
                awaitLoad()
                assertEquals(target, currentPage?.target)
                if (heading == FeedSection.Schedule) assertEquals(BrowseSection.Schedule, section)
                if (heading == FeedSection.History) assertTrue(browsingHistory)
                back()
                assertSame(original, feed)
                // A successfully loaded empty schedule is cached too.
                if (heading == FeedSection.Schedule) assertEquals(emptyList<Any>(), feedScheduleRows)
                assertSame(original.grid, grid)
                assertEquals(heading, feed.openedSection)
                assertEquals(CatalogTarget.Feed, currentPage?.target)
                assertNull(accountNavigation)
                assertEquals(savedFilters, filters)
            }
            original.counts[42L] = 3
            original.counts[43L] = 2
            original.collectionChanged(42L)
            assertNull(original.counts[42L])
            assertEquals(2, original.counts[43L])
            assertEquals(1, original.collectionRevision)
            assertEquals(0, original.revision)
            original.refresh()
            assertTrue(original.counts.isEmpty())
            assertEquals(2, original.collectionRevision)
            assertEquals(1, original.revision)
            openFeedSection(FeedSection.Library)
            assertEquals(DesktopPanel.Profile, panel)
            back()
            assertSame(original, feed)
            openFeedSection(FeedSection.History)
            select(BrowseSection.Downloads)
            assertTrue(catalogPages.stack.isEmpty())
        }
    }

    @Test
    fun legacyLocalFavoritesAreIgnoredForGuestsAndOnlySiteFavoritesAppearInTheLibrary() = runBlocking {
        shelfRoot.resolve("favorites-0.json").writeJson(listOf(anime(1)))
        shelfRoot.resolve("favorites-${account.id}.json").writeJson(listOf(anime(2)))
        val api = offlineCommunityApi { request ->
            assertEquals("GET", request.method)
            when (val path = request.url.encodedPath) {
                "/video/watch-history" -> "[]"
                "/users/42/lists" -> {
                    assertEquals("Bearer session", request.header("Authorization"))
                    """[{"anime_id":3,"user":{"list":{"is_fav":true}}}]"""
                }
                "/anime" -> if (request.url.queryParameter("ids") == "3") {
                    """[{"anime_id":3,"title":"Site favorite"}]"""
                } else "[]"
                else -> throw AssertionError(path)
            }
        }
        val state = runActions(api) {
            awaitLoad()
            markChanged(sessionRevision, 1, UserAnimeMark(isFavorite = true))
            assertTrue(viewerMarks.isEmpty())
            assertTrue(items.isEmpty())
            login(account, "session", remember = false)
            assertTrue(viewerMarks.isEmpty())
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            selectLibrarySection(LibrarySection.Favorites)
            assertEquals(listOf(3L), items.map(Anime::id))
            assertEquals(setOf(3L), viewerMarks.keys)
            logout()
        }
        assertTrue(state.viewerMarks.isEmpty())
        assertTrue(state.libraryTitles.marks.isEmpty())
        assertTrue(state.items.isEmpty())
        assertNull(state.message)
    }

    @Test
    fun viewerChangeReloadsTheVisibleTitleAndDropsItsPreviousAccountStack() = runBlocking<Unit> {
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime", "/video/watch-history" -> "[]"
                "/anime/1", "/anime/2" -> {
                    val audience = if (request.header("Authorization") == "Bearer session") "Viewer" else "Guest"
                    """{"anime_id":${path.last()},"title":"$audience"}"""
                }
                else -> throw AssertionError(path)
            }
        }
        runActions(api) {
            open(1)
            awaitLoad()
            open(2)
            awaitLoad()
            assertEquals("Guest", details?.info?.title)
            login(account, "session", remember = false)
            awaitLoad()
            assertEquals(2L, visibleTitle)
            assertEquals("Viewer", details?.info?.title)
            logout()
            awaitLoad()
            assertEquals(2L, visibleTitle)
            assertEquals("Guest", details?.info?.title)
            back()
            assertNull(selected)
        }
    }

    @Test
    fun clearingGuestHistoryJustBeforeLoginPreservesAccountHistory() = runBlocking {
        val guest = progress(1)
        val member = progress(2)
        shelf.save(0, guest)
        shelf.save(account.id, member)

        val state = runActions {
            select(BrowseSection.History)
            assertEquals(listOf(guest.anime), items)
            clearHistory()
            login(account, "test-session", remember = false)
            select(BrowseSection.History)
        }

        assertTrue(shelf.history(0).isEmpty())
        assertEquals(listOf(member), shelf.history(account.id))
        assertEquals(listOf(member), state.history)
        assertEquals(listOf(member.anime), state.items)
        assertNull(shelf.token())
        assertNull(state.message)
    }

    @Test
    fun logoutRestoresGuestDataWhileAccountChangesFinish() = runBlocking {
        val guest = progress(1)
        val member = progress(2)
        shelf.save(0, guest)
        shelf.save(account.id, member)

        val state = runActions {
            login(account, "test-session", remember = false)
            assertTrue(viewerMarks.isEmpty())
            assertEquals(listOf(member), history)
            markChanged(sessionRevision, member.anime.id, UserAnimeMark(isFavorite = true))
            assertTrue(viewerMarks.getValue(member.anime.id).isFavorite)
            clearHistory()
            logout()
        }

        assertNull(state.profile)
        assertNull(state.token)
        assertNull(state.error)
        assertNull(state.message)
        assertFalse(shelfRoot.resolve("favorites-${account.id}.json").exists())
        assertTrue(shelf.history(account.id).isEmpty())
        assertFalse(shelfRoot.resolve("favorites-0.json").exists())
        assertEquals(listOf(guest), shelf.history(0))
        assertTrue(state.viewerMarks.isEmpty())
        assertEquals(listOf(guest), state.history)
    }

    @Test
    fun editingDoesNotResetTheCatalogAndStaleResultsCannotChangeReopenedAccounts() = runBlocking {
        runActions {
            login(account, "session", remember = false)
            val revision = sessionRevision
            query = "Небо"
            val savedGrid = grid
            notificationsChanged(revision, 13)
            profileEdited(revision, account.copy(about = "Мой профиль", unreadNotifications = 2))
            assertEquals(13, profile?.unreadNotifications)
            assertEquals("Мой профиль", profile?.about)
            assertEquals("Небо", query)
            assertTrue(savedGrid === grid)
            login(account, "replacement", remember = false)
            notificationsChanged(revision, 12)
            profileEdited(revision, account.copy(about = "Из прежнего сеанса"))
            profileEdited(sessionRevision, account.copy(id = 7, nickname = "Другой зритель"))
            passwordChanged(revision, "old-session")
            assertEquals(account, profile)
            assertEquals("replacement", token)
        }
        Unit
    }

    @Test
    fun passwordRotationHonorsSessionOnlyLoginAndRequiresLoginWithoutReplacement() = runBlocking {
        runActions {
            login(account, "before", remember = false)
            val old = sessionRevision
            passwordChanged(old, "after")
            assertTrue(old != sessionRevision)
            assertNull(shelf.token())
            assertEquals("after", token)
            assertEquals(account, profile)
            passwordChanged(sessionRevision, null)
            assertNull(token)
            assertNull(profile)
            assertEquals(DesktopPanel.Profile, panel)
        }
        Unit
    }

    @Test
    fun passwordRotationReplacesAPendingTitleRequestAndIgnoresTheOldResponse() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime", "/video/watch-history" -> "[]"
                "/anime/1" -> {
                    if (request.header("Authorization") == "Bearer old") {
                        started.complete(Unit)
                        check(finish.await(5, TimeUnit.SECONDS))
                        """{"anime_id":1,"title":"Old"}"""
                    } else {
                        assertEquals("Bearer new", request.header("Authorization"))
                        """{"anime_id":1,"title":"New"}"""
                    }
                }
                else -> throw AssertionError(path)
            }
        }
        val state = runActions(api) {
            login(account, "old", remember = false)
            open(1)
            try {
                withTimeout(5_000) { started.await() }
                passwordChanged(sessionRevision, "new")
                awaitLoad()
                assertEquals("New", details?.info?.title)
            } finally {
                finish.countDown()
            }
        }
        assertEquals("New", state.details?.info?.title)
        assertNull(state.error)
    }

    @Test
    fun repeatedTitleVisitsRestoreEachViewportBeforeReturningToTheOriginalGrid() = runBlocking<Unit> {
        runActions {
            select(BrowseSection.History)
            val historyGrid = grid
            open(1)
            awaitLoad()
            val original = checkNotNull(details)
            val first = detailsScroll
            first.scrollTo(120)
            open(2)
            awaitLoad()
            val second = detailsScroll
            second.scrollTo(85)
            open(1)
            assertSame(original, details)
            assertFalse(loading)
            assertEquals(0, detailsScroll.value)
            assertEquals(
                listOf(AppScreenKey.Home, AppScreenKey.Details(2), AppScreenKey.Details(1)),
                screenPath.keys,
            )
            back()
            assertEquals(2L, selected)
            assertSame(second, detailsScroll)
            assertEquals(85, detailsScroll.value)
            back()
            assertEquals(1L, selected)
            assertSame(first, detailsScroll)
            assertEquals(120, detailsScroll.value)
            back()
            assertNull(selected)
            assertEquals(BrowseSection.History, section)
            assertSame(historyGrid, grid)
            assertEquals(listOf(AppScreenKey.Home), screenPath.keys)
        }
    }

    @Test
    fun relatedTitlesUnwindBeforeReturningToTheCollectionAndItsParentProfile() = runBlocking {
        runActions {
            login(account, "session", remember = false)
            panel = DesktopPanel.Profile
            val navigation = checkNotNull(accountNavigation)
            val friends = ClientAccountPage.Person()
            navigation.show(friends)
            friends.routes(account.id).open(PeopleRoute.Profile(7))
            val page = ClientAccountPage.Collections(7)
            navigation.show(page)
            page.collections.search("Зима")
            val collection = DesktopSelectedCollection(9)
            page.collections.selected = collection

            openFromAccount(1, navigation)
            assertNull(panel)
            withTimeout(5_000) { while (loading) delay(1) }
            assertEquals(1L, details?.info?.id)
            val originalScroll = detailsScroll
            originalScroll.scrollTo(240)
            open(2)
            assertEquals(listOf(AppScreenKey.Home, AppScreenKey.Details(1), AppScreenKey.Details(2)), screenPath.keys)
            assertEquals(0, detailsScroll.value)
            back()
            assertNull(panel)
            assertEquals(1L, selected)
            assertEquals(listOf(AppScreenKey.Home, AppScreenKey.Details(1)), screenPath.keys)
            assertSame(originalScroll, detailsScroll)
            assertEquals(240, detailsScroll.value)
            back()
            assertEquals(listOf(AppScreenKey.Home), screenPath.keys)
            assertEquals(0, detailsScroll.value)

            assertNull(selected)
            assertSame(navigation, accountNavigation)
            assertNull(panel)
            assertSame(page, mainPage)
            assertSame(collection, (navigation.pages.last() as ClientAccountPage.Collections).collections.selected)
            assertEquals("Зима", page.collections.query)
            back()
            assertNull(page.collections.selected)
            assertSame(page, mainPage)
            assertTrue(page.collections.searchField.visible)
            back()
            assertFalse(page.collections.searchField.visible)
            assertEquals("", page.collections.query)
            assertSame(page, mainPage)
            back()
            assertNull(mainPage)
            assertEquals(DesktopPanel.Profile, panel)
            assertSame(friends, navigation.pages.single())
            assertEquals(7L, (friends.routes(account.id).page as PeopleRoute.Profile).id)
        }
        Unit
    }

    @Test
    fun ownFavoritesReturnThroughThePickerAndSameProfileAboveHistory() = runBlocking<Unit> {
        runActions {
            login(account, "session", remember = false)
            select(BrowseSection.History)
            val historyGrid = grid
            panel = DesktopPanel.Profile
            val navigation = checkNotNull(accountNavigation)
            val person = ClientAccountPage.Person(account.id)
            navigation.show(person)
            val people = person.routes(account.id)
            val profile = people.page as PeopleRoute.Profile
            val picker = PeopleRoute.Lists(account.id)
            people.open(picker)
            people.openList(account.id, PeopleRoute.Titles("Favorites", listOf(1), account.id),
                openLibrary = navigation::openLibrary,
                openPublic = { _, _ -> error("Unexpected public list") })
            awaitLoad()
            assertEquals(CatalogTarget.Library, list)
            assertEquals(LibrarySection.Favorites, library.section)
            assertNull(panel)
            assertNull(mainPage)
            back()
            assertSame(navigation, accountNavigation)
            assertEquals(ProfileMenuEntry.Me, navigation.preferredProfileEntry)
            assertSame(person, navigation.pages.single())
            assertSame(picker, people.page)
            assertEquals(UserAnimeListMark.displayOrder.size, picker.selectedIndex)
            people.back { error("The picker must return to the profile") }
            assertSame(profile, people.page)
            assertTrue(profile.preferLists)
            assertEquals(BrowseSection.History, section)
            assertSame(historyGrid, grid)
        }
    }

    @Test
    fun profileListsReturnToTheirEntryAndDirectTabsDiscardTheAccountStack() = runBlocking {
        runActions {
            select(BrowseSection.History)
            panel = DesktopPanel.Profile
            val guest = checkNotNull(accountNavigation)
            openSiteList(guest, CatalogTarget.Library)
            assertEquals(DesktopPanel.Profile, panel)
            assertSame(guest, accountNavigation)
            assertEquals(BrowseSection.History, section)
            login(account, "session", remember = false)
            select(BrowseSection.History)
            val historyGrid = grid
            panel = DesktopPanel.Profile
            val navigation = checkNotNull(accountNavigation)
            openSiteList(navigation, CatalogTarget.Library)
            awaitLoad()
            assertEquals(CatalogTarget.Library, list)
            assertNull(panel)
            reload()
            awaitLoad()
            back()
            assertSame(navigation, accountNavigation)
            assertEquals(ProfileMenuEntry.Library, navigation.preferredProfileEntry)
            assertSame(historyGrid, grid)
            assertEquals(BrowseSection.History, section)
            val subscriptions = ClientAccountPage.Subscriptions()
            navigation.show(subscriptions)
            assertSame(subscriptions, mainPage)
            assertNull(panel)
            panel = DesktopPanel.Settings
            assertSame(subscriptions, mainPage)
            closePanel()
            assertSame(navigation, accountNavigation)
            assertNull(panel)
            openFromAccount(1L, navigation)
            awaitLoad()
            assertNull(mainPage)
            back()
            assertSame(subscriptions, mainPage)
            back()
            assertEquals(DesktopPanel.Profile, panel)
            val person = ClientAccountPage.Person(7)
            navigation.show(person)
            val routes = person.routes(account.id)
            val lists = PeopleRoute.Lists(7)
            routes.open(lists)
            val titles = ClientAccountPage.UserTitles(7, PeopleRoute.Titles("Смотрю", listOf(1L), 7))
            navigation.show(titles)
            assertSame(titles, mainPage)
            assertSame(titles.titles, catalogPages.userList(checkNotNull(currentPage)))
            assertEquals("Смотрю", mainPage?.mainTitle(account.id, preferences.uiLanguage))
            back()
            assertSame(lists, routes.page)
            assertNull(mainPage)
            navigation.show(ClientAccountPage.Collections(7))
            select(BrowseSection.Downloads)
            assertNull(accountNavigation)
            assertNull(mainPage)
            back()
            assertEquals(BrowseSection.Catalog, section)
            assertNull(panel)
        }
        Unit
    }

    @Test
    fun reselectingCollectionsAndSubscriptionsKeepsSearchScrollAndTheOriginalMenu() = runBlocking {
        runActions {
            panel = DesktopPanel.Shortcuts
            val menu = checkNotNull(accountNavigation)
            openSiteList(menu, CatalogTarget.Collections)
            val page = mainPage as ClientAccountPage.PublicCollections
            assertEquals(CatalogTarget.Collections, currentPage?.target)
            val collections = page.browser.collections
            collections.search("Зима")
            collections.scroll.requestScrollToItem(12)
            repeat(2) {
                panel = DesktopPanel.Shortcuts
                openSiteList(checkNotNull(accountNavigation), CatalogTarget.Collections)
                assertSame(menu, accountNavigation)
                assertSame(page, mainPage)
                assertEquals("Зима", collections.query)
                assertEquals(12, collections.scroll.firstVisibleItemIndex)
            }
            back()
            assertFalse(collections.searchField.visible)
            back()
            assertEquals(DesktopPanel.Shortcuts, panel)
            back()
            assertNull(accountNavigation)

            login(account, "session", remember = false)
            panel = DesktopPanel.Profile
            val profileMenu = checkNotNull(accountNavigation)
            val subscriptions = ClientAccountPage.Subscriptions()
            profileMenu.show(subscriptions)
            val browser = subscriptions.browser
            browser.track = SubscriptionTrack.Dub
            browser.searchField.search("Весна")
            browser.scroll.requestScrollToItem(9)
            panel = DesktopPanel.Profile
            checkNotNull(accountNavigation).show(ClientAccountPage.Subscriptions())
            assertSame(profileMenu, accountNavigation)
            assertSame(subscriptions, mainPage)
            assertEquals("Весна", browser.searchField.query)
            assertEquals(9, browser.scroll.firstVisibleItemIndex)
            back()
            assertFalse(browser.searchField.visible)
            back()
            assertEquals(DesktopPanel.Profile, panel)
            assertEquals(ProfileMenuEntry.Subscriptions, profileMenu.preferredProfileEntry)
            back()
            assertNull(accountNavigation)
        }
        Unit
    }

    @Test
    fun reselectingAnEarlierListPopsOnlyTheInterveningLists() = runBlocking {
        runActions {
            login(account, "session", remember = false)
            select(BrowseSection.History)
            panel = DesktopPanel.Profile
            val profileMenu = checkNotNull(accountNavigation)
            openSiteList(profileMenu, CatalogTarget.Library)
            awaitLoad()
            selectLibrarySection(LibrarySection.Favorites)
            val favoritesGrid = grid
            panel = DesktopPanel.Shortcuts
            val menu = checkNotNull(accountNavigation)
            val collections = ClientAccountPage.PublicCollections()
            menu.show(collections)
            collections.browser.collections.open(7)
            panel = DesktopPanel.Shortcuts
            openSiteList(checkNotNull(accountNavigation), CatalogTarget.Ongoing)
            awaitLoad()
            panel = DesktopPanel.Shortcuts
            checkNotNull(accountNavigation).show(ClientAccountPage.PublicCollections())
            assertSame(menu, accountNavigation)
            assertSame(collections, mainPage)
            assertNull(collections.browser.collections.selected)
            assertSame(favoritesGrid, grid)

            panel = DesktopPanel.Shortcuts
            openSiteList(checkNotNull(accountNavigation), CatalogTarget.Top)
            awaitLoad()
            panel = DesktopPanel.Profile
            openSiteList(checkNotNull(accountNavigation), CatalogTarget.Library)
            assertNull(accountNavigation)
            assertEquals(LibrarySection.Favorites, library.section)
            assertEquals(listOf(3L), items.map(Anime::id))
            assertSame(favoritesGrid, grid)
            back()
            assertEquals(BrowseSection.History, section)
            assertSame(profileMenu, accountNavigation)
            back()
            assertNull(accountNavigation)
        }
        Unit
    }

    @Test
    fun favoritesOpenedFromAnAuthorsCollectionsRestoreCommentsAndTheEntireTitleTrail() = runBlocking {
        runActions {
            login(account, "session", remember = false)
            panel = DesktopPanel.Shortcuts
            val menu = checkNotNull(accountNavigation)
            val original = ClientAccountPage.PublicCollections()
            menu.show(original)
            openFromAccount(1, menu)
            awaitLoad()
            val parent = checkNotNull(details)
            open(2)
            awaitLoad()
            val title = checkNotNull(details)
            val scroll = detailsScroll
            scroll.scrollTo(155)
            panel = DesktopPanel.Comments
            val comments = checkNotNull(accountNavigation)
            comments.person(7)
            val author = comments.pages.single()
            val ownerList = ClientAccountPage.Collections(7)
            comments.show(ownerList)
            panel = DesktopPanel.Profile
            val profileMenu = checkNotNull(accountNavigation)
            openSiteList(profileMenu, CatalogTarget.Library)
            awaitLoad()
            selectLibrarySection(LibrarySection.Favorites)
            assertNull(selected)
            assertEquals(listOf(AppScreenKey.Home, AppScreenKey.Details(1), AppScreenKey.Details(2)), screenPath.keys)
            assertEquals(listOf(3L), items.map(Anime::id))
            open(items.single().id)
            awaitLoad()
            assertTrue(error != null)
            assertEquals(listOf(AppScreenKey.Home, AppScreenKey.Details(1), AppScreenKey.Details(2), AppScreenKey.Details(3)), screenPath.keys)
            back()
            back()
            assertSame(profileMenu, accountNavigation)
            assertSame(ownerList, mainPage)
            closePanel()
            back()
            assertSame(comments, accountNavigation)
            assertSame(author, comments.pages.single())
            comments.dismiss(author)
            assertEquals(DesktopPanel.Comments, panel)
            assertEquals(2L, selected)
            closePanel()
            assertSame(title, details)
            assertSame(scroll, detailsScroll)
            assertEquals(155, detailsScroll.value)
            back()
            assertSame(parent, details)
            back()
            assertSame(original, mainPage)
            assertNull(selected)
        }
        Unit
    }

    @Test
    fun libraryCanRevealItsOwningTitleAndRestoreBothListVisits() = runBlocking<Unit> {
        runActions {
            login(account, "session", remember = false)
            panel = DesktopPanel.Profile
            openSiteList(checkNotNull(accountNavigation), CatalogTarget.Library)
            awaitLoad()
            selectLibrarySection(LibrarySection.Favorites)
            val rootGrid = grid
            val rootTitles = libraryTitles
            open(1)
            awaitLoad()
            val owner = checkNotNull(details)
            panel = DesktopPanel.Profile
            openSiteList(checkNotNull(accountNavigation), CatalogTarget.Library)
            awaitLoad()
            selectLibrarySection(library.settings.order.first { it != LibrarySection.Favorites })
            val innerGrid = grid
            open(1)
            assertSame(owner, details)
            assertEquals(1L, visibleTitle)
            assertEquals(listOf(AppScreenKey.Home, AppScreenKey.Details(1)), screenPath.keys)
            assertFalse(loading)
            back()
            assertSame(innerGrid, grid)
            assertEquals(CatalogTarget.Library, currentPage?.target)
            back()
            assertEquals(DesktopPanel.Profile, panel)
            back()
            assertSame(owner, details)
            back()
            assertEquals(LibrarySection.Favorites, library.section)
            assertEquals(rootTitles, libraryTitles)
            assertSame(rootGrid, grid)
            assertEquals(listOf(3L), items.map(Anime::id))
        }
    }

    @Test
    fun previouslyVisitedOwnerCannotInterceptBackOverANewerList() = runBlocking<Unit> {
        runActions {
            login(account, "session", remember = false)
            for (id in listOf(1L, 2L)) {
                open(id)
                awaitLoad()
                panel = DesktopPanel.Profile
                openSiteList(checkNotNull(accountNavigation), CatalogTarget.Library)
                awaitLoad()
            }
            open(1)
            awaitLoad()
            assertEquals(1L, visibleTitle)
            back()
            assertEquals(2L, currentPage?.owner)
            back()
            assertEquals(DesktopPanel.Profile, panel)
            back()
            assertEquals(2L, visibleTitle)
            back()
            assertEquals(1L, currentPage?.owner)
            back()
            back()
            assertEquals(1L, visibleTitle)
            assertTrue(catalogPages.stack.isEmpty())
        }
    }

    @Test
    fun selectingTheOwningTitleInItsCollectionReusesLoadedDetails() = runBlocking {
        var requests = 0
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime" -> "[]"
                "/anime/1" -> {
                    requests++
                    """{"anime_id":1,"title":"Title"}"""
                }
                else -> throw AssertionError("Unexpected request $path")
            }
        }
        runActions(api) {
            open(1)
            awaitLoad()
            val title = checkNotNull(details)
            openTitleMaterial(ClientAccountPage.PublicCollections(1))
            val navigation = checkNotNull(accountNavigation)
            val page = mainPage as ClientAccountPage.PublicCollections
            page.browser.collections.open(11)
            openFromAccount(1, navigation)
            assertFalse(loading)
            assertEquals(1L, visibleTitle)
            assertSame(title, details)
            back()
            assertSame(page, mainPage)
            assertEquals(11L, page.browser.collections.selected?.id)
            back()
            back()
            assertNull(accountNavigation)
            assertSame(title, details)
            assertEquals(listOf(AppScreenKey.Home, AppScreenKey.Details(1)), screenPath.keys)
        }
        assertEquals(1, requests)
    }

    @Test
    fun guestTitleCollectionsRestoreTheTitleAndItsOriginalListEvenAfterAnOfflineChild() = runBlocking {
        runActions {
            panel = DesktopPanel.Shortcuts
            val original = checkNotNull(accountNavigation)
            val all = ClientAccountPage.PublicCollections()
            original.show(all)
            all.browser.collections.open(11)
            openFromAccount(1, original)
            awaitLoad()
            val title = checkNotNull(details)
            val scroll = detailsScroll
            scroll.scrollTo(120)
            openTitleMaterial(ClientAccountPage.PublicCollections(2))
            assertNull(accountNavigation)
            openTitleMaterial(ClientAccountPage.PublicCollections(1))
            val navigation = checkNotNull(accountNavigation)
            val page = mainPage as ClientAccountPage.PublicCollections
            openTitleMaterial(ClientAccountPage.Posts(animeId = 1))
            assertSame(page, mainPage)
            assertEquals(1L, page.browser.animeId)
            assertNull(panel)
            assertNull(visibleTitle)
            val list = page.browser.collections
            list.search("лето")
            list.open(22)
            // Opening the public directory from the toolbar must not reuse or clear this title's feed.
            panel = DesktopPanel.Shortcuts
            val directory = ClientAccountPage.PublicCollections()
            checkNotNull(accountNavigation).show(directory)
            assertSame(directory, mainPage)
            back()
            back()
            assertSame(page, mainPage)
            assertEquals(22L, list.selected?.id)
            for (id in listOf(2L, 3L)) {
                openFromAccount(id, navigation)
                awaitLoad()
                assertEquals(listOf(AppScreenKey.Home, AppScreenKey.Details(1), AppScreenKey.Details(id)), screenPath.keys)
                if (id == 3L) assertTrue(error != null) else assertEquals(id, visibleTitle)
                back()
                assertSame(page, mainPage)
                assertEquals(22L, list.selected?.id)
                assertEquals("лето", list.query)
            }
            back()
            assertNull(list.selected)
            back()
            assertFalse(list.searchField.visible)
            assertSame(page, mainPage)
            back()
            assertNull(accountNavigation)
            assertSame(title, details)
            assertSame(scroll, detailsScroll)
            assertEquals(120, detailsScroll.value)
            assertEquals(listOf(AppScreenKey.Home, AppScreenKey.Details(1)), screenPath.keys)
            back()
            assertSame(all, mainPage)
            assertEquals(11L, all.browser.collections.selected?.id)
        }
        Unit
    }

    @Test
    fun nestedTitleNewsRestoresEachPublicationEvenAfterAnOfflineTitle() = runBlocking {
        runActions {
            login(account, "session", remember = false)
            panel = DesktopPanel.Profile
            val outer = checkNotNull(accountNavigation)
            val page = ClientAccountPage.Posts(account.id)
            outer.show(page)
            openFromAccount(1, outer)
            withTimeout(5_000) { while (loading) delay(1) }
            assertEquals(1L, selected)
            openTitleMaterial(ClientAccountPage.Posts(animeId = 1))
            val inner = checkNotNull(accountNavigation)
            for (id in listOf(2L, 3L)) {
                openFromAccount(id, inner)
                withTimeout(5_000) { while (loading) delay(1) }
                assertEquals(id, selected)
                if (id == 3L) assertTrue(error != null) else assertEquals(2L, details?.info?.id)
                back()
                assertSame(inner, accountNavigation)
                assertEquals(1L, (mainPage as ClientAccountPage.Posts).animeId)
                assertNull(panel)
                assertEquals(1L, selected)
            }
            back()
            assertNull(panel)
            assertEquals(1L, selected)
            back()
            assertSame(outer, accountNavigation)
            assertSame(page, outer.pages.last())
            assertNull(selected)
        }
        Unit
    }

    @Test
    fun temporaryPanelsKeepTheCollectionReturnPointButTabsAndViewersDiscardIt() = runBlocking {
        runActions {
            login(account, "session", remember = false)
            fun openCollectionsPage(): ClientAccountPage.PublicCollections {
                panel = DesktopPanel.Shortcuts
                return ClientAccountPage.PublicCollections().also(checkNotNull(accountNavigation)::show)
            }
            fun openCollection(): DesktopAccountNavigation {
                val page = openCollectionsPage()
                val navigation = checkNotNull(accountNavigation)
                page.browser.collections.selected = DesktopSelectedCollection(7)
                openFromAccount(1, navigation)
                return navigation
            }
            val original = openCollection()
            panel = DesktopPanel.Search
            back()
            back()
            assertNull(panel)
            assertNull(selected)
            assertSame(original, accountNavigation)
            assertTrue(mainPage is ClientAccountPage.PublicCollections)
            select(BrowseSection.Catalog)
            openFromAccount(2, original)
            assertNull(selected)

            openCollection()
            select(BrowseSection.Downloads)
            open(2)
            back()
            assertNull(panel)

            val previousViewer = openCollection()
            logout()
            assertEquals(1L, visibleTitle)
            assertNull(accountNavigation)
            val guest = openCollectionsPage()
            openFromAccount(2, previousViewer)
            assertEquals(1L, selected)
            assertNull(visibleTitle)
            assertNull(guest.browser.collections.selected)
            back()
            open(2)
            back()
            assertNull(panel)
        }
        Unit
    }

    @Test
    fun catalogSurvivesNavigationButReloadAndAccountChangesRequestFreshData() = runBlocking {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val payload = when (request.url.encodedPath) {
                "/video/watch-history" -> "[]"
                "/anime" -> {
                    calls++
                    """[{"anime_id":$calls,"title":"Title $calls"}]"""
                }
                else -> throw AssertionError(request.url.encodedPath)
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$payload}""".toResponseBody()).build()
        }.build()
        val state = DesktopState(
            this, DesktopCatalog(YummyAnimeApi(client)), shelf, DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        suspend fun ready() = withTimeout(5_000) { while (state.loading) delay(2) }
        state.start()
        ready()
        assertEquals(1, calls)
        val grid = state.grid
        val entries = state.items
        state.select(BrowseSection.History)
        state.select(BrowseSection.Catalog)
        assertSame(grid, state.grid)
        assertSame(entries, state.items)
        assertFalse(state.loading)
        assertEquals(1, calls)
        state.reload()
        assertEquals(entries, state.items)
        ready()
        assertEquals(2L, state.items.single().id)
        state.login(account, "test-session", remember = false)
        ready()
        assertEquals(3L, state.items.single().id)
        state.query = "Another"
        state.select(BrowseSection.Catalog)
        ready()
        assertEquals(4L, state.items.single().id)
        state.logout()
        ready()
        assertEquals(5L, state.items.single().id)
    }

    @Test
    fun guestConnectionLossRestoresTheListOrParentTitleAndKeepsItsViewport() = runBlocking<Unit> {
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime" -> """[{"anime_id":1,"title":"First"},{"anime_id":2,"title":"Second"}]"""
                "/anime/1" -> """{"anime_id":1,"title":"First"}"""
                "/anime/2" -> throw java.net.UnknownHostException()
                else -> throw AssertionError(path)
            }
        }
        runActions(api) {
            awaitLoad()
            val original = items
            val viewport = grid
            open(2)
            awaitLoad()
            assertNull(selected)
            assertNull(error)
            assertTrue(!message.isNullOrBlank())
            assertSame(original, items)
            assertSame(viewport, grid)
            message = null
            open(1)
            awaitLoad()
            val title = checkNotNull(details)
            val scroll = detailsScroll
            open(2)
            awaitLoad()
            assertEquals(1L, selected)
            assertSame(title, details)
            assertSame(scroll, detailsScroll)
            assertTrue(!message.isNullOrBlank())
            back()
            assertNull(selected)
            assertSame(viewport, grid)
        }
    }

    @Test
    fun aMenuVisitOverAFailedTitleRestoresTheCatalogBeforeRetryingDetails() = runBlocking {
        var requests = 0
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime" -> {
                    requests++
                    """[{"anime_id":$requests,"title":"Row $requests"}]"""
                }
                "/anime/1" -> throw java.io.IOException("offline")
                else -> throw AssertionError(path)
            }
        }
        runActions(api) {
            awaitLoad()
            val original = items
            val viewport = grid
            open(1)
            awaitLoad()
            assertTrue(error != null)
            panel = DesktopPanel.Shortcuts
            val menu = checkNotNull(accountNavigation)
            openSiteList(menu, CatalogTarget.Top)
            awaitLoad()
            assertEquals(2L, items.single().id)
            back()
            awaitLoad()
            assertSame(menu, accountNavigation)
            back()
            assertEquals(1L, selected)
            back()
            assertNull(selected)
            assertSame(original, items)
            assertSame(viewport, grid)
            assertFalse(loading)
            assertEquals(2, requests)
        }
        Unit
    }

    @Test
    fun returningToACompletedMarkFilteredCatalogRestartsAtItsFirstPageAfterAnEdit() = runBlocking {
        var watched = false
        var checks = 0
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/video/watch-history" -> "[]"
                "/users/42/lists/2" -> {
                    checks++
                    if (watched) """[{"anime_id":1,"title":"First"}]""" else "[]"
                }
                "/anime" -> {
                    assertEquals("0", request.url.queryParameter("offset"))
                    """[{"anime_id":1,"title":"First"},{"anime_id":2,"title":"Second"}]"""
                }
                "/anime/1" -> """{"anime_id":1,"title":"First"}"""
                else -> throw AssertionError(path)
            }
        }
        runActions(api) {
            login(account, "session", remember = false)
            awaitLoad()
            applyFilters(BrowseFilters(excludedUserMarks = setOf("2")))
            awaitLoad()
            assertFalse(hasMore)
            assertEquals(1, checks)
            val viewport = grid
            open(1)
            awaitLoad()
            watched = true
            libraryChanged(sessionRevision)
            back()
            awaitLoad()
            assertEquals(2, checks)
            assertEquals(listOf(2L), items.map { it.id })
            assertSame(viewport, grid)
        }
        Unit
    }

    @Test
    fun markChangeReplacesAnInFlightCatalogReadWithoutWaitingForItsResponse() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val checks = java.util.concurrent.atomic.AtomicInteger()
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/video/watch-history" -> "[]"
                "/users/42/lists/2" -> {
                    if (checks.incrementAndGet() == 1) {
                        started.complete(Unit)
                        check(release.await(10, TimeUnit.SECONDS))
                        "[]"
                    } else """[{"anime_id":1,"title":"First"}]"""
                }
                "/anime" -> {
                    assertEquals("0", request.url.queryParameter("offset"))
                    """[{"anime_id":1,"title":"First"},{"anime_id":2,"title":"Second"}]"""
                }
                else -> throw AssertionError(path)
            }
        }
        val state = runActions(api) {
            login(account, "session", remember = false)
            awaitLoad()
            applyFilters(BrowseFilters(excludedUserMarks = setOf("2")))
            try {
                withTimeout(5_000) { started.await() }
                val viewport = grid
                libraryChanged(sessionRevision - 1)
                assertEquals(1, checks.get())
                libraryChanged(sessionRevision)
                awaitLoad()
                assertEquals(2, checks.get())
                assertEquals(listOf(2L), items.map { it.id })
                assertSame(viewport, grid)
                select(BrowseSection.History)
                select(BrowseSection.Catalog)
                assertSame(viewport, grid)
                assertFalse(loading)
            } finally {
                release.countDown()
            }
        }
        assertEquals(listOf(2L), state.items.map { it.id })
        assertNull(state.error)
        assertEquals(2, checks.get())
    }

    @Test
    fun backRetriesTheParentWhenItWasCoveredBeforeItsFirstResponse() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime" -> "[]"
                "/anime/1" -> if (started.complete(Unit)) {
                    check(release.await(5, TimeUnit.SECONDS))
                    """{"anime_id":1,"title":"Stale"}"""
                } else """{"anime_id":1,"title":"Restored"}"""
                "/anime/2" -> """{"anime_id":2,"title":"Child"}"""
                else -> throw AssertionError(path)
            }
        }
        val state = runActions(api) {
            open(1)
            val viewport = detailsScroll
            try {
                withTimeout(5_000) { started.await() }
                open(2)
                awaitLoad()
                assertEquals(2L, selected)
                back()
                assertEquals(1L, selected)
                assertSame(viewport, detailsScroll)
                awaitLoad()
            } finally {
                release.countDown()
            }
        }
        assertEquals("Restored", state.details?.info?.title)
        assertEquals(listOf(AppScreenKey.Home, AppScreenKey.Details(1)), state.screenPath.keys)
    }

    @Test
    fun failedParentRetainsItsRouteAndOriginalListWhenOpeningAnotherTitle() = runBlocking {
        runActions {
            select(BrowseSection.History)
            val original = grid
            open(3)
            awaitLoad()
            assertTrue(error != null)
            open(1)
            awaitLoad()
            back()
            awaitLoad()
            assertEquals(3L, selected)
            assertTrue(error != null)
            back()
            assertNull(selected)
            assertEquals(BrowseSection.History, section)
            assertSame(original, grid)
            assertNull(error)
        }
        Unit
    }

    @Test
    fun titleRefreshKeepsTheCurrentDetailsOnFailureWithoutAddingABackStep() = runBlocking {
        var calls = 0
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime", "/video/watch-history" -> "[]"
                "/anime/1" -> {
                    calls++
                    if (calls == 2 || request.header("Authorization") != null) throw java.io.IOException("offline")
                    """{"anime_id":1,"title":"Title $calls"}"""
                }
                "/anime/2" -> throw java.io.IOException("offline")
                else -> throw AssertionError(path)
            }
        }
        runActions(api) {
            open(1)
            awaitLoad()
            val original = checkNotNull(details)
            reload()
            reload()
            assertTrue(loading)
            assertSame(original, details)
            awaitLoad()
            assertEquals(2, calls)
            assertSame(original, details)
            assertEquals("Не удалось открыть тайтл.", message)
            message = null
            reload()
            awaitLoad()
            assertEquals("Title 3", details?.info?.title)
            assertNull(message)

            open(2)
            assertNull(details)
            awaitLoad()
            assertNull(details)
            assertTrue(error != null)
            back()
            assertEquals("Title 3", details?.info?.title)
            back()
            assertNull(selected)

            open(1)
            awaitLoad()
            login(account, "session", remember = false)
            assertNull(details)
            open(1)
            awaitLoad()
            assertNull(details)
            assertTrue(error != null)
        }
        Unit
    }

    @Test
    fun retryReplacesTheCatalogAfterFailedRefreshAndAppendsAfterFailedNextPage() = runBlocking {
        val offsets = mutableListOf<Int>()
        val api = offlineCommunityApi { request ->
            assertEquals("/anime", request.url.encodedPath)
            val offset = checkNotNull(request.url.queryParameter("offset")).toInt()
            offsets += offset
            if (offsets.size == 2 || offsets.size == 4) throw java.io.IOException("offline")
            val first = if (offsets.size == 1) 0 else 100 + offset
            val count = if (offset == 0) CatalogPageRequest.DEFAULT_LIMIT else 1
            (1..count).joinToString(prefix = "[", postfix = "]") {
                """{"anime_id":${first + it},"title":"Title $it"}"""
            }
        }
        runActions(api) {
            awaitLoad()
            val original = items
            val originalGrid = grid
            reload()
            awaitLoad()
            assertTrue(error != null && hasMore)
            assertSame(original, items)
            select(BrowseSection.History)
            select(BrowseSection.Catalog)
            assertTrue(error != null && paging.retryRefresh)
            assertSame(original, items)
            load()
            assertFalse(loading)
            retry()
            retry()
            awaitLoad()
            assertNull(error)
            assertSame(originalGrid, grid)
            assertEquals((101L..(100L + CatalogPageRequest.DEFAULT_LIMIT)).toList(), items.map { it.id })
            load()
            awaitLoad()
            assertTrue(error != null && hasMore)
            assertEquals(CatalogPageRequest.DEFAULT_LIMIT, items.size)
            retry()
            awaitLoad()
            assertNull(error)
            assertEquals((101L..(101L + CatalogPageRequest.DEFAULT_LIMIT)).toList(), items.map { it.id })
            assertFalse(hasMore)
            retry()
            assertFalse(loading)
            assertEquals(listOf(0, 0, 0, CatalogPageRequest.DEFAULT_LIMIT, CatalogPageRequest.DEFAULT_LIMIT), offsets)
        }
        Unit
    }

    @Test
    fun failedPageKeepsRetryOnReturnButNeverFollowsAnotherSectionOrViewer() = runBlocking {
        val offsets = mutableListOf<Int>()
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/video/watch-history" -> "[]"
                "/anime/1" -> """{"anime_id":1,"title":"First"}"""
                "/anime" -> {
                    val offset = checkNotNull(request.url.queryParameter("offset")).toInt()
                    offsets += offset
                    when {
                        request.header("Authorization") != null -> """[{"anime_id":91,"title":"Other"}]"""
                        offset == 0 -> (1..CatalogPageRequest.DEFAULT_LIMIT).joinToString(prefix = "[", postfix = "]") {
                            """{"anime_id":$it,"title":"Title $it"}"""
                        }
                        else -> throw java.io.IOException("offline")
                    }
                }
                else -> throw AssertionError(path)
            }
        }
        runActions(api) {
            awaitLoad()
            val original = items
            val viewport = grid
            load()
            awaitLoad()
            val failed = checkNotNull(error)
            open(1)
            awaitLoad()
            assertNull(error)
            back()
            assertEquals(failed, error)
            select(BrowseSection.History)
            assertNull(error)
            select(BrowseSection.Catalog)
            assertEquals(failed, error)
            assertEquals(failed, paging.error)
            assertSame(viewport, grid)
            assertFalse(loading)
            assertSame(original, items)
            load()
            assertFalse(loading)
            assertEquals(listOf(0, CatalogPageRequest.DEFAULT_LIMIT), offsets)
            retry()
            assertTrue(loading)
            assertNull(error)
            awaitLoad()
            assertEquals(failed, error)
            assertEquals(listOf(0, CatalogPageRequest.DEFAULT_LIMIT, CatalogPageRequest.DEFAULT_LIMIT), offsets)
            retry()
            assertTrue(loading)
            select(BrowseSection.History)
            assertFalse(loading)
            assertNull(error)
            select(BrowseSection.Catalog)
            assertEquals(failed, error)
            assertFalse(loading)
            login(account, "session", remember = false)
            awaitLoad()
            retry()
            assertFalse(loading)
            assertNull(error)
            assertEquals(91L, items.single().id)
        }
        Unit
    }

    @Test
    fun libraryRefreshRetainsTheGridAndReplacesTheListOnlyAfterSuccessfulRetry() = runBlocking {
        var libraryCalls = 0
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/video/watch-history" -> "[]"
                "/users/42/lists" -> {
                    libraryCalls++
                    if (libraryCalls == 2) throw java.io.IOException("offline")
                    """[{"anime_id":$libraryCalls,"user":{"list":{"is_fav":true}}}]"""
                }
                "/anime" -> request.url.queryParameter("ids")?.let {
                    """[{"anime_id":$it,"title":"Title $it"}]"""
                } ?: "[]"
                else -> throw AssertionError(path)
            }
        }
        runActions(api) {
            login(account, "session", remember = false)
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            val originalGrid = grid
            val original = items
            assertEquals(1L, original.single().id)
            reload()
            assertSame(original, items)
            awaitLoad()
            assertTrue(error != null)
            assertSame(original, items)
            assertSame(originalGrid, grid)
            retry()
            awaitLoad()
            assertNull(error)
            assertEquals(3L, items.single().id)
            assertSame(originalGrid, grid)
        }
        Unit
    }

    @Test
    fun siteListsPageIndependentlyAndReturnToTheExactFilteredCatalog() = runBlocking {
        val pages = mutableListOf<Pair<Int, Int>>()
        var failNextPage = false
        val api = offlineCommunityApi { request ->
            val url = request.url
            assertEquals("/anime", url.encodedPath)
            assertNull(request.header("Authorization"))
            val offset = checkNotNull(url.queryParameter("offset")).toInt()
            val limit = checkNotNull(url.queryParameter("limit")).toInt()
            val status = url.queryParameter("status")
            when {
                url.queryParameter("q") != null -> {
                    assertEquals("Ветер", url.queryParameter("q"))
                    assertEquals("drama", url.queryParameter("genres"))
                    """[{"anime_id":701,"title":"Ветер"}]"""
                }
                status == "announcement" -> "[]"
                else -> {
                    assertNull(url.queryParameter("genres"))
                    assertEquals("top", url.queryParameter("sort"))
                    if (status == "ongoing" && offset == 24 && failNextPage) throw java.io.IOException("offline")
                    pages += offset to limit
                    val count = if (status == "ongoing" && offset > 0) 2 else limit
                    (1..count).joinToString(prefix = "[", postfix = "]") {
                        """{"anime_id":${offset + it},"title":"Title ${offset + it}"}"""
                    }
                }
            }
        }
        val state = DesktopState(
            this, DesktopCatalog(api), shelf, DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        suspend fun ready() = withTimeout(5_000) { while (state.loading) delay(2) }
        state.start()
        ready()
        state.query = "Ветер"
        val filters = BrowseFilters(genres = setOf("drama"))
        state.applyFilters(filters)
        ready()
        val originalGrid = state.grid
        val originalItems = state.items
        assertEquals(701L, originalItems.single().id)
        state.panel = DesktopPanel.Shortcuts
        val menu = checkNotNull(state.accountNavigation)
        pages.clear()
        state.openSiteList(menu, CatalogTarget.Top)
        ready()
        repeat(4) {
            assertTrue(state.hasMore)
            state.load()
            ready()
        }
        state.load()
        ready()
        assertEquals(listOf(0 to 24, 24 to 24, 48 to 24, 72 to 24, 96 to 4), pages)
        assertEquals((1L..100L).toList(), state.items.map { it.id })
        assertFalse(state.hasMore)
        state.back()
        assertSame(menu, state.accountNavigation)
        assertSame(originalGrid, state.grid)
        assertSame(originalItems, state.items)
        state.openSiteList(menu, CatalogTarget.Ongoing)
        ready()
        failNextPage = true
        state.load()
        ready()
        assertTrue(state.error != null)
        assertEquals(24, state.items.size)
        assertTrue(state.hasMore)
        failNextPage = false
        state.retry()
        ready()
        assertNull(state.error)
        assertEquals(26, state.items.size)
        assertFalse(state.hasMore)
        state.back()
        state.openSiteList(menu, CatalogTarget.Announcements)
        ready()
        assertTrue(state.items.isEmpty())
        assertFalse(state.hasMore)
        state.back()
        assertSame(originalGrid, state.grid)
        assertSame(originalItems, state.items)
        assertEquals("Ветер", state.query)
        assertEquals(filters, state.filters)
        assertSame(menu, state.accountNavigation)
        state.back()
        assertNull(state.panel)
    }

    private suspend fun DesktopState.awaitLoad() = withTimeout(5_000) { while (loading) delay(2) }

    private suspend fun runActions(
        api: YummyAnimeApi = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/video/watch-history" -> "[]"
                "/users/42/lists" -> """[{"anime_id":3,"user":{"list":{"is_fav":true}}}]"""
                "/anime" -> if (request.url.queryParameter("ids") == "3") {
                    """[{"anime_id":3,"title":"Site favorite"}]"""
                } else "[]"
                "/anime/1", "/anime/2" -> """{"anime_id":${path.last()},"title":"Title"}"""
                "/anime/3" -> throw java.io.IOException("Test connection unavailable")
                else -> throw AssertionError("Unexpected request $path")
            }
        },
        actions: suspend DesktopState.() -> Unit,
    ): DesktopState = coroutineScope {
        val state = DesktopState(
            this, DesktopCatalog(api), shelf, DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        assertTrue(state.initializing)
        state.start()
        assertFalse(state.initializing)
        state.actions()
        state
    }

    private fun progress(id: Long) = DesktopProgress(anime(id), 20, "1", "Voice", 100, 500, 1)

    private fun anime(id: Long) = Anime(
        id = id, title = "Title $id", description = "", posterUrl = "", animeUrl = "",
        year = null, rating = null, views = 0, status = "", type = "", genres = emptyList(), blockedIn = emptyList(),
    )
}
