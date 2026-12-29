package me.yummydroid.app.ui

import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlaybackSelection
import me.yummydroid.app.data.UiLanguagePreference
import java.util.prefs.AbstractPreferences
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PlayerSpeed
import me.yummydroid.app.data.DOWNLOAD_PARALLELISM_RANGE
import me.yummydroid.app.data.PreferredQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopPreferencesTest {
    private val store = MemoryPreferences()

    @Test
    fun playerSpeedSurvivesReopeningWithoutOverwritingOtherSettings() {
        val preferences = DesktopPreferences(store)
        val before = preferences.current.copy(showContinue = false, seekSeconds = 15)
        preferences.save(before)
        preferences.changePlayerSpeed(PlayerSpeed.X125)
        assertEquals(before.copy(playerSpeed = PlayerSpeed.X125), DesktopPreferences(store).player.client)
    }

    @Test
    fun manualSourceSurvivesReopeningOnlyForTheChoosingViewerAndTitle() {
        val choice = PlaybackSelection(7, "group", "voice", "player", 123L)
        DesktopPreferences(store).playbackSelections.save(42L, choice)
        val restored = DesktopPreferences(store).playbackSelections
        assertEquals(choice, restored.read(42L, 7L))
        assertEquals(null, restored.read(42L, 8L))
        assertEquals(null, restored.read(43L, 7L))
        assertEquals(null, restored.read(null, 7L))
    }

    @Test
    fun languagesAreRestoredIndependentlyAndCanFollowContentAgain() {
        val preferences = DesktopPreferences(store)
        preferences.save(preferences.current.copy(
            contentLanguage = ContentLanguage.Ukrainian, uiLanguagePreference = UiLanguagePreference.English,
        ))
        val restored = DesktopPreferences(store)
        assertEquals(ContentLanguage.Ukrainian, restored.current.contentLanguage)
        assertEquals(ContentLanguage.English, restored.uiLanguage)
        restored.save(restored.current.copy(uiLanguagePreference = UiLanguagePreference.FollowContent))
        assertEquals(ContentLanguage.Ukrainian, DesktopPreferences(store).uiLanguage)
    }

    private val home = listOf(
        BrowseSection.Catalog, BrowseSection.History, BrowseSection.Schedule, BrowseSection.Downloads,
    )
    private val details = listOf(
        DetailsFocusBlock.Screenshots, DetailsFocusBlock.RelatedAnime,
        DetailsFocusBlock.Recommendations, DetailsFocusBlock.Comments,
    )

    @Test
    fun newInstallUsesClientDefaultsWithoutWritingToDisk() {
        DesktopPreferences().apply {
            save(current.copy(showContinue = false))
            sections = home.reversed()
        }
        for (settings in listOf(DesktopPreferences(), DesktopPreferences(store))) {
            assertEquals(home, settings.sections)
            assertEquals(details, settings.detailsSections)
            assertTrue(settings.current.showContinue)
            assertTrue(settings.current.showBackdrop)
            assertEquals(PreferredQuality.Auto, settings.downloadQuality)
            assertEquals(AppSettings().downloadParallelism, settings.downloadConcurrency)
            assertEquals(DesktopPlayerOptions(client = AppSettings()), settings.player)
        }
        assertTrue(store.keys().isEmpty())
    }

    @Test
    fun changesSurviveReopeningAndDoNotOverwriteAppearance() {
        store.put("theme", "Midnight")
        store.put("size", "Compact")
        DesktopPreferences(store).apply {
            sections = home.reversed()
            detailsSections = details.reversed()
            save(current.copy(showContinue = false, showBackdrop = false))
            downloadQuality = PreferredQuality.P720
            downloadConcurrency = 4
            changeFullscreen(true)
            save(current.copy(
                seekSeconds = 15, playerSpeed = PlayerSpeed.entries.first { it.value == 1.25f },
                autoplayNextEpisode = true, skipOpeningsAndEndings = false, skipCountdownSeconds = 12,
                nextEpisodeDelaySeconds = 5, showSkipTimelineMarkers = false,
                subtitleAppearance = current.subtitleAppearance.copy(sizePercent = 150),
            ))
        }
        val restored = DesktopPreferences(store)
        assertEquals(home.reversed(), restored.sections)
        assertEquals(details.reversed(), restored.detailsSections)
        assertFalse(restored.current.showContinue)
        assertFalse(restored.current.showBackdrop)
        assertEquals(PreferredQuality.P720, restored.downloadQuality)
        assertEquals(4, restored.downloadConcurrency)
        assertEquals(15, restored.current.seekSeconds)
        assertTrue(restored.player.fullscreen)
        with(restored.player.client) {
            assertEquals(1.25f, playerSpeed.value)
            assertTrue(autoplayNextEpisode)
            assertFalse(skipOpeningsAndEndings)
            assertEquals(12, skipCountdownSeconds)
            assertEquals(5, nextEpisodeDelaySeconds)
            assertFalse(showSkipTimelineMarkers)
            assertEquals(PreferredQuality.P720, defaultQuality)
            assertEquals(150, subtitleAppearance.sizePercent)
        }
        assertEquals("Midnight", store.get("theme", null))
        assertEquals("Compact", store.get("size", null))
        restored.sections = DesktopPreferences.defaultSections
        restored.detailsSections = defaultDetailsSectionOrder
        assertEquals(home, DesktopPreferences(store).sections)
        assertEquals(details, DesktopPreferences(store).detailsSections)
    }

    @Test
    fun legacyDetailsLayoutSurvivesTheSharedSectionNames() {
        store.put("detailsSections", "Comments,Similar,Related,Screenshots")
        val settings = DesktopPreferences(store)
        assertEquals(details.reversed(), settings.detailsSections)
        settings.detailsSections = details
        assertEquals("Comments,Similar,Related,Screenshots", store.get("detailsSections", null))
        assertEquals(details, DesktopPreferences(store).detailsSections)
    }

    @Test
    fun missingUnknownDuplicateAndExtraSectionsDoNotHideDestinations() {
        for (invalid in listOf(
            "History,Downloads,Schedule",
            "History,Downloads,Schedule,Obsolete",
            "History,Downloads,Schedule,History",
            "History,Downloads,Schedule,Catalog,Obsolete",
        )) {
            store.put("sections", invalid)
            assertEquals(home, DesktopPreferences(store).sections)
        }
        store.put("detailsSections", "Related,Screenshots,Similar,Similar")
        assertEquals(details, DesktopPreferences(store).detailsSections)
        val settings = DesktopPreferences(store)
        val mutable = home.reversed().toMutableList()
        settings.sections = mutable
        mutable.clear()
        assertEquals(home.reversed(), settings.sections)
        settings.sections = mutable
        settings.detailsSections = details + details.first()
        assertEquals(home, settings.sections)
        assertEquals(details, settings.detailsSections)
        assertEquals(home, DesktopPreferences(store).sections)
    }

    @Test
    fun everyParallelDownloadChoiceSurvivesReopening() {
        assertEquals(DOWNLOAD_PARALLELISM_RANGE.toList(), DesktopPreferences.concurrencyChoices)
        val settings = DesktopPreferences(store)
        for (limit in DesktopPreferences.concurrencyChoices) {
            settings.downloadConcurrency = limit
            assertEquals(limit, DesktopPreferences(store).downloadConcurrency)
        }
    }

    @Test
    fun legacyVisibilityMigratesIndependentlyAlongsideSharedSettings() {
        store.putBoolean("showContinue", false)
        store.putBoolean("showBackdrop", false)
        val legacy = DesktopPreferences(store)
        assertFalse(legacy.current.showContinue)
        assertFalse(legacy.current.showBackdrop)
        assertEquals(2, store.keys().size)

        store.put("client.skip_countdown_seconds", "i6")
        val mixed = DesktopPreferences(store)
        assertEquals(6, mixed.current.skipCountdownSeconds)
        assertFalse(mixed.current.showContinue)
        assertFalse(mixed.current.showBackdrop)
        mixed.save(mixed.current.copy(showContinue = true))
        store.putBoolean("showBackdrop", true)
        val restored = DesktopPreferences(store)
        assertTrue(restored.current.showContinue)
        assertFalse(restored.current.showBackdrop)
        assertEquals(mixed.current, restored.current)

        store.remove("client.show_continue")
        val partial = DesktopPreferences(store)
        assertFalse(partial.current.showContinue)
        assertFalse(partial.current.showBackdrop)
    }

    @Test
    fun legacySeekStepIsReadUntilTheFirstSharedSave() {
        store.putInt("seekSeconds", 15)
        assertEquals(15, DesktopPreferences(store).current.seekSeconds)
        store.put("client.skip_countdown_seconds", "i6")
        val settings = DesktopPreferences(store)
        assertEquals(6, settings.current.skipCountdownSeconds)
        assertEquals(15, settings.current.seekSeconds)
        settings.save(settings.current.copy(seekSeconds = 30))
        assertEquals(30, DesktopPreferences(store).current.seekSeconds)
    }

    @Test
    fun malformedOptionsFallBackIndependentlyAndInvalidAssignmentsAreNormalized() {
        store.put("downloadQuality", "unknown")
        store.putInt("downloadConcurrency", 100)
        store.put("showContinue", "unknown")
        store.put("speed", "NaN")
        store.putInt("seekSeconds", -1)
        store.putDouble("subtitleScale", 42.0)
        store.putBoolean("fullscreen", true)
        val settings = DesktopPreferences(store)
        assertEquals(PreferredQuality.Auto, settings.downloadQuality)
        assertEquals(2, settings.downloadConcurrency)
        assertTrue(settings.current.showContinue)
        assertEquals(10, settings.current.seekSeconds)
        assertTrue(settings.player.fullscreen)
        assertEquals(PlayerSpeed.Normal, settings.player.client.playerSpeed)
        assertEquals(100, settings.player.client.subtitleAppearance.sizePercent)
        settings.save(settings.current.copy(seekSeconds = 15))
        settings.changeFullscreen(false)
        settings.downloadConcurrency = 0
        assertEquals(15, settings.current.seekSeconds)
        assertFalse(settings.player.fullscreen)
        assertEquals(settings.player, DesktopPreferences(store).player)
        assertEquals(DOWNLOAD_PARALLELISM_RANGE.first, DesktopPreferences(store).downloadConcurrency)
    }

    @Test
    fun legacySpeedAndAppearanceMigrateOnTheFirstEdit() {
        store.putDouble("speed", 0.5)
        store.put("theme", "Midnight")
        store.put("size", "Compact")
        val settings = DesktopPreferences(store)
        assertEquals(PlayerSpeed.X05, settings.current.playerSpeed)
        assertEquals(3, store.keys().size)
        settings.downloadQuality = PreferredQuality.P720
        val restored = DesktopPreferences(store)
        assertEquals("Midnight", restored.current.appearance.name)
        assertEquals("Compact", restored.current.posterCardSize.name)
        assertEquals(settings.current, restored.current)
        assertEquals(0.5, restored.player.client.playerSpeed.value.toDouble(), 0.0)
    }

    @Test
    fun sectionOrdersFollowTheViewerAcrossRestarts() {
        val preferences = DesktopPreferences(store)
        preferences.bindViewer(3L)
        preferences.sections = home.reversed()
        preferences.bindViewer(4L)
        assertEquals(home, preferences.sections)
        preferences.detailsSections = details.reversed()
        val restored = DesktopPreferences(store)
        assertEquals(home, restored.sections)
        assertEquals(details, restored.detailsSections)
        restored.bindViewer(3L)
        assertEquals(home.reversed(), restored.sections)
        assertEquals(details, restored.detailsSections)
        restored.bindViewer(4L)
        assertEquals(home, restored.sections)
        assertEquals(details.reversed(), restored.detailsSections)
    }

    private class MemoryPreferences : AbstractPreferences(null, "") {
        private val values = mutableMapOf<String, String>()

        override fun getSpi(key: String) = values[key]
        override fun putSpi(key: String, value: String) { values[key] = value }
        override fun removeSpi(key: String) { values.remove(key) }
        override fun keysSpi() = values.keys.toTypedArray()
        override fun childrenNamesSpi() = emptyArray<String>()
        override fun childSpi(name: String): AbstractPreferences = error("Unexpected child $name")
        override fun removeNodeSpi() = values.clear()
        override fun syncSpi() = Unit
        override fun flushSpi() = Unit
    }
}
