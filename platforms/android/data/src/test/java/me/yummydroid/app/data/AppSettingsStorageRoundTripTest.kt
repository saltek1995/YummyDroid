package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class AppSettingsStorageRoundTripTest {
    @Test
    fun legacyLanguageFollowsContentUntilTheUserChoosesAnInterfaceLanguage() {
        val preferences = InMemoryAppSettingsPreferences().apply {
            values["content_language"] = ContentLanguage.Ukrainian.name
        }
        val storage = AppSettingsStorage(preferences)
        val legacy = storage.read()
        assertEquals(UiLanguagePreference.FollowContent, legacy.uiLanguagePreference)
        assertEquals(ContentLanguage.Ukrainian, legacy.uiLanguage)

        storage.save(legacy.copy(uiLanguagePreference = UiLanguagePreference.English))
        val reopened = AppSettingsStorage(preferences)
        assertEquals(ContentLanguage.Ukrainian, reopened.read().contentLanguage)
        assertEquals(ContentLanguage.English, reopened.read().uiLanguage)
        reopened.save(reopened.read().copy(contentLanguage = ContentLanguage.Russian))
        assertEquals(ContentLanguage.English, storage.read().uiLanguage)

        storage.save(storage.read().copy(uiLanguagePreference = UiLanguagePreference.FollowContent))
        assertFalse("ui_language" in preferences.values)
        assertEquals(ContentLanguage.Russian, reopened.read().uiLanguage)
        preferences.values["ui_language"] = "unsupported"
        preferences.values["content_language"] = ContentLanguage.English.name
        assertEquals(UiLanguagePreference.FollowContent, reopened.read().uiLanguagePreference)
        assertEquals(ContentLanguage.English, reopened.read().uiLanguage)
    }

    @Test
    fun systemChoicePersistsAsAModeAndExistingExplicitLanguagesKeepTheirValues() {
        val preferences = InMemoryAppSettingsPreferences()
        val storage = AppSettingsStorage(preferences)
        for (language in ContentLanguage.entries) {
            preferences.values["ui_language"] = language.name
            assertEquals(language, storage.read().uiLanguage)
            storage.save(storage.read())
            assertEquals(language.name, preferences.values["ui_language"])
        }
        val system = storage.read().copy(
            contentLanguage = ContentLanguage.Ukrainian,
            uiLanguagePreference = UiLanguagePreference.FollowSystem,
        )
        storage.save(system)
        assertEquals("FollowSystem", preferences.values["ui_language"])
        assertEquals(system, AppSettingsStorage(preferences).read())
        storage.save(system.copy(uiLanguagePreference = UiLanguagePreference.FollowContent))
        assertEquals(ContentLanguage.Ukrainian, storage.read().uiLanguage)
        assertFalse("ui_language" in preferences.values)
    }

    @Test
    fun systemLanguageUsesTheFirstSupportedDeviceLanguageAndOtherwiseDefaultsToRussian() {
        assertEquals(ContentLanguage.English, systemUiLanguage(listOf("fr", "en", "uk")))
        assertEquals(ContentLanguage.Ukrainian, systemUiLanguage(listOf("uk", "ru", "en")))
        assertEquals(ContentLanguage.Russian, systemUiLanguage(listOf("de", "fr")))
        assertEquals(ContentLanguage.Russian, systemUiLanguage(emptyList()))
    }

    @Test
    fun tvHomeScreenRequiresAnExplicitOptInAndCanBeTurnedOff() {
        val preferences = InMemoryAppSettingsPreferences()
        val storage = AppSettingsStorage(preferences)
        assertFalse(storage.read().watchNextEnabled)
        assertFalse(storage.read().tvChannelEnabled)
        storage.save(storage.read().copy(watchNextEnabled = true))
        val reopened = AppSettingsStorage(preferences)
        assertEquals(true, reopened.read().watchNextEnabled)
        assertFalse(reopened.read().tvChannelEnabled)
        reopened.save(reopened.read().copy(watchNextEnabled = false, tvChannelEnabled = true))
        assertFalse(storage.read().watchNextEnabled)
        assertEquals(true, storage.read().tvChannelEnabled)
        storage.save(storage.read().copy(tvChannelEnabled = false))
        assertFalse(reopened.read().tvChannelEnabled)
    }

    @Test
    fun lightAndSystemAppearanceRemainDistinctAfterReopening() {
        val preferences = InMemoryAppSettingsPreferences()
        val storage = AppSettingsStorage(preferences)
        for (appearance in listOf(AppAppearance.Light, AppAppearance.System)) {
            storage.save(storage.read().copy(appearance = appearance))
            assertEquals(appearance.name, preferences.values["app_appearance"])
            assertEquals(appearance, AppSettingsStorage(preferences).read().appearance)
        }
    }

    @Test
    fun legacyBetaOptInIsIgnoredAndRemovedWithoutChangingAutomaticChecks() {
        val preferences = InMemoryAppSettingsPreferences().apply {
            values["auto_check_updates"] = false
        }
        val storage = AppSettingsStorage(preferences)
        val original = storage.read()
        preferences.values["beta_updates"] = true
        assertEquals(original, storage.read())

        storage.save(storage.read())
        assertFalse("beta_updates" in preferences.values)
        assertFalse(AppSettingsStorage(preferences).read().autoCheckUpdates)
    }

    @Test
    fun interfacePreferencesRoundTripAndMalformedValuesFallBackIndependently() {
        val preferences = InMemoryAppSettingsPreferences()
        val storage = AppSettingsStorage(preferences)
        assertEquals(AppAppearance.Classic, storage.read().appearance)
        val orders = mapOf(
            "guest" to listOf("History", "Catalog", "Schedule", "Downloads"),
            "profile:14" to listOf("Downloads", "History", "Schedule", "Catalog"),
        )
        val details = mapOf("profile:14" to listOf("Community", "Episodes", "Screenshots"))
        val settings = storage.read().copy(
            appearance = AppAppearance.Midnight, homeSectionOrders = orders,
            detailsSectionOrders = details,
        )
        storage.save(settings)
        val reopened = AppSettingsStorage(preferences)
        assertEquals(settings, reopened.read())
        preferences.values["app_appearance"] = "Unknown"
        preferences.values["home_section_orders"] = "malformed"
        assertEquals(AppAppearance.Classic, reopened.read().appearance)
        assertEquals(emptyMap(), reopened.read().homeSectionOrders)
        assertEquals(details, reopened.read().detailsSectionOrders)
        preferences.values["details_section_orders"] = "malformed"
        assertEquals(emptyMap(), reopened.read().detailsSectionOrders)
        reopened.save(reopened.read().copy(appearance = AppAppearance.Oled))
        assertFalse("home_section_orders" in preferences.values)
        assertFalse("details_section_orders" in preferences.values)
        assertEquals(AppAppearance.Oled, storage.read().appearance)
    }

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
            assertEquals(sort.forward, restored.effectiveSortForward)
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
            showEpisodeKinds = true,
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
