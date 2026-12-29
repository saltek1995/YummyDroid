package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals

class WatchedThresholdSettingsTest {
    @Test
    fun thresholdDefaultsAndSurvivesReopeningSettings() {
        val preferences = InMemoryAppSettingsPreferences()
        val storage = AppSettingsStorage(preferences)
        assertEquals(95, storage.read().watchedThresholdPercent)
        storage.save(storage.read().copy(watchedThresholdPercent = 83))
        assertEquals(83, AppSettingsStorage(preferences).read().watchedThresholdPercent)
        preferences.values["watched_threshold_percent"] = "invalid"
        assertEquals(95, storage.read().watchedThresholdPercent)
    }

    @Test
    fun invalidSettingsStayWithinTheSliderRange() {
        assertEquals(50, AppSettings(watchedThresholdPercent = -1).normalized().watchedThresholdPercent)
        assertEquals(100, AppSettings(watchedThresholdPercent = 125).normalized().watchedThresholdPercent)
    }

    @Test
    fun legacyPercentageAndAllThreeTimeLimitsSurviveModeChanges() {
        val preferences = InMemoryAppSettingsPreferences()
        preferences.values["watched_threshold_percent"] = 83
        val storage = AppSettingsStorage(preferences)
        assertEquals(WatchedPolicy.Percent(83), storage.read().watchedPolicy)
        val time = WatchedPolicy.RemainingTime(shortSeconds = 0, regularSeconds = 65, featureSeconds = 245)
        storage.save(storage.read().copy(watchedByRemainingTime = true, watchedRemainingTime = time))
        val reopened = AppSettingsStorage(preferences).read()
        assertEquals(time, reopened.watchedPolicy)
        storage.save(reopened.copy(watchedByRemainingTime = false))
        assertEquals(WatchedPolicy.Percent(83), storage.read().watchedPolicy)
        assertEquals(time, storage.read().watchedRemainingTime)
    }

    @Test
    fun malformedLimitsAreClampedAndAlignedWithTheSlider() {
        val preferences = InMemoryAppSettingsPreferences()
        preferences.values["watched_by_remaining_time"] = "invalid"
        preferences.values["watched_short_seconds"] = -5
        preferences.values["watched_regular_seconds"] = 103
        preferences.values["watched_feature_seconds"] = Int.MAX_VALUE
        val settings = AppSettingsStorage(preferences).read()
        assertEquals(WatchedPolicy.Percent(95), settings.watchedPolicy)
        assertEquals(WatchedPolicy.RemainingTime(0, 105, 600), settings.watchedRemainingTime)
    }
}
