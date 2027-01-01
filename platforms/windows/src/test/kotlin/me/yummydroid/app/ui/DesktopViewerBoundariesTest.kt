package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.Density
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeCollectionSummary
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.NotificationLink
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.ViewedCollection
import me.yummydroid.app.ui.DesktopDownloads.Recording
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopViewerBoundariesTest : DesktopRenderFixture() {
    @Test
    fun cancelledProfileLaunchCanBeRetriedAndBrowserFailureStaysInTheProfileMenu() {
        val links = CopyOnWriteArrayList<String>()
        var dismissed = false
        val profile = UserProfile(42, "Viewer", "")
        withSettingsWindow({
            DesktopProfile(
                profile, signInNotice = null, onLogout = { error("Unexpected logout") },
                onPage = { error("Unexpected in-app route") }, onDismiss = { dismissed = true },
                openBrowser = { link ->
                    links.add(link)
                    if (links.size == 1) throw CancellationException("Launch cancelled")
                    throw IOException("Private browser failure")
                },
            )
        }) {
            activate(R.string.social_site_profile)
            withTimeout(5_000) { while (links.isEmpty()) settle() }
            settle()
            assertFalse(shows(R.string.ui_could_not_open_the_site))
            activate(R.string.social_site_profile)
            withTimeout(5_000) { while (!shows(R.string.ui_could_not_open_the_site)) settle() }
            assertFalse(shows("Private browser failure"))
            assertEquals(List(2) { "${DEFAULT_SITE_BASE_URL.trimEnd('/')}/users/id42" }, links.toList())
            assertFalse(dismissed)
            press(Key.Escape)
            assertTrue(dismissed)
        }
    }

    @Test
    fun pairingProfileUsesOnlyTheOfferedCredentialAndRedactsFailedValidation() = runBlocking<Unit> {
        val first = DesktopSavedLogin(42, "Private viewer", "first-private-token")
        val next = DesktopSavedLogin(71, "Second viewer", "replacement-private-token")
        val entries = listOf(first, next)
        val log = entries.toString()
        entries.forEach {
            assertFalse(log.contains(it.nickname))
            assertFalse(log.contains(it.token))
            assertFalse(log.contains(it.id.toString()))
        }
        val headers = mutableListOf<String>()
        val api = offlineCommunityApi { request ->
            assertEquals("/profile", request.url.encodedPath)
            headers += assertNotNull(request.header("Authorization"))
            if (headers.size == 1) throw IOException("Rejected ${first.token} for ${first.nickname}")
            """{"id":71,"nickname":"Second viewer"}"""
        }
        val catalog = DesktopCatalog(api, connected = { true })
        val failure = assertFailsWith<IOException> { catalog.profile(first.token) }
        assertEquals(desktopText(catalog.uiLanguage, R.string.session_profile_load_failed), failure.message)
        assertNull(failure.cause)
        assertEquals(UserProfile(next.id, next.nickname, ""), catalog.profile(next.token))
        assertEquals(entries.map { "Bearer ${it.token}" }, headers)
    }

    @Test
    fun changedPasswordKeepsTheReplacementSessionWhenTheSavedAccountsCannotBeRead() = runBlocking<Unit> {
        val directory = temporary.newFolder()
        val shelf = DesktopShelf(directory)
        val profile = UserProfile(42, "Viewer", "")
        val state = startWithCatalog(DesktopCatalog(fixtures.offlineCatalog().api) { true }, shelf, profile)
        val previous = state.sessionRevision
        val file = directory.resolve(desktopPlatform.accountProtection.vaultFileName)
        val damaged = byteArrayOf(21, 12, 4)
        file.writeBytes(damaged)

        assertFalse(state.passwordChanged(previous, "replacement-session"))
        assertEquals("replacement-session", state.token)
        assertEquals(profile.id, state.profile?.id)
        assertEquals(previous + 1, state.sessionRevision)
        assertFalse(state.rememberSession)
        assertEquals(desktopText(state.preferences.uiLanguage, R.string.viewer_password_changed_saved_login_failed), state.message)
        assertEquals(desktopText(state.preferences.uiLanguage, R.string.session_storage_open_failed), state.accountNotice)
        assertTrue(damaged.contentEquals(file.readBytes()))
        assertFalse(state.passwordChanged(previous, "stale-session"))
        assertEquals("replacement-session", state.token)
    }

    @Test
    fun cancelledNotificationOpenCanBeRetriedWithoutLosingTheUnreadCount() = runBlocking<Unit> {
        val api = offlineCommunityApi { request ->
            assertEquals("Bearer local-session", request.header("Authorization"))
            when (request.url.encodedPath) {
                "/profile" -> """{"id":42,"notifications":{"count":3}}"""
                "/profile/notifications" -> """[{"id":7,"viewed":true,"click_uri":"/users/id11"}]"""
                else -> error("A previously viewed notification needs no receipt")
            }
        }
        val inbox = DesktopNotificationInbox(api, "local-session", 42) {}
        inbox.load()
        val row = inbox.rows.single()
        assertEquals(3, inbox.unread)
        assertFailsWith<CancellationException> {
            inbox.read(row) { throw CancellationException("Navigation was closed") }
        }
        assertNull(inbox.error)
        assertFalse(inbox.busy)
        var target: NotificationLink? = null
        inbox.read(row) { target = it }
        assertEquals(NotificationLink.User(11), target)
        assertEquals(3, inbox.unread)
        assertEquals(row.id, inbox.lastOpened)
    }

    @Test
    fun cancelledVoiceRefreshReleasesTheLoadingFlagForTheSameTitle() = runBlocking<Unit> {
        var requests = 0
        val api = offlineCommunityApi { request ->
            assertEquals("/anime/7", request.url.encodedPath)
            assertEquals("Bearer viewer", request.header("Authorization"))
            if (++requests == 1) throw CancellationException("Left the title")
            """{"anime_id":7,"title":"Show","anime_status":{"title":"Онгоинг"},"videos":[
                {"video_id":5,"index":1,"data":{"player":"Sibnet","player_id":4,"dubbing":"Studio"}}]}"""
        }
        val subscriptions = DesktopVoiceSubscriptions(api, "viewer", 7)
        assertFailsWith<CancellationException> { subscriptions.refresh() }
        assertFalse(subscriptions.loadFailed)
        assertNull(subscriptions.rows)
        subscriptions.refresh()
        assertEquals(5L, assertNotNull(subscriptions.rows).single().id)
        assertFalse(subscriptions.loadFailed)
        assertEquals(2, requests)
    }

    @Test
    fun disabledHistoryAndCrossTitleEpisodeSelectionsLeaveTheJournalUntouched() = runBlocking<Unit> {
        val shelf = DesktopShelf(temporary.newFolder())
        val state = startWithCatalog(DesktopCatalog(fixtures.offlineCatalog().api) { true }, shelf)
        val (title, other) = state.items.take(2)
        val saved = DesktopProgress(title, 11, "1", "Studio", 50, 100, 1)
        val first = saved.asProgress()
        val second = first.copy(videoId = 12, episode = "2", positionMs = 100)
        val foreign = second.copy(animeId = other.id, videoId = 23)
        val targets = mapOf(second to listOf(12L))
        shelf.save(42, saved)
        val before = shelf.readHistory(42)
        shelf.setHistoryMode(42, SiteHistoryMode.Disabled)
        assertNull(shelf.setEpisodesWatched(42, title, listOf(first), targets, true))
        assertNull(shelf.setEpisodesWatched(0, title, listOf(first), targets, true))
        shelf.setHistoryMode(42, SiteHistoryMode.Receive)
        assertNull(shelf.setEpisodesWatched(42, other, listOf(first), targets, false))
        val mixed = targets + (foreign to listOf(23L))
        assertNull(shelf.setEpisodesWatched(42, title, listOf(first), mixed, true))
        assertEquals(before, shelf.readHistory(42))
        assertTrue(shelf.readHistory(0).rows.isEmpty())
        assertTrue(shelf.pending(0).isEmpty())
        val edit = assertNotNull(shelf.setEpisodesWatched(42, title, listOf(first), targets, true))
        assertEquals(setOf(11L, 12L), edit.history.map { it.videoId }.toSet())
        val after = shelf.pending(42)
        assertTrue(after.containsAll(before.pending))
        assertEquals(12L, (after - before.pending.toSet()).single().progress?.videoId)
    }

    @Test
    fun editingALinkedCollectionRefreshesItsOwnerListAndRetainsTheOriginalBackPath() {
        val language = ContentLanguage.English
        val profile = DesktopAccountNavigation()
        val mine = ClientAccountPage.Collections(42)
        profile.show(mine)
        assertEquals(desktopText(language, R.string.collections_mine), mine.mainTitle(42, language))
        assertEquals(desktopText(language, R.string.user_public_collections), mine.mainTitle(null, language))
        mine.collections.open(5)
        val selected = assertNotNull(mine.collections.selected)
        val summary = AnimeCollectionSummary(5, "Collection", "", "", "", 2, 0, null, null, 0, ownerId = 42)
        val viewed = ViewedCollection(summary, viewerId = 42)
        selected.update(viewed)
        assertEquals(desktopText(language, R.string.collection_pages_title), mine.mainTitle(42, language))

        val feed = PersonalFeedSession()
        val page = ClientAccountPage.LinkedCollection(5, feed)
        val overlay = DesktopAccountNavigation(source = profile)
        overlay.show(ClientAccountPage.Alerts)
        overlay.show(page)
        page.selected.update(viewed)
        assertEquals(2, feed.counts[5L])
        overlay.collectionChanged(8)
        assertSame(viewed, selected.current)
        assertSame(viewed, page.selected.current)
        assertEquals(2, feed.counts[5L])
        val revision = mine.collections.revision
        overlay.collectionChanged(5)
        assertNull(selected.current)
        assertNull(page.selected.current)
        assertNull(feed.counts[5L])
        assertEquals(revision + 1, mine.collections.revision)
        overlay.backFromPage()
        assertSame(ClientAccountPage.Alerts, overlay.current)
        assertSame(mine, profile.mainPage)
        profile.backFromPage()
        assertNull(mine.collections.selected)
        assertEquals(5L, mine.collections.lastOpened)
        assertEquals(desktopText(language, R.string.collections_mine), mine.mainTitle(42, language))
    }

    @Test
    fun guestCanInspectAnAuthorAndReturnWhenTheDiscussionHasNoOuterProfileNavigator() =
        runBlocking<Unit>(Dispatchers.Swing) {
            val api = fixtures.offlineCatalog().api
            var dismissed = false
            val scene = ImageComposeScene(960, 720, Density(1f), coroutineContext = coroutineContext) {
                CompositionLocalProvider(LocalDesktopPoster provides fixtures.artwork::load) {
                    YummyDroidTheme {
                        AnimeDiscussion(api, 3, token = null, viewerId = null, onUser = null, onDismiss = { dismissed = true })
                    }
                }
            }
            try {
                with(RenderSession(scene, 960, 720)) {
                    awaitLabel("Мика", clickable = true)
                    scene.click(scene.action("Мика"))
                    val about = "Люблю старую анимацию и истории о космосе."
                    awaitLabel(about)
                    scene.assertAbsent("Написать", "Добавить в друзья")
                    press(Key.Escape)
                    awaitDismissal(about)
                    awaitLabel("Ответы · 1", clickable = true)
                    assertFalse(dismissed)
                }
            } finally {
                scene.close()
            }
        }

    @Test
    fun aMissingSelectedRecordingCannotSilentlyStartTheNextSavedEpisode() {
        val first = VideoVariant(
            id = 11, animeId = 7, player = "Player", playerId = 12, dubbing = "Voice",
            episode = "1", index = 1, url = "", durationSeconds = null, views = 0,
        )
        fun save(video: VideoVariant): Recording {
            val file = temporary.root.resolve(desktopMp4FileName(video, PreferredQuality.Auto))
            file.writeText("saved")
            val ticket = DesktopDownloadTicket(video, "Title", 1, complete = true)
            return Recording(file, file.length(), file.lastModified(), ticket)
        }
        val selected = save(first)
        val next = save(first.copy(id = 12, episode = "2", index = 2))
        assertTrue(selected.file.delete())
        val queue = desktopRecordingQueue(selected, listOf(selected, next), explicitFile = false)
        assertEquals(selected, queue.recordings[queue.startIndex])
        assertTrue(first in queue.unavailable)
        assertFailsWith<IOException> { DesktopPlaybackSession(queue, 0) }
        val path = object : File(next.file.path) {
            var denied = false
            override fun toPath(): Path {
                if (denied) throw SecurityException("Access revoked")
                return super.toPath()
            }
        }
        val scanned = next.copy(file = path)
        path.denied = true
        assertNull(scanned.checkedRecordingPath())
        path.denied = false
        assertEquals(next.file.absolutePath, scanned.checkedRecordingPath())
    }
}
