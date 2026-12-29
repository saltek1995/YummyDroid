package me.yummydroid.app

import android.app.Application
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.widget.TextView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.InterfaceScale
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.UiLanguagePreference
import me.yummydroid.app.data.uiLanguage
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "ru-rRU")
class SystemLanguageTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test
    @Config(qualifiers = "uk-rUA")
    fun followingTheSystemIgnoresTheActivityOverrideAndKeepsTheContentLanguage() {
        val activity = app.withAppUiConfiguration(InterfaceScale.Default, ContentLanguage.Russian)
        assertEquals("ru", activity.resources.configuration.locales[0]?.language)
        val storage = AppSettingsStorage(activity)
        storage.save(
            AppSettings(contentLanguage = ContentLanguage.English, uiLanguagePreference = UiLanguagePreference.FollowSystem),
        )
        val restored = storage.read()
        assertEquals(ContentLanguage.Ukrainian, restored.uiLanguage)
        assertEquals(ContentLanguage.English, restored.contentLanguage)
        assertTrue(restored.requiresActivityRecreation(restored, attachedUiLanguage = ContentLanguage.Russian))
        assertFalse(restored.requiresActivityRecreation(restored, attachedUiLanguage = ContentLanguage.Ukrainian))
    }

    @Test
    fun notificationChannelsUseTheStoredInterfaceLanguageInsteadOfTheDeviceOrCatalogLocale() {
        AppSettingsStorage(app).save(
            AppSettings(contentLanguage = ContentLanguage.Ukrainian, uiLanguagePreference = UiLanguagePreference.English),
        )
        SubscriptionNotificationChannels.create(app)
        val manager = app.getSystemService(NotificationManager::class.java)
        val channel = requireNotNull(manager.getNotificationChannel(SubscriptionNotificationChannels.EPISODE_CHANNEL_ID))
        assertEquals("New episodes", channel.name.toString())
    }

    @Test
    fun launcherBroadcastAndLiveRefreshRespectTheInterfaceLanguageIndependently() = runBlocking {
        val widgets = shadowOf(AppWidgetManager.getInstance(app))
        widgets.bindAppWidgetId(1, ComponentName(app, ContinueWidgetProvider::class.java))
        fun header() = widgets.getViewFor(1).findViewById<TextView>(R.id.continue_widget_header).text.toString()
        val storage = PlaybackProgressStorage(app)
        val summaries = HistoryAnimeCacheStorage(app)
        AppSettingsStorage(app).save(
            AppSettings(contentLanguage = ContentLanguage.Ukrainian, uiLanguagePreference = UiLanguagePreference.English),
        )
        ContinueWidgetProvider.refresh(app, storage, summaries)
        assertEquals("Continue watching", header())
        val request = WidgetRequest(
            ContentContext(language = ContentLanguage.English),
            emptyMap(), null, null, storage.readHistoryRevision(), 0L,
            uiLanguage = ContentLanguage.Ukrainian,
        )
        ContinueWidgetProvider.refresh(app, storage, summaries, request)
        assertEquals("Продовжити перегляд", header())
    }
}
