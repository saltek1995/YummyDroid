package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals

class SubtitleAppearanceStorageTest {
    @Test
    fun olderAndMalformedPreferencesKeepPlayerDefaultsAndOtherPreferences() {
        val preferences = InMemoryAppSettingsPreferences()
        val storage = AppSettingsStorage(preferences)
        assertEquals(SubtitleAppearance(), storage.read().subtitleAppearance)
        preferences.values["player_speed"] = "X15"
        for (invalid in listOf(123, "{", """{"edge":"Unknown"}""")) {
            preferences.values["subtitle_appearance"] = invalid
            assertEquals(SubtitleAppearance(), storage.read().subtitleAppearance)
            assertEquals(PlayerSpeed.X15, storage.read().playerSpeed)
        }
    }

    @Test
    fun customAppearanceSurvivesRestartAndUnrelatedSettingsChanges() {
        val preferences = InMemoryAppSettingsPreferences()
        val appearance = SubtitleAppearance(
            sizePercent = 130,
            foreground = SubtitleForeground.Cyan,
            background = SubtitleBackground.Translucent,
            edge = SubtitleEdge.Shadow,
            bottomPaddingPercent = 19,
        )
        AppSettingsStorage(preferences).save(AppSettings(subtitleAppearance = appearance))
        val storage = AppSettingsStorage(preferences)
        storage.save(storage.read().copy(autoplayNextEpisode = false))
        assertEquals(appearance, storage.read().subtitleAppearance)
        storage.save(storage.read().copy(subtitleAppearance = SubtitleAppearance()))
        assertEquals(SubtitleAppearance(), storage.read().subtitleAppearance)
    }

    @Test
    fun partialSettingsAndOutOfRangeValuesAreNormalizedAtReadAndWrite() {
        val preferences = InMemoryAppSettingsPreferences()
        preferences.values["subtitle_appearance"] = """{"sizePercent":123,"bottomPaddingPercent":-1}"""
        val storage = AppSettingsStorage(preferences)
        assertEquals(SubtitleAppearance(sizePercent = 125, bottomPaddingPercent = 0), storage.read().subtitleAppearance)
        storage.save(AppSettings(subtitleAppearance = SubtitleAppearance(Int.MAX_VALUE, bottomPaddingPercent = 100)))
        assertEquals(
            SubtitleAppearance(sizePercent = 200, bottomPaddingPercent = 40),
            (preferences.values["subtitle_appearance"] as String).decodeAppJsonOrNull<SubtitleAppearance>(),
        )
    }
}
