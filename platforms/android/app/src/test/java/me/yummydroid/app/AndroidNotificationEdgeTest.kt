package me.yummydroid.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Looper
import androidx.core.content.edit
import androidx.work.ListenableWorker.Result
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.ApiHttpException
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ProfileNotificationPage
import me.yummydroid.app.data.ProfileNotificationUpdate
import me.yummydroid.app.data.YummyAnimeApiRuntime
import me.yummydroid.app.ui.ViewerSessionRestoreTest.SessionApplication
import me.yummydroid.app.ui.profileNavigationApi
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(
    application = SessionApplication::class, sdk = [35],
    shadows = [AndroidNotificationEdgeTest.FixtureSession::class, AndroidNotificationEdgeTest.InboxApi::class],
)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidNotificationEdgeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val auth get() = AuthStorage(app)
    private val viewer = 42L
    private val store get() = SubscriptionNotificationStore(app, viewer)
    private val episode = siteNotification(91)
    private val episodes get() = manager.activeNotifications.filter {
        it.notification.channelId == SubscriptionNotificationChannels.EPISODE_CHANNEL_ID
    }
    private val summary get() = manager.activeNotifications.single {
        it.notification.channelId == SubscriptionNotificationChannels.BADGE_CHANNEL_ID
    }.notification

    @Before
    fun prepareOfflineSession() = runBlocking {
        shadowOf(checkNotNull(app.getSystemService(ConnectivityManager::class.java))).clearAllNetworks()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // Verify interception on a client that rejects all HTTP before signing in the worker.
        val probe = ProfileNotificationPage(emptyList())
        InboxApi.fetch = { probe }
        val api = profileNavigationApi { error("Offline inbox fixture was not installed") }
        assertSame(probe, api.getProfileNotificationPage("fixture-42", 0, PROFILE_NOTIFICATION_FETCH_LIMIT))
        InboxApi.fetch = null
        signIn(viewer, unread = 124)
    }

    @After
    fun releaseResponse() {
        InboxApi.fetch = null
    }

    @Test
    fun returningViewerGetsTheNewestEightEpisodesAndKeepsTheTotalAcrossAPartialPage() = runBlocking {
        store.markInitialized()
        val comments = (1L..70L).map { siteNotification(it).copy(type = "comment") }
        val releases = (101L..110L).map { siteNotification(it) }
        InboxApi.fetch = { ProfileNotificationPage((comments + releases).reversed()) }
        SubscriptionNotificationSync.check(app)

        assertEquals((103..110).toSet(), episodes.map { it.id }.toSet())
        assertEquals(124, summary.number)
        assertEquals(124, auth.readProfile()?.unreadNotifications)
        assertEquals(110L, store.unreadShadeItems().first().id)
        assertTrue(releases.takeLast(8).all(store::isSeen))
        assertTrue(shadowOf(assertNotNull(summary.contentIntent)).savedIntent.requestsProfileNotifications())

        InboxApi.fetch = { error("A second check inside the spacing interval must not fetch") }
        SubscriptionNotificationSync.check(app)
        assertFalse(store.shouldRunCheck(TimeUnit.MINUTES.toMillis(5)))
    }

    @Test
    fun firstSuccessfulPollSeedsTheInboxWithoutAnnouncingAnOldEpisode() = runBlocking {
        InboxApi.fetch = { ProfileNotificationPage(listOf(episode, siteNotification(92, viewed = true))) }
        SubscriptionNotificationSync.check(app)
        assertTrue(store.isSeen(episode))
        assertTrue(episodes.isEmpty())
        assertEquals(1, summary.number)
        assertEquals(1, auth.readProfile()?.unreadNotifications)
        assertEquals(listOf(episode.id), store.unreadShadeItems().map { it.id })
    }

    @Test
    fun deniedPermissionKeepsTheInboxAndDoesNotConsumeAnUndeliveredEpisode() = runBlocking {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        store.markInitialized()
        InboxApi.fetch = { ProfileNotificationPage(listOf(episode)) }
        SubscriptionNotificationSync.check(app)
        assertTrue(manager.activeNotifications.isEmpty())
        assertFalse(store.isSeen(episode))
        assertEquals(episode.id, store.unreadShadeItems().single().id)

        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        SubscriptionNotificationBadge.update(app, assertNotNull(auth.readProfile()).unreadNotifications)
        val restored = SubscriptionNotificationStore(app)
        EpisodeNotifications.post(app, restored.episodeAlerts(listOf(episode)), restored)
        assertEquals(1, summary.number)
        assertEquals(episode.id.toInt(), episodes.single().id)
        assertTrue(store.episodeAlerts(listOf(episode)).isEmpty())
    }

    @Test
    fun disablingDeliveryOrSwitchingViewersDuringTheRequestDropsTheLateResponse() = runBlocking {
        val settings = AppSettingsStorage(app)
        InboxApi.fetch = {
            settings.save(AppSettings(notificationsEnabled = false))
            ProfileNotificationPage(listOf(episode))
        }
        SubscriptionNotificationSync.check(app)
        assertEquals(124, auth.readProfile()?.unreadNotifications)
        assertFalse(store.isInitialized())
        assertTrue(store.shouldRunCheck(TimeUnit.MINUTES.toMillis(5)))

        settings.save(AppSettings(notificationsEnabled = true))
        InboxApi.fetch = {
            signIn(viewer + 1, unread = 17)
            ProfileNotificationPage(listOf(episode))
        }
        SubscriptionNotificationSync.check(app)
        assertEquals(viewer + 1, auth.readProfile()?.id)
        assertEquals(17, auth.readProfile()?.unreadNotifications)
        assertTrue(manager.activeNotifications.isEmpty())
        assertFalse(store.isSeen(episode))
        assertFalse(SubscriptionNotificationStore(app).isInitialized())
    }

    @Test
    fun forbiddenResourcePreservesTheLoginButRejectionClearsTheBadgeAndLauncher() = runBlocking {
        val widget = app.getSharedPreferences("continue_widget", Context.MODE_PRIVATE)
        widget.edit { putStringSet("entries", setOf("fixture")) }
        SubscriptionNotificationBadge.update(app, 124)
        InboxApi.fetch = { throw ApiHttpException(403, "Restricted") }
        assertEquals(Result.success(), notificationTestWorker(app).doWork())
        assertEquals(viewer, auth.readProfile()?.id)
        assertEquals(124, summary.number)
        assertTrue(widget.contains("entries"))

        val rejected = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000) { SubscriptionNotificationSync.sessionRejections.first() }
        }
        InboxApi.fetch = { throw ApiHttpException(401, "Session expired") }
        assertEquals(Result.success(), notificationTestWorker(app).doWork())
        assertEquals(viewer, rejected.await())
        assertNull(auth.readProfile())
        assertNull(auth.readToken())
        assertTrue(manager.activeNotifications.isEmpty())
        assertFalse(widget.contains("entries"))
    }

    @Test
    fun aConfirmedReadCancelsOnlyTheMatchingEpisodeForItsOwner() = runBlocking {
        val other = siteNotification(92)
        EpisodeNotifications.post(app, listOf(episode, other), store)
        val runtime = AndroidProfileNotificationRuntime(app)
        val afterRead = listOf(episode.copy(viewed = true), other)
        val update = ProfileNotificationUpdate.MarkRead(episode.id)
        runtime.synchronize(viewer + 1, afterRead, update, unread = 4)
        assertEquals(setOf(91, 92), episodes.map { it.id }.toSet())
        assertEquals(124, auth.readProfile()?.unreadNotifications)
        runtime.synchronize(viewer, afterRead, update, unread = 123)
        assertEquals(other.id.toInt(), episodes.single().id)
        assertEquals(other.id, store.unreadShadeItems().single().id)
        assertEquals(123, summary.number)
        assertEquals(123, auth.readProfile()?.unreadNotifications)
    }

    @Test
    fun cancelledInboxSaveDoesNotRemoveAnAlertOrCommitItsCounter() = runBlocking {
        val stopped = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = throw CancellationException("Viewer left")
        }
        EpisodeNotifications.post(app, listOf(episode), store)
        assertFailsWith<CancellationException> {
            AndroidProfileNotificationRuntime(stopped).synchronize(
                viewer, emptyList(), ProfileNotificationUpdate.Delete(setOf(episode.id)), unread = 0,
            )
        }
        assertEquals(episode.id.toInt(), episodes.single().id)
        assertEquals(124, auth.readProfile()?.unreadNotifications)
    }

    @Test
    fun storedSessionRestoresPeriodicWorkAndAlarmRearmsWithoutDuplicatingThePendingCheck() {
        val scheduler = SubscriptionNotificationScheduler
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        fun checks() = alarms.scheduledAlarms.filter { it.getType() == AlarmManager.RTC_WAKEUP && it.isAllowWhileIdle }
        try {
            scheduler.configureFromStoredStateAsync(app)
            await { checks().size == 1 }
            assertNotNull(activeWork().single().periodicityInfo)
            assertEquals(124, summary.number)
            scheduler.runOnceAsync(app)
            await { activeWork().size == 2 }
            val immediate = activeWork().single { it.periodicityInfo == null }
            // Consuming an alarm removes its registration before the system dispatches the broadcast.
            val alarm = PendingIntent.getBroadcast(
                app, 28043, Intent(app, SubscriptionNotificationReceiver::class.java)
                    .setAction(SubscriptionNotificationReceiver.ACTION_CHECK_SUBSCRIPTIONS),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )
            app.getSystemService(AlarmManager::class.java).cancel(assertNotNull(alarm))
            assertTrue(checks().isEmpty())
            scheduler.handleAlarm(app)
            assertEquals(1, checks().size)
            assertEquals(immediate.id, activeWork().single { it.periodicityInfo == null }.id)

            auth.clear()
            scheduler.configureFromStoredState(app)
            await { activeWork().isEmpty() }
            assertTrue(checks().isEmpty())
            assertTrue(manager.activeNotifications.isEmpty())
        } finally {
            scheduler.cancel(app)
        }
    }

    private fun signIn(id: Long, unread: Int) {
        app.getSharedPreferences("yummydroid_auth", Context.MODE_PRIVATE).edit {
            putLong("profile_id", id)
            putString("profile_nickname", "Reader $id")
            putInt("profile_notifications", unread)
            putString("fixture_session", "fixture-$id")
        }
    }

    // Keep profile ownership, session comparison and sign-out in the real AuthStorage.
    @Implements(value = AuthStorage::class, isInAndroidSdk = false)
    class FixtureSession {
        @Implementation fun readToken(): String? = RuntimeEnvironment.getApplication()
            .getSharedPreferences("yummydroid_auth", Context.MODE_PRIVATE).getString("fixture_session", null)
    }

    @Implements(value = YummyAnimeApiRuntime::class, isInAndroidSdk = false)
    class InboxApi {
        @Implementation
        suspend fun getProfileNotificationPage(token: String, offset: Int, limit: Int): ProfileNotificationPage {
            assertEquals("fixture-42", token)
            assertEquals(0, offset)
            assertEquals(PROFILE_NOTIFICATION_FETCH_LIMIT, limit)
            return checkNotNull(fetch) { "Unexpected notification request" }.invoke()
        }

        companion object {
            @Volatile var fetch: (() -> ProfileNotificationPage)? = null
        }
    }

    private fun activeWork(): List<WorkInfo> {
        val query = WorkManager.getInstance(app).getWorkInfosByTag(SubscriptionNotificationWorker::class.java.name)
        await { query.isDone }
        return query.get().filterNot { it.state.isFinished }
    }

    private fun await(ready: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!ready() && System.nanoTime() < deadline) {
            main.idle()
            Thread.sleep(5)
        }
        assertTrue(ready(), "Timed out waiting for the offline work schedule")
    }
}
