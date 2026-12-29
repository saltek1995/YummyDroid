package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import me.yummydroid.app.player.VideoTrack

class DesktopSubtitleSelectionTest {
    private val english = SubtitleTrackIdentity("1", null, "English")
    private val replacement = listOf(VideoTrack(1, "Spanish"), VideoTrack(7, "English"))

    @Test
    fun explicitOffRejectsALateDefaultButAnUnspecifiedChoiceDoesNotInterfere() {
        assertNull(desktopSubtitleId(null, replacement, null))
        assertEquals(-1, desktopSubtitleId(SubtitleChoice.Off, emptyList(), null))
        assertEquals(-1, desktopSubtitleId(SubtitleChoice.Off, replacement, 7))
    }

    @Test
    fun embeddedTrackWaitsForItsLabelEvenWhenVlcReusesTheOldNumber() {
        assertEquals(-1, desktopSubtitleId(english, emptyList(), null))
        assertEquals(-1, desktopSubtitleId(english, replacement.take(1), null))
        assertEquals(7, desktopSubtitleId(english, replacement, null))
        assertEquals(-1, desktopSubtitleId(english, replacement + VideoTrack(8, "ENGLISH"), null))
    }

    @Test
    fun renewedProviderTrackKeepsTheLabelAndLanguageWithoutGuessingBetweenTranslations() {
        val source = SubtitleTrackIdentity("old", "EN", "English", external = true)
        val full = source.copy(key = "new", language = "en", label = " english ")
        val signs = full.copy(key = "signs", label = "Signs")
        val wrongLanguage = full.copy(language = "es")
        val embedded = source.copy(external = false)
        val alternatives = listOf(wrongLanguage, embedded, signs, full)
        assertSame(full, resolveSubtitleTrack(source, alternatives) { it })
        assertNull(resolveSubtitleTrack(source, listOf(wrongLanguage, embedded)) { it })
        assertNull(resolveSubtitleTrack(source, listOf(signs, full.copy(label = "Commentary"))) { it })
        assertNull(resolveSubtitleTrack(english.copy(language = "und"), listOf(english.copy(label = "Spanish"))) { it })
    }

    @Test
    fun documentsWaitForTheNewEnginesAttachmentAndDoNotReuseEmbeddedIds() {
        val session = SubtitleToolsSession<String>()
        val local = SubtitleFile("Saved.srt", "saved")
        session.file = local
        session.fileSelected = true
        assertNull(desktopSubtitleId(session.choice, replacement, null))
        assertEquals(10, desktopSubtitleId(session.choice, replacement, 10))
        session.choice = english.copy(external = true)
        assertFalse(session.fileSelected)
        assertNull(desktopSubtitleId(session.choice, replacement, null))
        assertEquals(11, desktopSubtitleId(session.choice, replacement, 11))
        session.choice = SubtitleChoice.Off
        assertSame(local, session.file)
        assertEquals(-1, desktopSubtitleId(session.choice, replacement, 11))
    }
}
