package me.yummydroid.app

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract.WatchNextPrograms as Programs
import android.os.Looper
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "television")
class WatchNextTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val storage by lazy { PlaybackProgressStorage(app) }
    private val gateway by lazy { FakeTv(app.packageName) }
    private val episode = watchHistoryProgress(27, 8, "4", 60_000, 240_000, 75)
        .copy(posterUrl = "https://private.invalid/poster")

    @Before
    fun setup() {
        ContinueWidgetHistory.history.value = null
    }

    private fun save(entry: PlaybackProgress) {
        storage.save(entry)
        ContinueWidgetHistory.saved(null, entry)
    }

    private fun refresh(enabled: Boolean = true, offline: Boolean = false, watched: Boolean = false) = runBlocking {
        val marks = if (watched) mapOf(episode.animeId to UserAnimeMark(UserAnimeListMark.Watched)) else emptyMap()
        ContinueWidgetProvider.refresh(
            app, storage, HistoryAnimeCacheStorage(app),
            WidgetRequest(
                ContentContext(language = ContentLanguage.English, offline = offline),
                marks, if (offline) emptyList() else null, ContinueWidgetHistory.history.value,
                storage.readHistoryRevision(), 0L, enabled,
            ),
            gateway,
        )
    }

    @Test
    fun noWidgetNeededAndOnlyOurProgramIsUpdatedOrRemoved() {
        save(episode)
        refresh(enabled = false)
        assertEquals(0, gateway.queries)
        refresh()
        val first = requireNotNull(gateway.values)
        assertEquals(Programs.WATCH_NEXT_TYPE_CONTINUE, first.getAsInteger(Programs.COLUMN_WATCH_NEXT_TYPE))
        assertEquals(episode.animeTitle, first.getAsString(Programs.COLUMN_TITLE))
        assertEquals("4", first.getAsString(Programs.COLUMN_EPISODE_DISPLAY_NUMBER))
        assertTrue(first.getAsString(Programs.COLUMN_POSTER_ART_URI).startsWith("android.resource://"))
        assertFalse(first.toString().contains("private.invalid"))
        val intent = Intent.parseUri(first.getAsString(Programs.COLUMN_INTENT_URI), Intent.URI_INTENT_SCHEME)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(AnimeOpenTarget(27L), intent.toMainActivityRequest().animeTarget)
        save(episode.copy(positionMs = 90_000, updatedAtMs = 85))
        refresh()
        assertEquals(1, gateway.inserts)
        assertEquals(90_000, gateway.values?.getAsInteger(Programs.COLUMN_LAST_PLAYBACK_POSITION_MILLIS))
        refresh(enabled = false)
        assertNull(gateway.values)
        assertEquals(listOf(1L), gateway.deleted)
    }

    @Test
    fun completionLogoutAndOfflineOrWatchedFiltersRemoveTheCard() {
        save(episode)
        refresh()
        refresh(offline = true)
        assertNull(gateway.values)
        refresh()
        refresh(watched = true)
        assertNull(gateway.values)
        refresh()
        save(episode.copy(positionMs = episode.durationMs, updatedAtMs = 90))
        refresh()
        assertNull(gateway.values)
        save(episode.copy(updatedAtMs = 95))
        refresh()
        runBlocking { ContinueWidgetProvider.clear(app, gateway).join() }
        assertNull(gateway.values)
        assertEquals(4, gateway.deleted.size)
        ContinueWidgetHistory.synced(42L, listOf(episode))
        refresh()
        assertNull(gateway.values)
    }

    @Test
    fun dismissalIsRespectedUntilAnotherEpisode() {
        save(episode)
        refresh()
        gateway.browsable = false
        refresh()
        save(episode.copy(updatedAtMs = 90))
        refresh()
        assertNull(gateway.values)
        assertEquals(1, gateway.inserts)
        save(episode.copy(episode = "5", updatedAtMs = 99))
        refresh()
        assertEquals(2, gateway.inserts)
        gateway.values = null
        refresh()
        assertNull(gateway.values)
        assertEquals(2, gateway.inserts)
    }

    @Test
    fun missingOrRestrictedProviderCannotCreateDuplicatesOrPreventCleanupRetry() {
        save(episode)
        gateway.missing = true
        refresh()
        assertNull(gateway.values)
        gateway.missing = false
        refresh()
        gateway.denied = true
        refresh(enabled = false)
        gateway.denied = false
        refresh(enabled = false)
        assertNull(gateway.values)
        assertEquals(1, gateway.inserts)
        assertEquals(listOf(1L), gateway.deleted)
    }

    @Test
    fun insertThatCommittedBeforeLosingItsReplyIsStillCleanedUp() {
        save(episode)
        gateway.loseInsertReply = true
        refresh()
        assertEquals(1, gateway.inserts)
        refresh(enabled = false)
        assertNull(gateway.values)
        assertEquals(listOf(1L), gateway.deleted)
    }

    @Test
    fun staleAuthenticatedRequestCannotClearTheActiveGuestsProgress() {
        save(episode)
        refresh()
        val active = ContinueWidgetHistory.history.value
        runBlocking {
            ContinueWidgetProvider.refresh(
                app, storage, HistoryAnimeCacheStorage(app),
                WidgetRequest(ContentContext(profileId = 42L), emptyMap(), null, WidgetHistory(42L, emptyList()), 0, 0),
                gateway,
            )
        }
        assertEquals(active, ContinueWidgetHistory.history.value)
        ContinueWidgetHistory.history.value = null
        refresh()
        assertEquals(episode.animeTitle, gateway.values?.getAsString(Programs.COLUMN_TITLE))
        assertTrue(gateway.deleted.isEmpty())
    }

    @Test
    @Config(sdk = [24, 25])
    fun nougatTvSkipsWatchNextPublicationAndPendingCleanup() {
        assertTrue(app.isTelevisionDevice())
        app.getSharedPreferences("watch_next", Context.MODE_PRIVATE).edit().putBoolean("pending_insert", true).apply()
        save(episode)
        refresh()
        refresh(enabled = false)
        assertEquals(0, gateway.queries)
    }

    @Test
    @Config(qualifiers = "normal")
    fun nonTvDeviceDoesNotQueryTvProvider() {
        assertFalse(app.isTelevisionDevice())
        save(episode)
        refresh()
        assertEquals(0, gateway.queries)
    }

    private class FakeTv(private val pkg: String) : WatchNextGateway {
        var values: ContentValues? = null
        var queries = 0
        var inserts = 0
        var browsable = true
        var denied = false
        var missing = false
        var loseInsertReply = false
        val deleted = mutableListOf<Long>()

        override fun rows(): List<WatchNextRow>? {
            assertFalse(Looper.getMainLooper().thread === Thread.currentThread())
            queries++
            if (denied) throw SecurityException()
            if (missing) return null
            return listOfNotNull(
                WatchNextRow(2L, "other.app", WATCH_NEXT_PROVIDER_ID, "another", true),
                WatchNextRow(3L, pkg, "other.slot", "something", true),
                values?.let {
                    WatchNextRow(1L, pkg, it.getAsString(Programs.COLUMN_INTERNAL_PROVIDER_ID),
                        it.getAsString(Programs.COLUMN_CONTENT_ID), browsable)
                },
            )
        }

        override fun insert(values: ContentValues): Boolean {
            assertNull(this.values)
            this.values = values
            browsable = true
            inserts++
            if (loseInsertReply) throw IllegalStateException("Provider reply lost")
            return true
        }

        override fun update(id: Long, values: ContentValues): Boolean {
            assertEquals(1L, id)
            this.values = values
            return true
        }

        override fun delete(id: Long): Boolean {
            assertEquals(1L, id)
            values = null
            deleted += id
            return true
        }
    }
}
