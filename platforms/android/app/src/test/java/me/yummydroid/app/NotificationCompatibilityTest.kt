package me.yummydroid.app

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppSettingsStorage
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 25, 28], application = Application::class)
class NotificationCompatibilityTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test
    fun disablingEpisodeAlertsPreservesTheUnreadSummary() {
        app.getSharedPreferences("yummydroid_auth", Context.MODE_PRIVATE).edit {
            putLong("profile_id", 1L)
            putString("profile_nickname", "Reader")
        }
        val manager = app.getSystemService(NotificationManager::class.java)
        val episode = siteNotification(42)
        SubscriptionNotificationBadge.updateFromInbox(app, listOf(episode, siteNotification(43)), total = 91)
        val badge = manager.activeNotifications.single()
        assertEquals(91, badge.notification.number)
        assertNotNull(badge.notification.deleteIntent)

        EpisodeNotifications.post(app, listOf(episode), SubscriptionNotificationStore(app))
        val alert = manager.activeNotifications.single { it.id != badge.id }.notification
        assertEquals(episode.text, alert.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            assertEquals(SubscriptionNotificationChannels.BADGE_CHANNEL_ID, badge.notification.channelId)
            assertEquals(SubscriptionNotificationChannels.EPISODE_CHANNEL_ID, alert.channelId)
            assertEquals(Notification.BADGE_ICON_SMALL, alert.badgeIconType)
        } else {
            // API 24–25 has no channels. Sound is stored only in the legacy notification flags.
            @Suppress("DEPRECATION")
            val defaults = alert.defaults
            assertTrue(defaults and NotificationCompat.DEFAULT_SOUND != 0)
        }

        EpisodeNotifications.clear(app)
        assertEquals(badge.id, manager.activeNotifications.single().id)
    }

    @Test
    fun downloadCommandAndForegroundProgressWorkWithOrWithoutChannels() {
        val target = DownloadTaskIdentity(
            1, 2, "CVH|Voice", preferredQualityName = "P720", episodeKey = "3", voiceKey = "voice",
            playerId = 4, sourceKey = "cvh",
        )
        DownloadServiceStarter.enqueueVideo(app, target, queue = DownloadCenter.controller)
        val intent = assertNotNull(shadowOf(app).nextStartedService)
        val commandId = assertNotNull(intent.getStringExtra(DOWNLOAD_EXTRA_COMMAND_ID))
        try {
            assertEquals(DownloadService::class.java.name, intent.component?.className)
            assertEquals(target, intent.downloadTarget())
            intent.removeExtra(DOWNLOAD_EXTRA_VIDEO_ID)
            assertNull(intent.downloadTarget())
            val service = Robolectric.buildService(DownloadService::class.java).get()
            val controller = DownloadNotificationController(service, AppSettingsStorage(app))
            controller.createChannel()
            controller.start()
            val notification = assertNotNull(shadowOf(service).lastForegroundNotification)
            assertEquals(Notification.CATEGORY_PROGRESS, notification.category)
            assertNotNull(notification.contentIntent)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = app.getSystemService(NotificationManager::class.java)
                val channelId = assertNotNull(notification.channelId)
                val channel = assertNotNull(manager.getNotificationChannel(channelId))
                assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
            }
        } finally {
            DownloadService.commands.discard(commandId)
        }
    }
}
