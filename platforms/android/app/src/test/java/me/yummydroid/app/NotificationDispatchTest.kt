package me.yummydroid.app

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.os.Looper
import androidx.core.content.edit
import androidx.work.Configuration
import androidx.work.Data
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.ui.ViewerSessionRestoreTest.SessionApplication
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = SessionApplication::class, sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class NotificationDispatchTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val scheduler = SubscriptionNotificationScheduler
    private val viewer = 42L
    private val episode = siteNotification(91)
    private val comment = siteNotification(92).copy(type = "comment")

    @Before
    fun restoreCachedViewerWithoutCredentials() {
        shadowOf(checkNotNull(app.getSystemService(ConnectivityManager::class.java))).clearAllNetworks()
        app.getSharedPreferences("yummydroid_auth", Context.MODE_PRIVATE).edit {
            putLong("profile_id", viewer)
            putString("profile_nickname", "Reader")
            putInt("profile_notifications", 2)
        }
        assertNull(AuthStorage(app).readToken())
    }

    @Test
    fun dismissingThePostedSummaryOnlyHidesThoseItemsForTheOriginalViewer() {
        val inbox = listOf(episode, comment)
        SubscriptionNotificationBadge.updateFromInbox(app, inbox, total = 2)
        val delete = assertNotNull(manager.activeNotifications.single().notification.deleteIntent)
        val intent = shadowOf(delete).savedIntent
        val receiver = SubscriptionNotificationDismissReceiver()
        val store = SubscriptionNotificationStore(app)
        val ids = longArrayOf(episode.id, comment.id)
        receiver.onReceive(app, Intent(intent).setAction(Intent.ACTION_VIEW))
        receiver.onReceive(app, Intent(intent).apply { removeExtra(SubscriptionNotificationDismissReceiver.EXTRA_NOTIFICATION_IDS) })
        assertFalse(store.areUnreadShadeItemsDismissed(viewer, ids))

        receiver.onReceive(app, intent)
        assertTrue(store.areUnreadShadeItemsDismissed(viewer, ids))
        assertFalse(store.areUnreadShadeItemsDismissed(viewer + 1, ids))
        SubscriptionNotificationBadge.updateFromInbox(app, inbox, total = 2)
        assertTrue(manager.activeNotifications.isEmpty())
        SubscriptionNotificationBadge.updateFromInbox(app, inbox + siteNotification(93), total = 3)
        assertEquals(3, manager.activeNotifications.single().notification.number)
    }

    @Test
    fun mutingEpisodesRebuildsTheSummaryAndDisablingDeliveryClearsIt() {
        val store = SubscriptionNotificationStore(app)
        SubscriptionNotificationBadge.updateFromInbox(app, listOf(episode, comment), total = 2)
        EpisodeNotifications.post(app, listOf(episode), store)
        assertEquals(2, manager.activeNotifications.size)
        store.setDisabledCategories(setOf(ProfileNotificationCategory.Episodes))
        scheduler.refreshCategoriesAsync(app, viewer)
        await("only the unmuted comment remains") {
            manager.activeNotifications.singleOrNull()?.notification?.number == 1
        }
        assertEquals(SubscriptionNotificationChannels.BADGE_CHANNEL_ID, manager.activeNotifications.single().notification.channelId)
        AppSettingsStorage(app).save(AppSettings(notificationsEnabled = false))
        scheduler.refreshCategoriesAsync(app, viewer)
        await("summary cancelled") { manager.activeNotifications.isEmpty() }
        assertEquals(2, store.unreadShadeItems().size)
    }

    @Test
    fun repeatedEnablingKeepsOnePeriodicAndOneImmediateCheckUntilDisabled() {
        startWithEmptySchedule()
        scheduler.configure(app, enabled = true, runImmediately = false)
        val periodic = scheduledChecks().single()
        assertEquals(TimeUnit.MINUTES.toMillis(15), periodic.periodicityInfo?.repeatIntervalMillis)
        scheduler.configure(app, enabled = true)
        scheduler.runOnce(app)
        val pending = scheduledChecks()
        assertEquals(2, pending.size)
        assertEquals(periodic.id, pending.single { it.periodicityInfo != null }.id)
        assertTrue(pending.all { it.constraints.requiredNetworkType == NetworkType.CONNECTED })
        assertTrue(pending.all { it.state == WorkInfo.State.ENQUEUED })
        assertEquals(2, manager.activeNotifications.single().notification.number)
        val alarm = checkAlarms().single()
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.getType())
        assertTrue(alarm.isAllowWhileIdle)

        scheduler.configure(app, enabled = false)
        assertTrue(checkAlarms().isEmpty())
        assertTrue(manager.activeNotifications.isEmpty())
        assertTrue(scheduledChecks().all { it.state.isFinished })
    }

    @Test
    fun alarmDeliveryWithAnExpiredSessionCancelsTheNextCheckAndBadge() {
        startWithEmptySchedule()
        scheduler.scheduleNextAlarm(app)
        SubscriptionNotificationBadge.update(app, 2)
        val receiver = SubscriptionNotificationReceiver()
        receiver.onReceive(app, Intent(Intent.ACTION_VIEW))
        assertEquals(1, checkAlarms().size)
        val alarmIntent = shadowOf(assertNotNull(pendingCheck())).savedIntent
        assertEquals(SubscriptionNotificationReceiver::class.java.name, alarmIntent.component?.className)
        assertEquals(SubscriptionNotificationReceiver.ACTION_CHECK_SUBSCRIPTIONS, alarmIntent.action)
        receiver.onReceive(app, alarmIntent)
        await("expired session unscheduled") { checkAlarms().isEmpty() && manager.activeNotifications.isEmpty() }
        assertNull(pendingCheck())
        assertTrue(scheduledChecks().isEmpty())
    }

    @Test
    fun bootAfterSignOutCannotResurrectAnOldCheck() {
        startWithEmptySchedule()
        scheduler.configure(app, enabled = true, runImmediately = false)
        assertEquals(1, scheduledChecks().size)
        AuthStorage(app).clear()
        val receiver = SubscriptionNotificationRescheduleReceiver()
        receiver.onReceive(app, null)
        assertEquals(1, checkAlarms().size)
        receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        await("old alarm and badge removed") { checkAlarms().isEmpty() && manager.activeNotifications.isEmpty() }
        assertEquals(WorkInfo.State.CANCELLED, scheduledChecks().single().state)
    }

    @Test
    fun workerRetriesStorageIoButPropagatesCancellationAndSkipsMissingCredentials() = runBlocking {
        assertEquals(Result.retry(), notificationTestWorker(failingStorage(IOException("Storage unavailable"))).doWork())
        assertEquals(Result.failure(), notificationTestWorker(failingStorage(IllegalStateException("Invalid preferences"))).doWork())
        assertFailsWith<CancellationException> { notificationTestWorker(failingStorage(CancellationException("Stopped"))).doWork() }
        assertEquals(Result.success(), notificationTestWorker(app).doWork())
        val store = SubscriptionNotificationStore(app)
        assertTrue(store.shouldRunCheck(TimeUnit.MINUTES.toMillis(5)))
        assertFalse(store.isInitialized())
        assertTrue(manager.activeNotifications.isEmpty())
    }

    private fun failingStorage(failure: Exception) = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = throw failure
    }

    private fun startWithEmptySchedule() {
        // WorkManager retains cancelled rows across Robolectric application instances.
        val prune = WorkManager.getInstance(app).pruneWork().result
        await("completed checks pruned") { prune.isDone }
        prune.get()
        assertTrue(scheduledChecks().isEmpty())
    }

    private fun scheduledChecks(): List<WorkInfo> {
        val query = WorkManager.getInstance(app).getWorkInfosByTag(SubscriptionNotificationWorker::class.java.name)
        await("work query completed") { query.isDone }
        return query.get()
    }

    // Look up the existing alarm by its persisted broadcast identity, without creating a replacement.
    private fun pendingCheck(): PendingIntent? = PendingIntent.getBroadcast(
        app, 28043,
        Intent(app, SubscriptionNotificationReceiver::class.java)
            .setAction(SubscriptionNotificationReceiver.ACTION_CHECK_SUBSCRIPTIONS),
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun checkAlarms() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.filter {
        it.getType() == AlarmManager.RTC_WAKEUP && it.isAllowWhileIdle
    }

    private fun await(description: String, ready: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!ready() && System.nanoTime() < deadline) {
            main.idle()
            Thread.sleep(5)
        }
        assertTrue(ready(), description)
    }
}

internal fun notificationTestWorker(context: Context): SubscriptionNotificationWorker {
    val configuration = Configuration.Builder().setExecutor(Runnable::run).build()
    val params = WorkerParameters(
        UUID.randomUUID(), Data.EMPTY, emptyList(), WorkerParameters.RuntimeExtras(), 0, 0,
        configuration.executor, Dispatchers.Unconfined, WorkManagerTaskExecutor(configuration.executor),
        configuration.workerFactory, { _, _, _ -> error("Unexpected progress") },
        { _, _, _ -> error("Unexpected foreground work") },
    )
    return SubscriptionNotificationWorker(context, params)
}
