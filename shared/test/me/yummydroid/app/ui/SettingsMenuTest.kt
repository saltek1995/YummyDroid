package me.yummydroid.app.ui

import androidx.compose.runtime.mutableStateOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlayerSpeed
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SiteHistoryMode

class SettingsMenuTest {
    private fun client(phone: Boolean) = ClientSettings(AppSettings(), viewer = null, phone = phone) {}
    private val toggle = SettingsToggle(false) {}
    private val storage = SettingsMenu.Storage(
        autoExport = {}, discussions = { error("Menu composition not requested") },
        resumeVisibility = { error("Menu composition not requested") },
    )

    @Test
    fun applyingOrderAndVisibilityTogetherPersistsBothInOneUpdate() {
        for (phone in listOf(true, false)) {
            val writes = mutableListOf<AppSettings>()
            fun bind(settings: AppSettings) = ClientSettings(settings, viewer = 42L, phone = phone) { writes += it }
            val initial = AppSettings()
            assertEquals(true, initial.showResumeBanner(searching = false))
            assertEquals(false, initial.showResumeBanner(searching = true))
            val home = bind(initial).home.order.reversed()
            bind(initial).home.change(home, false)
            val afterHome = writes.single()
            assertEquals(home, bind(afterHome).home.order)
            assertEquals(false, afterHome.showResumeBanner(searching = false))
            val details = bind(afterHome).details.order.reversed()
            bind(afterHome).details.change(details, false)
            assertEquals(2, writes.size)
            val saved = bind(writes.last())
            assertEquals(home, saved.home.order)
            assertEquals(details, saved.details.order)
            assertEquals(false, saved.home.visibility)
            assertEquals(false, saved.details.visibility)
        }
    }

    @Test
    fun completionAndDiscussionsAreSeparateSectionsAtAnyWidth() {
        fun menu(phone: Boolean) = SettingsMenu(
            client = client(phone),
            playback = SettingsMenu.Playback(),
            storage = storage,
            statuses = SettingsMenu.Statuses(watching = toggle, watched = toggle),
            notifications = toggle,
            application = SettingsMenu.Application(about = { _, _ -> }, domains = SettingsEditor({ "1" }) { _, _ -> }),
        )
        assertEquals(
            listOf(
                SettingsSection.Interface, SettingsSection.Player, SettingsSection.EpisodeCompletion,
                SettingsSection.Storage, SettingsSection.Discussions, SettingsSection.Statuses,
                SettingsSection.Notifications, SettingsSection.Network,
            ),
            menu(phone = true).sections(),
        )
        assertEquals(menu(phone = true).sections(), menu(phone = false).sections())
    }

    @Test
    fun localHistoryStaysAvailableToGuestsAndSiteSyncRequiresAnAccount() = runBlocking {
        for (signedIn in listOf(false, true)) {
            var sync = 0
            var clear = 0
            val history = SettingsMenu.History(
                signedIn, SiteHistoryMode.Disabled, { assertEquals(SiteHistoryMode.Receive, it); sync++ }, { clear++ },
            )
            for (phone in listOf(false, true)) {
                val menu = SettingsMenu(
                    client = client(phone),
                    playback = SettingsMenu.Playback(),
                    history = history,
                    storage = storage,
                    application = SettingsMenu.Application(about = { _, _ -> }),
                )
                assertEquals(
                    buildList {
                        add(R.string.ui_settings_interface_and_catalog)
                        add(R.string.ui_settings_player)
                        add(R.string.settings_episode_completion)
                        add(R.string.ui_settings_downloads_and_storage)
                        add(R.string.saved_threads_title)
                        add(R.string.ui_browse_history)
                        add(R.string.settings_application)
                    },
                    menu.sections().map { it.title },
                )
            }
            history.site?.changeReceive?.invoke(true)
            history.onClear()
            assertEquals(if (signedIn) 1 else 0, sync)
            assertEquals(1, clear)
        }
    }

    @Test
    fun qualityAndOptionalLabelsAreSavedWithoutChangingOtherPlaybackOptions() {
        for (phone in listOf(false, true)) {
            val original = AppSettings(autoplayNextEpisode = false, skipCountdownSeconds = 12)
            var saved: AppSettings? = null
            val client = ClientSettings(original, viewer = null, phone = phone) { saved = it }
            assertEquals(false, client.episodeKinds.value)
            client.episodeKinds.change(true)
            assertEquals(original.copy(showEpisodeKinds = true), saved)
            client.quality.change(PreferredQuality.P720)
            assertEquals(original.copy(defaultQuality = PreferredQuality.P720), saved)
        }
    }

    @Test
    fun sharedPlayerControlsSaveOnlyTheirOwnField() {
        val initial = AppSettings(downloadParallelism = 2, playerSpeed = PlayerSpeed.X075, autoplayNextEpisode = false)
        var saved: AppSettings? = null
        val client = ClientSettings(initial, viewer = 42L, phone = true) { saved = it }
        assertEquals(PlayerSpeed.entries, client.speed.choices)
        assertEquals(initial.playerSpeed, client.speed.value)
        assertEquals("1,25×", client.speedLabel(PlayerSpeed.X125))
        val english = ClientSettings(initial, viewer = null, phone = false, language = ContentLanguage.English) {}
        assertEquals("1.25×", english.speedLabel(PlayerSpeed.X125))
        client.speed.change(PlayerSpeed.X125)
        assertEquals(initial.copy(playerSpeed = PlayerSpeed.X125), saved)
        client.subtitleSize(1.0, listOf(1.0, 1.25)).change(1.25)
        assertEquals(initial.copy(subtitleAppearance = initial.subtitleAppearance.copy(sizePercent = 125)), saved)
        assertNull(client.statuses().watchNext)
        assertNull(client.statuses().channel)
        assertNotNull(client.statuses {}.channel)
    }

    @Test
    fun backClosesTheSectionPickerOrOneLevelOfTheUpdateFlow() {
        val navigation = SettingsNavigationState(mutableStateOf(true))
        navigation.dismiss()
        assertEquals(false, navigation.choosingSection)
        assertNull(navigation.child)
        navigation.open(SettingsChildDialog.About)
        navigation.open(SettingsChildDialog.Update)
        navigation.dismiss()
        assertEquals(SettingsChildDialog.About, navigation.child)
        navigation.dismiss()
        assertNull(navigation.child)
    }

    @Test
    fun channelSetupRequiresBothDeviceSupportAndAnEnabledChannel() {
        fun statuses(channel: SettingsToggle?) = SettingsMenu.Statuses(
            watching = toggle, watched = toggle, channel = channel, channelSetup = {},
        )
        assertNull(statuses(null).channelSetup)
        assertNull(statuses(toggle).channelSetup)
        assertNotNull(statuses(SettingsToggle(true) {}).channelSetup)
    }
}
