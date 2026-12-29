package me.yummydroid.app

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.media.tv.TvContract.Channels
import android.media.tv.TvContract.PreviewPrograms as Programs
import android.os.Looper
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AppSettingsStorage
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
class TvChannelTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val storage by lazy { PlaybackProgressStorage(app) }
    private val tv by lazy { FakeChannel(app.packageName) }
    private val first = watchHistoryProgress(10, 5, "1", updatedAtMs = 10)
    private val second = watchHistoryProgress(20, 6, "3", updatedAtMs = 20).copy(posterUrl = "https://private.invalid")

    @Before
    fun setup() {
        ContinueWidgetHistory.history.value = null
    }

    private fun save(entry: PlaybackProgress) {
        storage.save(entry)
        ContinueWidgetHistory.saved(null, entry)
    }

    private fun setupChannel() = runBlocking {
        val settings = AppSettingsStorage(app)
        settings.save(settings.read().copy(tvChannelEnabled = true))
        prepareTvChannelAccess(app, tv)
    }

    private fun refresh(
        enabled: Boolean = true,
        offline: Boolean = false,
        watched: Long? = null,
        current: () -> Boolean = { true },
    ) = runBlocking {
        val marks = if (watched != null) mapOf(watched to UserAnimeMark(UserAnimeListMark.Watched)) else emptyMap()
        ContinueWidgetProvider.refresh(
            app, storage, HistoryAnimeCacheStorage(app),
            WidgetRequest(
                ContentContext(language = ContentLanguage.English, offline = offline),
                marks, if (offline) emptyList() else null, ContinueWidgetHistory.history.value,
                storage.readHistoryRevision(), 0L, watchNextEnabled = false, tvChannelEnabled = enabled,
            ),
            channel = tv, isCurrent = current,
        )
    }

    @Test
    @Config(sdk = [24, 25])
    fun nougatTvSkipsChannelSetupAndSyncEvenWithRestoredSettings() {
        assertTrue(app.isTelevisionDevice())
        assertFalse(app.supportsTvHomePrograms())
        assertNull(setupChannel())
        app.getSharedPreferences("continue_tv_channel", Context.MODE_PRIVATE).edit().putBoolean("managed", true).apply()
        save(first)
        refresh()
        refresh(enabled = false)
        assertEquals(0, tv.queries)
    }

    @Test
    fun creationRequiresExplicitActionAndPublicationRequiresLauncherApproval() {
        save(first)
        assertNull(runBlocking { prepareTvChannelAccess(app, tv) })
        refresh(enabled = false)
        refresh()
        assertEquals(0, tv.queries)
        val chooser = requireNotNull(setupChannel())
        assertEquals(TvContract.ACTION_REQUEST_CHANNEL_BROWSABLE, chooser.action)
        assertEquals(7L, chooser.getLongExtra(TvContract.EXTRA_CHANNEL_ID, -1))
        assertEquals(1, tv.logos)
        refresh()
        assertTrue(tv.cards.isEmpty())
        tv.visible = true
        refresh()
        assertEquals(1, tv.cards.size)
        tv.visible = false
        refresh()
        assertTrue(tv.cards.isEmpty())
        tv.present = false
        refresh()
        refresh()
        assertEquals(1, tv.created)
    }

    @Test
    fun multipleVerifiedTitlesUseLocalArtAndExplicitLinksWithoutWatchNextOrWidget() {
        setupChannel()
        tv.visible = true
        save(first)
        save(second)
        save(watchHistoryProgress(30, 7, positionMs = 2_000, durationMs = 2_000, updatedAtMs = 30))
        refresh()
        val cards = tv.cards.values.sortedByDescending { it.getAsInteger(Programs.COLUMN_WEIGHT) }
        assertEquals(listOf(second.animeTitle, first.animeTitle), cards.map { it.getAsString(Programs.COLUMN_TITLE) })
        assertEquals(2, tv.art.size)
        assertFalse(cards.toString().contains("private.invalid"))
        val intent = Intent.parseUri(cards.first().getAsString(Programs.COLUMN_INTENT_URI), Intent.URI_INTENT_SCHEME)
        assertEquals(AnimeOpenTarget(second.animeId), intent.toMainActivityRequest().animeTarget)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        refresh(watched = first.animeId)
        assertEquals(second.animeTitle, tv.cards.values.single().getAsString(Programs.COLUMN_TITLE))
        refresh(offline = true)
        assertTrue(tv.cards.isEmpty())
        assertTrue(tv.art.isEmpty())
        refresh()
        assertEquals(2, tv.cards.size)
        runBlocking { ContinueWidgetProvider.clear(app, channel = tv).join() }
        assertFalse(tv.present)
        assertTrue(tv.cards.isEmpty())
        assertTrue(tv.art.isEmpty())
    }

    @Test
    fun hiddenAndRemovedPreviewsStayDismissedUntilAnotherEpisode() {
        setupChannel()
        tv.visible = true
        save(first)
        save(second)
        refresh()
        tv.hidden += tv.cards.keys.first()
        tv.cards.remove(tv.cards.keys.last())
        refresh()
        assertTrue(tv.cards.isEmpty())
        ContinueWidgetHistory.history.value = null
        refresh()
        assertTrue(tv.cards.isEmpty())
        save(second.copy(episode = "4", updatedAtMs = 50))
        refresh()
        assertEquals("4", tv.cards.values.single().getAsString(Programs.COLUMN_EPISODE_DISPLAY_NUMBER))
    }

    @Test
    fun staleWorkAndForeignHistoryCannotPublishAndCleanupCanRetry() {
        setupChannel()
        tv.visible = true
        storage.replaceAll(listOf(first))
        ContinueWidgetHistory.synced(65L, listOf(first))
        refresh()
        assertTrue(tv.cards.isEmpty())
        save(second)
        refresh(current = { false })
        assertTrue(tv.cards.isEmpty())
        refresh()
        assertEquals(1, tv.cards.size)
        tv.denied = true
        refresh(enabled = false)
        assertTrue(tv.art.isEmpty())
        tv.denied = false
        refresh(enabled = false)
        assertFalse(tv.present)
        assertEquals(1, tv.deleted)
    }

    @Test
    fun lostCreationReplyStillAllowsOptOutCleanup() {
        tv.lostReply = true
        assertNull(setupChannel())
        assertTrue(tv.present)
        refresh(enabled = false)
        assertFalse(tv.present)
    }

    private class FakeChannel(private val pkg: String) : TvChannelGateway {
        var queries = 0
        var created = 0
        var deleted = 0
        var logos = 0
        var present = false
        var visible = false
        var denied = false
        var lostReply = false
        var next = 11L
        var art = emptySet<String>()
        val cards = linkedMapOf<Long, ContentValues>()
        val hidden = mutableSetOf<Long>()

        override fun channels(): List<TvChannelRow> {
            assertFalse(Looper.getMainLooper().thread === Thread.currentThread())
            queries++
            if (denied) throw SecurityException()
            return listOfNotNull(
                TvChannelRow(1L, "other.app", TV_CHANNEL_ID, Channels.TYPE_PREVIEW, true, ""),
                TvChannelRow(2L, pkg, "other.channel", Channels.TYPE_PREVIEW, true, ""),
                if (present) TvChannelRow(7L, pkg, TV_CHANNEL_ID, Channels.TYPE_PREVIEW, visible, "") else null,
            )
        }

        override fun createChannel(values: ContentValues): Long {
            assertFalse(present)
            assertFalse(values.containsKey(Channels.COLUMN_BROWSABLE))
            assertEquals(Channels.TYPE_PREVIEW, values.getAsString(Channels.COLUMN_TYPE))
            assertEquals(TV_CHANNEL_ID, values.getAsString(Channels.COLUMN_INTERNAL_PROVIDER_ID))
            present = true
            created++
            if (lostReply) throw SecurityException()
            return 7L
        }

        override fun updateChannel(id: Long, values: ContentValues) = assertEquals(7L, id)
        override fun writeLogo(id: Long): Boolean {
            assertEquals(7L, id)
            logos++
            return true
        }

        override fun deleteChannel(id: Long): Boolean {
            assertEquals(7L, id)
            deleted++
            present = false
            cards.clear()
            return true
        }

        override fun programs(channelId: Long): List<TvPreviewRow> {
            assertEquals(7L, channelId)
            return cards.map { (id, values) ->
                TvPreviewRow(
                    id, 7L, pkg, values.getAsString(Programs.COLUMN_INTERNAL_PROVIDER_ID),
                    values.getAsString(Programs.COLUMN_CONTENT_ID), id !in hidden,
                )
            } + listOf(
                TvPreviewRow(1L, 7L, "other.app", "$TV_CHANNEL_ID/42", "other", true),
                TvPreviewRow(2L, 7L, pkg, "another.slot", "other", true),
            )
        }

        override fun putProgram(id: Long?, values: ContentValues): Boolean {
            assertTrue(visible)
            assertEquals(7L, values.getAsLong(Programs.COLUMN_CHANNEL_ID).toLong())
            assertFalse(values.containsKey(Programs.COLUMN_BROWSABLE))
            cards[id ?: next++] = values
            return true
        }

        override fun deleteProgram(id: Long): Boolean {
            assertTrue(id in cards)
            return cards.remove(id) != null
        }

        override fun poster(entry: PlaybackProgress, language: ContentLanguage) = "content://local/${entry.animeId}"
        override fun retainPosters(uris: Set<String>) {
            art = uris
        }
    }
}
