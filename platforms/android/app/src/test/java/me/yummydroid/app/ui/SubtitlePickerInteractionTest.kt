package me.yummydroid.app.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.OpenSubtitleDownload
import me.yummydroid.app.data.OpenSubtitleException
import me.yummydroid.app.data.OpenSubtitleFailure
import me.yummydroid.app.data.OpenSubtitleMatch
import me.yummydroid.app.data.OpenSubtitlePage
import me.yummydroid.app.data.OpenSubtitleQuery
import me.yummydroid.app.data.OpenSubtitles
import me.yummydroid.app.playbackSourceVideo
import org.junit.Test

class SubtitlePickerInteractionTest : RobolectricComposeFixture() {
    private val service = PagedSubtitles()
    private val applied = mutableListOf<String>()
    private val session = SubtitleToolsSession<String>().apply {
        open = true
        file = SubtitleFile("Saved.srt", "previous")
        fileSelected = true
        changeDelay(300)
    }

    @Test
    fun pagingKeepsTheTypedLanguageAndEditingRestartsAtPageOne() {
        openSearch()
        field("en").performScrollTo().performClick().assertIsFocused().performTextReplacement("invalid-code")
        field("invalid-").assertExists()
        compose.onNodeWithText("Search").assertIsNotEnabled()
        field("invalid-").performTextReplacement(" PT-BR ")
        compose.runOnIdle { assertTrue(service.queries.isEmpty()) }

        click("Search")
        compose.onNodeWithText("Previous").assertDoesNotExist()
        click("Next")
        compose.onNodeWithText("Second.srt").assertExists()
        compose.onNodeWithText("Next").assertDoesNotExist()
        click("Previous")
        compose.onNodeWithText("First.srt").assertExists()
        click("Next")
        click("Edit search")
        field(" PT-BR ").assertExists()
        click("Search")
        compose.onNodeWithText("First.srt").assertExists()
        compose.onNodeWithText("Previous").assertDoesNotExist()
        val query = OpenSubtitleQuery("Series title", "pt-br", 1, 5)
        assertEquals(listOf(1, 2, 1, 2, 1).map { it to query }, service.queries)
        assertTrue(service.downloads.isEmpty())

        compose.runOnIdle { pressDialogBack() }
        field(" PT-BR ").assertExists()
        compose.runOnIdle { pressDialogBack() }
        compose.onNodeWithText("Saved.srt").assertExists()
        compose.onNodeWithText("Search OpenSubtitles").assertExists()
    }

    @Test
    fun retryingAFailedPageKeepsThePreviousResultsUntilTheRequestSucceeds() {
        openSearch()
        click("Search")
        compose.onNodeWithText("First.srt").assertExists()
        service.failures.addLast(OpenSubtitleException(OpenSubtitleFailure.Rate, retrySeconds = 12))
        service.failures.addLast(OpenSubtitleException(OpenSubtitleFailure.Rate))
        service.failures.addLast(OpenSubtitleException(OpenSubtitleFailure.Response))
        val messages = listOf(
            "Too many requests. Try again in 12 s.",
            "Too many requests. Try again later.",
            "Could not get a response from OpenSubtitles. Check your connection and try again.",
        )
        for (message in messages) {
            click("Next")
            compose.onNodeWithText(message).assertExists()
            compose.onNodeWithText("First.srt").assertIsEnabled()
            compose.onNodeWithText("Previous").assertDoesNotExist()
        }
        click("Next")
        compose.onNodeWithText("Second.srt").assertExists()
        compose.onNodeWithText(messages.last()).assertDoesNotExist()
        assertEquals(listOf(1, 2, 2, 2, 2), service.queries.map { it.first })
        assertTrue(service.downloads.isEmpty())
    }

    @Test
    fun aRejectedKeyAndFailedReplacementLeaveSearchAvailableWithoutAutomaticRetry() {
        service.failures.addLast(OpenSubtitleException(OpenSubtitleFailure.Key))
        openSearch()
        click("Search")
        val rejected = "Check your API key and OpenSubtitles access."
        compose.onNodeWithText(rejected).assertExists()
        click("Manage API key")
        compose.onNodeWithText(rejected).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("replacement")
        click("Save key")
        val unavailable = "Secure storage is unavailable. Try again or save a new key."
        compose.onNodeWithText(unavailable).assertExists()
        compose.onNodeWithText("Save key").assertIsEnabled()
        compose.runOnIdle { pressDialogBack() }
        compose.onNodeWithText(unavailable).assertDoesNotExist()
        compose.onNodeWithText("Search").assertIsEnabled()
        assertEquals(1, service.queries.size)
        click("Search")
        compose.onNodeWithText("First.srt").assertExists()
        assertEquals(2, service.queries.size)
    }

    @Test
    fun unreadableDownloadPreservesTheCurrentFileUntilAnotherPageSuppliesAValidOne() {
        openSearch()
        click("Search")
        click("First.srt")
        val unreadable = "Could not read the subtitles. Choose another file up to 2 MB."
        awaitText(unreadable)
        compose.runOnIdle {
            assertTrue(applied.isEmpty())
            assertTrue(session.fileSelected)
            assertEquals("previous", session.file?.subtitle)
        }
        click("Next")
        compose.onNodeWithText(unreadable).assertDoesNotExist()
        click("Second.srt")
        compose.waitUntil(5_000) { compose.runOnIdle { !session.open } }
        compose.runOnIdle {
            assertEquals(listOf(11, 22), service.downloads)
            assertTrue(applied.single().contains("New caption"))
            assertEquals(applied.single(), session.file?.subtitle)
            assertEquals("EN · Second.srt", session.file?.label)
            assertEquals(22, session.onlineFileId)
            assertEquals(3, session.downloadsLeft)
            assertEquals(300, session.delayMs)
        }
    }

    private fun field(value: String) = compose.onNode(hasSetTextAction() and hasText(value))

    private fun click(label: String) {
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun openSearch() {
        val video = playbackSourceVideo(1, "Local", 1, "file:///local.mp4")
        setEnglishContent {
            rememberPlayerSubtitles(
                session, video, "Series title", ContentLanguage.English, offline = false,
                tracks = emptyList(), off = false, disable = {}, search = { service },
                decode = { bytes, name -> decodeSubtitleDocument(bytes, name).bytes.decodeToString() },
                pick = { null }, applyFile = { applied += it },
            )
        }
        click("Search OpenSubtitles")
    }

    private class PagedSubtitles : OpenSubtitles {
        val queries = mutableListOf<Pair<Int, OpenSubtitleQuery>>()
        val failures = ArrayDeque<OpenSubtitleException>()
        val downloads = mutableListOf<Int>()

        override fun hasKey() = true
        override suspend fun saveKey(value: String): Nothing = throw OpenSubtitleException(OpenSubtitleFailure.Storage)
        override suspend fun forgetKey(): Nothing = error("Unexpected key removal")

        override suspend fun search(query: OpenSubtitleQuery, page: Int): OpenSubtitlePage {
            queries += page to query
            failures.removeFirstOrNull()?.let { throw it }
            val match = when (page) {
                1 -> OpenSubtitleMatch(11, "First.srt", null, query.language, null)
                2 -> OpenSubtitleMatch(22, "Second.srt", null, query.language, null)
                else -> error("Unexpected page $page")
            }
            return OpenSubtitlePage(listOf(match), hasNext = page == 1)
        }

        override suspend fun download(fileId: Int): OpenSubtitleDownload {
            downloads += fileId
            val body = if (fileId == 11) "" else "1\n00:00:00,000 --> 00:00:01,000\nNew caption\n\n"
            return OpenSubtitleDownload(body.encodeToByteArray(), remaining = 3)
        }
    }
}
