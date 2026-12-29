package me.yummydroid.app

import me.yummydroid.app.data.OfflineAccountAction
import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.SiteHistoryMode

class EpisodeProgressionTest {
    @Test
    fun manualCompletionUsesOnlyCurrentTitleAndVoiceMirrorsWithKnownDurations() {
        val first = video(1)
        val mirror = first.copy(id = 9, player = "Other")
        val other = first.copy(id = 8, dubbing = "Other")
        val second = video(2).copy(durationSeconds = null)
        val commands = ClientHistoryCommands(ContentContext(42), SiteHistoryMode.Receive)
        val title = details(2, 2).copy(durationSeconds = 930)
        val available = listOf(first, mirror, other, second)
        fun targets(request: List<VideoVariant>, nowMs: Long) =
            checkNotNull(commands.episodes(1, title, available, request, true, nowMs)).targets(emptyList())
        val changes = targets(listOf(second, first, mirror), 100)
        assertEquals(listOf(1L, 2L), changes.keys.map { it.videoId })
        assertEquals(listOf(listOf(1L, 9L), listOf(2L)), changes.values.toList())
        assertEquals(listOf(1_440_000L, 930_000L), changes.keys.map { it.positionMs })
        assertTrue(changes.keys.all { it.durationMs == it.positionMs })
        assertEquals(100L, changes.keys.last().updatedAtMs)
        assertTrue(targets(listOf(first, other), 200).isEmpty())
        assertTrue(targets(listOf(first.copy(animeId = 2)), 200).isEmpty())
        assertTrue(targets(listOf(first.copy(id = 99)), 200).isEmpty())
        assertTrue(commands.episodes(null, title, available, listOf(first), true) == null)
    }

    @Test
    fun onlyACompleteActiveAccountCanEditAndAStaleCommitCannotPublish() = runBlocking {
        val viewer = ContentContext(42, 3)
        val title = details(2, 2)
        val videos = listOf(video(1))
        fun command(context: ContentContext, mode: SiteHistoryMode) =
            ClientHistoryCommands(context, mode).episodes(title.id, title, videos, videos, true)
        assertEquals(null, command(ContentContext(), SiteHistoryMode.Receive))
        assertEquals(null, command(viewer, SiteHistoryMode.Disabled))
        val commands = ClientHistoryCommands(viewer, SiteHistoryMode.Receive)
        var current = viewer
        var persisted = 0
        val edit = checkNotNull(command(viewer, SiteHistoryMode.Receive))
        edit.apply(
            emptyList(), current = { commands.isCurrent(current, SiteHistoryMode.Receive) },
            persist = { targets, watched ->
                assertTrue(watched)
                assertEquals(1L, targets.keys.single().videoId)
                persisted++
                current = viewer.copy(sessionRevision = 4)
            },
            publish = { error("published to another session") },
            synchronize = { error("sent to another session") },
        )
        assertEquals(1, persisted)
    }

    @Test
    fun resetRespectsLocalAndDeferredDeliveryAndNeverPublishesFailedWrites() = runBlocking {
        suspend fun run(context: ContentContext, mode: SiteHistoryMode, store: Boolean = true): List<String> {
            val steps = mutableListOf<String>()
            ClientHistoryCommands(context, mode).reset(
                1L, listOf(video(1)), emptyList(), current = { true }, storedIds = { listOf(1L, 2L) },
                persist = { ids, queue ->
                    assertEquals(listOf(1L, 2L), ids)
                    steps.add(if (queue) "journal" else "local")
                    store
                },
                publish = { steps.add("publish") },
                synchronize = { steps.add("sync") },
            )
            return steps
        }
        val account = ContentContext(42)
        val local = listOf("local", "publish")
        assertEquals(local, run(ContentContext(), SiteHistoryMode.Receive))
        assertEquals(local, run(account, SiteHistoryMode.Disabled))
        assertEquals(listOf("journal", "publish"), run(account.copy(offline = true), SiteHistoryMode.Receive))
        assertEquals(listOf("journal", "publish", "sync"), run(account, SiteHistoryMode.Receive))
        assertEquals(listOf("journal"), run(account, SiteHistoryMode.Receive, store = false))
    }

    @Test
    fun resetUsesStoredIdsWithoutVisibleRowsAndStopsOnSessionChange() = runBlocking {
        val context = ContentContext(42, 3)
        val mode = SiteHistoryMode.Receive
        val commands = ClientHistoryCommands(context, mode)
        var current = context
        val persisted = mutableListOf<List<Long>>()
        var sends = 0
        var publications = 0
        suspend fun reset(id: Long, switchViewer: Boolean = false) {
            commands.reset(
                id, emptyList(), emptyList(), current = { commands.isCurrent(current, mode) },
                storedIds = {
                    assertEquals(1L, id)
                    if (switchViewer) current = ContentContext(43, 4)
                    listOf(0L, 11L, 11L, -5L, 12L)
                },
                persist = { ids, queue ->
                    assertTrue(queue)
                    persisted.add(ids)
                },
                publish = { publications++ },
                synchronize = { sends++ },
            )
        }
        reset(-1)
        reset(1)
        reset(1, switchViewer = true)
        assertEquals(listOf(listOf(11L, 12L)), persisted)
        assertEquals(1, publications)
        assertEquals(1, sends)
    }

    @Test
    fun finalEpisodeUsesActualVideosBeforeDeclaredCount() {
        val details = details(episodeAired = 12, episodeCount = 40)
        val videos = (1..12).map { episode ->
            video(episode = episode)
        }

        assertFalse(videos.first { it.episode == "11" }.isFinalEpisodeFor(details, videos))
        assertTrue(videos.first { it.episode == "12" }.isFinalEpisodeFor(details, videos))
    }

    @Test
    fun automaticMarksRequireAnOnlineViewerWithoutAQueuedListChoice() {
        val settings = AppSettings(autoMarkWatchingOnPlayback = true, autoMarkWatchedOnCompletedFinalEpisode = true)
        val title = details(1, 1).copy(status = "released")
        val episode = video(1)
        for (completed in listOf(false, true)) {
            val idle = AccountEditState(loading = false)
            fun mark(authenticated: Boolean = true, online: Boolean = true, edits: AccountEditState = idle) =
                automaticPlaybackMark(settings, episode, title, listOf(episode), completed, authenticated, online, edits)
            assertNotNull(mark())
            assertNull(mark(authenticated = false))
            assertNull(mark(online = false))
            assertNull(mark(edits = AccountEditState(loading = true)))
            assertNull(mark(edits = idle.copy(syncing = true)))
            val manual = OfflineAccountAction.ListMark(episode.animeId, UserAnimeListMark.Planned)
            assertNull(mark(edits = idle.copy(pending = listOf(manual))))
            assertNotNull(mark(edits = idle.copy(pending = listOf(manual.copy(animeId = episode.animeId + 1)))))
        }
    }

    @Test
    fun startNeedsOnlyTheWatchingOptionAndNeverDowngradesWatched() {
        fun start(settings: AppSettings) = automaticPlaybackMark(
            settings, video(1), null, emptyList(),
            completed = false, authenticated = true, online = true, edits = AccountEditState(loading = false),
        )
        assertNull(start(AppSettings()))
        assertNull(start(AppSettings(autoMarkWatchedOnCompletedFinalEpisode = true)))
        val intent = assertNotNull(start(AppSettings(autoMarkWatchingOnPlayback = true)))
        val watched = UserAnimeMark(UserAnimeListMark.Watched, isFavorite = true)
        assertFalse(intent.changes(watched))
        assertEquals(watched.copy(list = UserAnimeListMark.Watching), intent.applyTo(watched.copy(list = null)))
    }

    @Test
    fun completionRequiresTheWatchedOptionAndAReleasedFinalEpisodeOfThisTitle() {
        val title = details(2, 2).copy(status = "released")
        val episodes = listOf(video(1), video(2))
        fun end(
            settings: AppSettings = AppSettings(autoMarkWatchedOnCompletedFinalEpisode = true),
            details: AnimeDetails? = title,
            video: VideoVariant = episodes.last(),
            videos: List<VideoVariant> = episodes,
        ) = automaticPlaybackMark(
            settings, video, details, videos,
            completed = true, authenticated = true, online = true, edits = AccountEditState(loading = false),
        )
        assertEquals(UserAnimeListMark.Watched, end()?.value)
        assertNull(end(AppSettings()))
        assertNull(end(AppSettings(autoMarkWatchingOnPlayback = true)))
        assertNull(end(details = null))
        assertNull(end(details = title.copy(id = 9)))
        assertNull(end(details = title.copy(status = "ongoing")))
        assertNull(end(video = episodes.first()))
        assertNull(end(videos = emptyList()))
    }

    private fun details(
        episodeAired: Int,
        episodeCount: Int,
    ): AnimeDetails {
        return AnimeDetails(
            id = 1,
            title = "Anime",
            otherTitles = emptyList(),
            description = "",
            posterUrl = "",
            backdropUrl = null,
            year = null,
            rating = null,
            views = 0,
            status = "",
            type = "",
            minAge = "",
            genreTags = emptyList(),
            genres = emptyList(),
            episodeSummary = "",
            episodeAired = episodeAired,
            episodeCount = episodeCount,
            nextEpisodeText = "",
            durationSeconds = 0,
            ratingDetails = RatingDetails(),
            studios = emptyList(),
            creators = emptyList(),
            original = "",
            commentsCount = 0,
            listsCount = 0,
            translations = emptyList(),
            relatedAnime = emptyList(),
            screenshots = emptyList(),
            blockedIn = emptyList(),
        )
    }

    private fun video(episode: Int): VideoVariant {
        return VideoVariant(
            id = episode.toLong(),
            animeId = 1,
            player = "CVH",
            dubbing = "AniLibria",
            episode = episode.toString(),
            url = "",
            index = episode,
            durationSeconds = 1_440,
            views = 0,
        )
    }
}
