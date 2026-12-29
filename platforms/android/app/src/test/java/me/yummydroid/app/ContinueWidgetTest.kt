package me.yummydroid.app

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.WatchedPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ContinueWidgetTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val widgets get() = shadowOf(AppWidgetManager.getInstance(app))
    private val view get() = widgets.getViewFor(1)
    private val title get() = view.findViewById<TextView>(R.id.continue_widget_anime).text.toString()
    private val storage by lazy { PlaybackProgressStorage(app) }
    private val episode = watchHistoryProgress(27, 8, "4", 60_000, 240_000, 75)

    @Before
    fun bind() {
        ContinueWidgetHistory.history.value = null
        widgets.bindAppWidgetId(1, ComponentName(app, ContinueWidgetProvider::class.java))
    }

    private fun refresh(
        offline: Boolean = false,
        marks: Map<Long, UserAnimeMark> = emptyMap(),
        policy: WatchedPolicy = WatchedPolicy.Percent(),
    ) = runBlocking {
        ContinueWidgetProvider.refresh(
            app, storage, HistoryAnimeCacheStorage(app),
            WidgetRequest(
                ContentContext(language = ContentLanguage.English, offline = offline),
                marks, if (offline) emptyList() else null, ContinueWidgetHistory.history.value,
                storage.readHistoryRevision(), 0L,
                watchedPolicy = policy,
            ),
        )
    }

    @Test
    fun changingTimeLimitHidesAndRestoresTheSameFinale() {
        val finale = episode.copy(positionMs = 210_000)
        HistoryAnimeCacheStorage(app).save(watchHistoryAnime(27).copy(status = "released", episodeCount = 4))
        storage.save(finale)
        ContinueWidgetHistory.saved(null, finale)
        refresh()
        assertEquals(finale.animeTitle, title)
        refresh(policy = WatchedPolicy.RemainingTime(shortSeconds = 30))
        assertEquals("YummyDroid", title)
        refresh(policy = WatchedPolicy.RemainingTime(shortSeconds = 25))
        assertEquals(finale.animeTitle, title)
        assertEquals(finale, storage.read(finale.animeId))
    }

    @Test
    fun shortcutOpensOnlyAnimeDetailsAndIsReplacedWhenCleared() {
        val tap = app.continueWidgetTap(episode.animeId)
        val intent = shadowOf(tap).savedIntent
        assertTrue(tap.isImmutable)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(AnimeOpenTarget(27L), intent.toMainActivityRequest().animeTarget)
        assertNull(intent.toMainActivityRequest().video)
        runBlocking { ContinueWidgetProvider.clear(app).join() }
        assertNull(shadowOf(tap).savedIntent.toMainActivityRequest().animeTarget)
    }

    @Test
    fun guestCannotSeeSharedCacheOrAnotherProfilesHistory() {
        storage.replaceAll(listOf(episode))
        ContinueWidgetHistory.synced(8L, listOf(episode))
        refresh()
        assertEquals("YummyDroid", title)
        assertNull(ContinueWidgetHistory.history.value)
        refresh()
        assertEquals("YummyDroid", title)
    }

    @Test
    fun launcherUpdateCannotRestoreWatchedTitleFromProcessMemory() {
        val older = watchHistoryProgress(17, 7, updatedAtMs = 55)
        storage.save(older)
        ContinueWidgetHistory.saved(null, older)
        storage.save(episode)
        ContinueWidgetHistory.saved(null, episode)
        refresh()
        assertEquals(episode.animeTitle, title)
        refresh(marks = mapOf(episode.animeId to UserAnimeMark(UserAnimeListMark.Watched)))
        assertEquals(older.animeTitle, title)
        // The launcher supplies no UI marks. The in-memory snapshot still contains both episodes.
        runBlocking { ContinueWidgetProvider.refresh(app, storage, HistoryAnimeCacheStorage(app)) }
        // Simulate process recreation and an online refresh before marks have loaded.
        ContinueWidgetHistory.history.value = null
        refresh()
        assertEquals(older.animeTitle, title)
    }

    @Test
    fun restoredProgressSurvivesOfflineFilteringButNotHistoryReset() {
        storage.save(episode)
        ContinueWidgetHistory.saved(null, episode)
        refresh()
        assertEquals(episode.animeTitle, title)
        assertEquals("Episode 4 · 01:00", view.findViewById<TextView>(R.id.continue_widget_position).text.toString())
        assertEquals(25, view.findViewById<ProgressBar>(R.id.continue_widget_progress).progress)
        ContinueWidgetHistory.history.value = null
        refresh(offline = true)
        assertEquals("YummyDroid", title)
        refresh()
        assertEquals(episode.animeTitle, title)
        storage.clearAnime(episode.animeId)
        refresh()
        assertEquals("YummyDroid", title)
        assertEquals(View.GONE, view.findViewById<ProgressBar>(R.id.continue_widget_progress).visibility)
    }
}
