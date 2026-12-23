package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class AppSettingsStorageRoundTripTest {
    private val previousDefaults = listOf(
        "ru.yummyani.me", "old.yummyani.me", "yummyani.me", "yummy-ani.me", "old.yummy-ani.me",
        "yummyani.meme", "site.yummyani.me", "en.yummyani.me", "uk.yummyani.me", "yummy-anime.ru",
    ).map { "https://$it/" }

    @Test
    fun obsoleteBuiltInPlayerMirrorsAreMigratedWithoutDroppingCustomDomains() {
        val preferences = InMemoryAppSettingsPreferences().apply {
            values["site_domains"] = KNOWN_YUMMY_SITE_DOMAINS.joinToString("\n")
        }
        val storage = AppSettingsStorage(preferences)
        assertEquals(DEFAULT_YUMMY_SITE_DOMAINS, storage.read().siteDomains)
        assertFalse("https://old.yummyani.me/" in storage.read().siteDomains)
        storage.save(storage.read().copy(siteDomains = KNOWN_YUMMY_SITE_DOMAINS))
        assertEquals(KNOWN_YUMMY_SITE_DOMAINS, storage.read().siteDomains)
    }

    @Test
    fun previouslySavedDefaultsFollowCurrentMirrorsUntilExplicitlyEdited() {
        val preferences = InMemoryAppSettingsPreferences().apply {
            values["site_domains"] = previousDefaults.joinToString("\n")
        }
        val storage = AppSettingsStorage(preferences)
        val current = storage.read()
        assertEquals(DEFAULT_YUMMY_SITE_DOMAINS, current.siteDomains)
        assertEquals("https://ru.yummy-ani.me/", current.siteDomains[1])
        storage.save(current.copy(notificationsEnabled = false))
        assertFalse("site_domains" in preferences.values)
        assertFalse("custom_site_domains" in preferences.values)
        assertEquals(current.siteDomains, storage.read().siteDomains)

        storage.save(current.copy(siteDomains = previousDefaults))
        assertEquals(previousDefaults, storage.read().siteDomains)
        storage.save(current)
        assertFalse("custom_site_domains" in preferences.values)
        assertEquals(current, storage.read())
    }

    @Test
    fun customMirrorOrderAndRemovalsSurviveUpgrade() {
        val custom = listOf("https://my-site.test/") + previousDefaults.drop(1)
        val preferences = InMemoryAppSettingsPreferences().apply {
            values["site_domains"] = custom.joinToString("\n")
        }
        val storage = AppSettingsStorage(preferences)
        assertEquals(custom, storage.read().siteDomains)
        storage.save(storage.read())
        assertEquals(custom, storage.read().siteDomains)
    }

    @Test
    fun savedReverseOrderIsDiscardedWithoutChangingOtherFilters() {
        for (sort in catalogSortOptions) {
            val saved = BrowseFilters(sort = sort, sortForward = !sort.forward,
                statuses = setOf("released"), genres = setOf("42"))
            val preferences = InMemoryAppSettingsPreferences().apply {
                values["browse_filter_version"] = 1
                values["browse_filters"] = saved.encodeAppJson()
            }
            val restored = AppSettingsStorage(preferences).read().savedBrowseFilters
            assertEquals(saved.copy(sortForward = null), restored)
            assertEquals(sort.forward.toString(), restored.toApiParams().toMap()["sort_forward"])
        }
    }

    @Test
    fun legacyDefaultAndMislabelledFiltersMigrateOnce() {
        val preferences = InMemoryAppSettingsPreferences()
        val storage = AppSettingsStorage(preferences)
        preferences.values["browse_filters"] = BrowseFilters(sort = AnimeSort.Rating).encodeAppJson()
        assertEquals(AnimeSort.Top, storage.read().savedBrowseFilters.sort)

        preferences.values["browse_filters"] = BrowseFilters(sort = AnimeSort.Year,
            ageRatings = setOf("2"), genres = setOf("action")).encodeAppJson()
        val migrated = storage.read()
        assertEquals(AnimeSort.Id, migrated.savedBrowseFilters.sort)
        assertEquals(setOf("3"), migrated.savedBrowseFilters.ageRatings)
        assertEquals(setOf("action"), migrated.savedBrowseFilters.genres)
        storage.save(migrated)
        assertEquals(migrated, storage.read())

        // Keep rating/age choices; obsolete direction overrides are discarded.
        val selected = migrated.copy(savedBrowseFilters = BrowseFilters(sort = AnimeSort.Rating,
            sortForward = true, ageRatings = setOf("1")))
        storage.save(selected)
        assertEquals(selected.normalized(), storage.read())
    }

    @Test
    fun legacyExplicitSortIsPreservedAndUnsupportedAgeDoesNotBecomeAnotherRating() {
        val preferences = InMemoryAppSettingsPreferences().apply {
            values["browse_filters"] = BrowseFilters(sort = AnimeSort.Views, ageRatings = setOf("5")).encodeAppJson()
        }
        val filters = AppSettingsStorage(preferences).read().savedBrowseFilters
        assertEquals(AnimeSort.Views, filters.sort)
        assertEquals(emptySet(), filters.ageRatings)
        preferences.values["browse_filters"] = BrowseFilters(sort = AnimeSort.Title).encodeAppJson()
        assertEquals(AnimeSort.Title.forward, AppSettingsStorage(preferences).read().savedBrowseFilters.effectiveSortForward)
    }

    @Test
    fun settingsRoundTripUsesNormalizedValues() {
        val preferences = InMemoryAppSettingsPreferences().apply {
            values["app_theme"] = "LegacyTheme"
        }
        val storage = AppSettingsStorage(preferences)
        val settings = AppSettings(
            defaultQuality = PreferredQuality.P1080,
            decoderMode = PlayerDecoderMode.Hardware,
            playerBufferPreset = PlayerBufferPreset.Large,
            playerSpeed = PlayerSpeed.X15,
            matchDisplayModeToVideo = true,
            skipOpeningsAndEndings = false,
            autoplayNextEpisode = false,
            autoMarkWatchingOnPlayback = true,
            autoMarkWatchedOnCompletedFinalEpisode = true,
            notificationsEnabled = false,
            autoCheckUpdates = false,
            downloadParallelism = 99,
            downloadSpeedLimitMegabytesPerSecond = Int.MAX_VALUE,
            allowMeteredDownloads = true,
            posterCardSize = PosterCardSize.Large,
            interfaceScale = InterfaceScale(126),
            contentLanguage = ContentLanguage.English,
            siteDomains = listOf("https://example.com/", "example.com"),
            savedBrowseFilters = BrowseFilters(
                sort = AnimeSort.Year,
                fromYear = 2020,
                genres = setOf("Action"),
                offlineOnly = true,
            ),
        )

        storage.save(settings)

        assertEquals(settings.normalized(), storage.read())
        assertFalse("app_theme" in preferences.values)
    }
}
