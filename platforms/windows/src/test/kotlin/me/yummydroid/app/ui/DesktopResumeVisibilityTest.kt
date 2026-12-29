package me.yummydroid.app.ui

import java.util.prefs.AbstractPreferences
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.hiddenOnHome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopResumeVisibilityTest {
    private val progress = PlaybackProgress(42, 2, "Recent", "", "group", "2", 42_000, 120_000, 10)
    private val store = object : AbstractPreferences(null, "") {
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

    @Test
    fun undoUsesDismissalOrderAfterReopeningAndNewPlaybackRestoresTheTitle() {
        val visibility = DesktopResumeVisibility(store)
        visibility.hide(7, progress)
        visibility.hide(7, progress.copy(animeId = 9, updatedAtMs = 20))
        visibility.hide(7, progress.copy(updatedAtMs = 11))

        val reopened = DesktopResumeVisibility(store)
        val hidden = reopened.read(7)
        assertTrue(progress.hiddenOnHome(hidden))
        assertFalse(progress.copy(updatedAtMs = 12).hiddenOnHome(hidden))
        reopened.undo(7)
        assertEquals(mapOf(9L to 20L), visibility.read(7))
    }

    @Test
    fun observersTrackOnlyTheirViewerInMemoryAndAcrossPreferenceAdapters() = runBlocking {
        val memory = DesktopResumeVisibility(null)
        val persisted = DesktopResumeVisibility(store)
        for ((reader, writer) in listOf(memory to memory, persisted to DesktopResumeVisibility(store))) {
            withTimeout(5_000) {
                val changes = reader.observe(7).produceIn(this)
                try {
                    assertTrue(changes.receive().isEmpty())
                    writer.hide(null, progress.copy(animeId = 9))
                    writer.hide(7, progress)
                    assertEquals(mapOf(42L to 10L), changes.receive())
                    writer.reset(7)
                    assertTrue(changes.receive().isEmpty())
                    assertEquals(mapOf(9L to 10L), reader.read(null))
                } finally {
                    changes.cancel()
                }
            }
        }
        assertTrue(DesktopResumeVisibility(null).read(null).isEmpty())
    }
}
