package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackTimingSettingsTest {
    @Test
    fun previousSettingsKeepTheirTogglesAndOriginalTiming() {
        val preferences = InMemoryAppSettingsPreferences().apply {
            values["skip_openings_and_endings"] = false
            values["autoplay_next_episode"] = false
        }
        val settings = AppSettingsStorage(preferences).read()
        assertFalse(settings.skipOpeningsAndEndings)
        assertFalse(settings.autoplayNextEpisode)
        assertEquals(8, settings.skipCountdownSeconds)
        assertEquals(0, settings.nextEpisodeDelaySeconds)
        assertTrue(settings.showSkipTimelineMarkers)
    }

    @Test
    fun delaysAndMarkerVisibilityRoundTripIndependentlyAndClampInvalidValues() {
        val preferences = InMemoryAppSettingsPreferences()
        val storage = AppSettingsStorage(preferences)
        val custom = storage.read().copy(
            skipCountdownSeconds = 12,
            nextEpisodeDelaySeconds = 3,
            showSkipTimelineMarkers = false,
        )
        storage.save(custom)
        assertEquals(custom, AppSettingsStorage(preferences).read())
        storage.save(custom.copy(skipCountdownSeconds = -1, nextEpisodeDelaySeconds = Int.MAX_VALUE))
        assertEquals(0, preferences.values["skip_countdown_seconds"])
        assertEquals(30, preferences.values["next_episode_delay_seconds"])
        preferences.values["skip_countdown_seconds"] = 100
        preferences.values["next_episode_delay_seconds"] = -2
        assertEquals(custom.copy(skipCountdownSeconds = 30, nextEpisodeDelaySeconds = 0), storage.read())
    }
}
