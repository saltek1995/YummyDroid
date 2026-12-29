package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.LibraryPreferences
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.includes
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile

// This file is compiled and executed against both hosts, including their real data models.
class ClientContractTest {
    @Test
    fun signedInProfilesHaveOnlyWebsiteShortcutsAndNoDuplicateCommands() {
        val viewer = UserProfile(42, "Юки", "")
        for (pairing in ProfilePairing.entries) {
            val menu = ProfileMenuModel(viewer, pairing)
            assertEquals(listOf(
                ProfileMenuEntry.Library, ProfileMenuEntry.Subscriptions, ProfileMenuEntry.Notifications,
                ProfileMenuEntry.Messages, ProfileMenuEntry.Friends,
            ), menu.shortcuts)
            val all = menu.shortcuts + menu.account + menu.session + ProfileMenuEntry.Me
            val expected = ProfileMenuEntry.entries.filter { it != ProfileMenuEntry.SignIn && (it != ProfileMenuEntry.Pairing || pairing == ProfilePairing.ScanCode) }
            assertEquals(expected.toSet(), all.toSet())
            assertEquals(all.size, all.distinct().size)
        }
    }

    @Test
    fun guestOnlyHasSessionActionsAndOnlyTheReceiverOffersPhoneLogin() {
        val menu = ProfileMenuModel(null, ProfilePairing.ShowCode)
        assertTrue(menu.shortcuts.isEmpty())
        assertTrue(menu.account.isEmpty())
        assertEquals(listOf(ProfileMenuEntry.Pairing, ProfileMenuEntry.SignIn, ProfileMenuEntry.Accounts), menu.session)
        val scanner = menu.copy(pairing = ProfilePairing.ScanCode)
        assertTrue(scanner.shortcuts.isEmpty())
        assertEquals(listOf(ProfileMenuEntry.SignIn, ProfileMenuEntry.Accounts), scanner.session)
        assertEquals(ProfileMenuEntry.SignIn, scanner.preferred(ProfileMenuEntry.Pairing))
        val viewer = UserProfile(42, "Юки", "")
        assertFalse(menu.copy(profile = viewer).showPairing)
        assertTrue(scanner.copy(profile = viewer).showPairing)
    }

    @Test
    fun offlineProfileOnlyOffersCachedSiteDataAndReturnsToAnAvailableRow() {
        val guest = ProfileMenuModel(null, ProfilePairing.ShowCode, offline = true)
        assertTrue(guest.session.isEmpty())
        assertTrue(guest.shortcuts.isEmpty())
        assertTrue(guest.account.isEmpty())
        assertEquals(null, guest.preferred(ProfileMenuEntry.Notifications))
        val viewer = guest.copy(profile = UserProfile(42, "Юки", ""), pairing = ProfilePairing.ScanCode)
        assertEquals(listOf(ProfileMenuEntry.Library, ProfileMenuEntry.Notifications), viewer.shortcuts)
        assertEquals(ProfileMenuEntry.Library, viewer.preferred(ProfileMenuEntry.Messages))
        assertEquals(ProfileMenuEntry.Notifications, viewer.preferred(ProfileMenuEntry.Notifications))
        assertTrue(viewer.account.isEmpty())
        assertEquals(listOf(ProfileMenuEntry.SignOut), viewer.session)
    }

    @Test
    fun profileReturnsToTheShortcutThatOpenedThePageAndDropsUnavailableCommands() {
        val viewer = UserProfile(42, "Юки", "")
        val member = ProfileMenuModel(viewer, ProfilePairing.ScanCode)
        val guest = member.copy(profile = null)
        for (entry in ProfileMenuEntry.entries) {
            val area = entry.area ?: continue
            assertEquals(entry, area.menuEntry)
            assertTrue(area.availableFor(viewer.id))
            assertTrue(member.available(entry))
            if (area != ProfileArea.Accounts) {
                assertFalse(guest.available(entry))
                assertEquals(ProfileMenuEntry.SignIn, guest.preferred(entry))
            }
        }
        val public = setOf(ProfileArea.People, ProfileArea.News, ProfileArea.Reviews,
            ProfileArea.Bloggers, ProfileArea.Collections, ProfileArea.Accounts, ProfileArea.Pairing)
        for (area in ProfileArea.entries) {
            assertEquals(area in public, area.availableFor(null), area.name)
            assertEquals(area in public, area.availableFor(0), area.name)
        }
        assertEquals(42L, ProfileArea.Me.initialUser(42))
        assertEquals(null, ProfileArea.People.initialUser(42))
        assertEquals(null, ProfileArea.Friends.initialUser(42))
    }

    @Test
    fun eachMenuItemHasOneIndependentDestination() {
        val entries = SiteMenuAction.entries
        assertEquals(entries.size, entries.distinctBy { it.path }.size)
        assertEquals(entries.size, entries.distinctBy { it.route }.size)
        assertEquals(CatalogTarget.Feed, SiteMenuAction.Home.catalogTarget)
        assertEquals(ProfileArea.News, SiteMenuAction.News.publicArea)
        assertEquals(ProfileArea.Reviews, SiteMenuAction.Reviews.publicArea)
    }

    @Test
    fun libraryOrderCannotLoseOrDuplicateOnlineDestinations() {
        val planned = LibrarySection.Planned
        val order = listOf(planned, planned, LibrarySection.OfflineHistory)
        val settings = LibraryPreferences(order, AnimeSort.Random, reopenLastSection = true)
        val selection = LibrarySelection(settings, LibrarySection.Watched).restored()
        assertEquals(LibrarySection.Watched, selection.section)
        assertEquals(AnimeSort.Top, selection.settings.sort)
        assertEquals((listOf(planned) + LibrarySection.lists).distinct(), selection.settings.order)
        assertEquals(planned, selection.settings.initialSection("removed"))
        assertEquals(selection.settings.order + LibrarySection.OfflineHistory, selection.settings.sections(true))
        assertEquals(null, selection.settings.filters(LibrarySection.OfflineHistory))
        assertEquals(planned, selection.settings.copy(reopenLastSection = false).initialSection("Watched"))
    }

    @Test
    fun eachWebsiteStatusMatchesExactlyOneTabBesidesAllAndIndependentFavorite() {
        for (status in UserAnimeListMark.entries) {
            val mark = UserAnimeMark(status, isFavorite = true)
            val matching = LibrarySection.lists.filter { it.includes(mark) }
            val tab = LibrarySection.lists.single { it.mark == status }
            assertEquals(setOf(LibrarySection.All, LibrarySection.Favorites, tab), matching.toSet())
            assertEquals(setOf(status.id.toString()), tab.filters?.userMarks)
            assertFalse(tab.includes(null))
        }
        assertTrue(LibrarySection.All.includes(UserAnimeMark(isFavorite = true)))
    }

    @Test
    fun catalogSelectionsKeepTheirFiltersAndPageBounds() {
        assertEquals(setOf("ongoing"), SiteMenuAction.Ongoing.query(24, 24).filters.statuses)
        assertEquals(setOf("announcement"), SiteMenuAction.Announcements.query(24, 24).filters.statuses)
        val top = SiteMenuAction.Top.query(96, 24)
        assertEquals(AnimeSort.Top, top.filters.sort)
        assertEquals(4, top.limit)
        val random = SiteMenuAction.Random.query(0, 24)
        assertEquals(AnimeSort.Random, random.filters.sort)
        assertEquals(1, random.limit)
    }
}
