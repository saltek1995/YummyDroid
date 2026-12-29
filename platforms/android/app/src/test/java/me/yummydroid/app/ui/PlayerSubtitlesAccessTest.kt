package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.OpenSubtitleQuery
import me.yummydroid.app.data.OpenSubtitles
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class PlayerSubtitlesAccessTest {
    @get:Rule val compose = createComposeRule()

    private var offline by mutableStateOf(false)
    private val session = SubtitleToolsSession<String>().apply {
        open = true
        file = SubtitleFile("Saved.srt", "saved")
        fileSelected = true
        changeDelay(300)
    }
    private var clients = 0
    private var searching = false
    private val service = object : OpenSubtitles {
        override fun hasKey() = true
        override suspend fun saveKey(value: String): Nothing = error("Unexpected key change")
        override suspend fun forgetKey(): Nothing = error("Unexpected key change")
        override suspend fun download(fileId: Int): Nothing = error("Unexpected download")
        override suspend fun search(query: OpenSubtitleQuery, page: Int): Nothing {
            searching = true
            try {
                awaitCancellation()
            } finally {
                searching = false
            }
        }
    }

    @Test
    fun goingOfflineCancelsSearchAndReturningOnlineStaysOnTracks() {
        show()
        compose.runOnIdle { assertEquals(0, clients) }
        click("Search OpenSubtitles")
        click("Search")
        compose.runOnIdle {
            assertTrue(searching)
            offline = true
        }
        compose.onNodeWithText("Search OpenSubtitles").assertDoesNotExist()
        compose.onNodeWithText("Could not load subtitles. Retry").assertDoesNotExist()
        compose.onNodeWithText("Page track").assertDoesNotExist()
        compose.onNodeWithText("Embedded track").assertExists()
        compose.onNodeWithText("Saved.srt").assertExists()
        compose.onNodeWithText("Open subtitle file").assertExists()
        compose.runOnIdle {
            assertFalse(searching)
            assertTrue(session.fileSelected)
            assertEquals(300, session.delayMs)
            offline = false
        }
        compose.onNodeWithText("Search OpenSubtitles").assertExists()
        compose.onNodeWithText("Could not load subtitles. Retry").assertExists()
        compose.onNodeWithText("Page track").assertExists()
        compose.runOnIdle { assertEquals(1, clients) }
    }

    @Test
    fun goingOfflineCancelsThePageTrackAndLeavesLocalSelectionAvailable() {
        show()
        click("Page track")
        compose.runOnIdle {
            assertTrue(session.busy)
            offline = true
        }
        compose.runOnIdle {
            assertFalse(session.busy)
            assertEquals(null, session.error)
            assertTrue(session.fileSelected)
        }
        click("Embedded track")
        compose.runOnIdle {
            assertFalse(session.open)
            assertFalse(session.fileSelected)
            assertEquals(0, clients)
        }
    }

    @Test
    fun failedTrackKeepsThePreviousSelectionAndDoesNotShowFileAdvice() {
        show()
        click("Broken track")
        compose.onNodeWithText("Could not enable this subtitle track. Try again or choose another track.").assertExists()
        compose.runOnIdle {
            assertEquals(SubtitleFailure.Track, session.error)
            assertTrue(session.fileSelected)
            assertTrue(session.open)
        }
        click("Embedded track")
        compose.runOnIdle {
            assertEquals(null, session.error)
            assertFalse(session.open)
        }
    }

    private fun click(label: String) {
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun show() {
        val video = VideoVariant(
            1, 10, "Local", dubbing = "Voice", episode = "1", url = "file:///video.mp4",
            index = 1, durationSeconds = 120, views = 0,
        )
        val tracks = listOf(
            SubtitleRow("Embedded track", null, false) {},
            SubtitleRow("Page track", null, false, requiresNetwork = true) { awaitCancellation() },
            SubtitleRow("Broken track", null, false, requiresNetwork = true) { throw java.io.IOException() },
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    rememberPlayerSubtitles(
                        session, video, "Example", ContentLanguage.English, offline, tracks,
                        off = false, disable = {},
                        search = { clients++; service },
                        decode = { _, _ -> error("Unexpected decode") },
                        pick = { null }, applyFile = {}, retry = {},
                    )
                }
            }
        }
    }
}
