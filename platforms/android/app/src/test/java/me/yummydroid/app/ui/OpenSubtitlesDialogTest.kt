package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.OpenSubtitleDownload
import me.yummydroid.app.data.OpenSubtitleException
import me.yummydroid.app.data.OpenSubtitleFailure
import me.yummydroid.app.data.OpenSubtitleMatch
import me.yummydroid.app.data.OpenSubtitlePage
import me.yummydroid.app.data.OpenSubtitleQuery
import me.yummydroid.app.data.OpenSubtitles
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
@androidx.annotation.OptIn(UnstableApi::class)
class OpenSubtitlesDialogTest {
    @get:Rule val compose = createComposeRule()

    private val service = FakeSubtitles()
    private var selectedId: Int? = null
    private var selectedFile: LocalSubtitleFile? = null
    private var quota: Int? = null

    @Test
    fun savingOrRemovingAKeyDoesNotSearchAndTheStoredSecretIsNeverShown() {
        service.configured = false
        show()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("private-key")
        click("Save key")
        compose.runOnIdle { assertTrue(service.configured) }
        click("Manage API key")
        compose.onNodeWithText("private-key").assertDoesNotExist()
        click("Remove key")
        compose.runOnIdle {
            assertFalse(service.configured)
            assertTrue(service.queries.isEmpty())
            assertTrue(service.downloads.isEmpty())
        }
    }

    @Test
    fun editingDoesNotSearchAndOnlyTheChosenResultIsParsedAndApplied() {
        show()
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performScrollTo().performTextReplacement("Example")
        fields[1].performScrollTo().performTextReplacement("2")
        fields[2].performScrollTo().performTextReplacement("7")
        click("UK")
        compose.runOnIdle { assertTrue(service.queries.isEmpty()) }
        click("Search")
        compose.runOnIdle {
            assertEquals(OpenSubtitleQuery("Example", "uk", 2, 7), service.queries.single())
            assertTrue(service.downloads.isEmpty())
        }
        click("B.srt")
        compose.waitUntil(5_000) { selectedId != null }
        compose.runOnIdle {
            assertEquals(listOf(42), service.downloads)
            assertEquals("UK · B.srt", selectedFile?.label)
            assertEquals("Hello", selectedFile!!.subtitle.getCues(500_000L).single().text.toString())
            assertEquals(2, quota)
        }
    }

    @Test
    fun movieHasNoEpisodeAndReselectingALoadedFileSpendsNoQuota() {
        show(loadedId = 41)
        click("Movie")
        click("Search")
        click("A.srt")
        compose.runOnIdle {
            assertEquals(OpenSubtitleQuery("Example series", "en"), service.queries.single())
            assertTrue(service.downloads.isEmpty())
            assertEquals(41, selectedId)
            assertNull(selectedFile)
        }
    }

    @Test
    fun quotaErrorKeepsResultsAndDoesNotReplaceCurrentSubtitles() {
        service.downloadError = OpenSubtitleException(OpenSubtitleFailure.Quota)
        show(loadedId = 41)
        click("Search")
        click("B.srt")
        compose.onNodeWithText("The daily OpenSubtitles download limit has been reached.", substring = true).assertExists()
        compose.onNodeWithText("A.srt").assertExists()
        compose.runOnIdle { assertNull(selectedId) }
    }

    private fun click(label: String) {
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun show(loadedId: Int? = null) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    OpenSubtitlesDialog(
                        service = service,
                        initialTitle = "Example series",
                        initialEpisode = "14",
                        initialLanguage = "en",
                        loadedId = loadedId,
                        decode = ::parseLocalSubtitle,
                        onSelect = { id, file, remaining ->
                            selectedId = id
                            selectedFile = file
                            quota = remaining
                        },
                        onBack = {},
                    )
                }
            }
        }
    }

    private class FakeSubtitles : OpenSubtitles {
        var configured = true
        var downloadError: Exception? = null
        val queries = mutableListOf<OpenSubtitleQuery>()
        val downloads = mutableListOf<Int>()

        override fun hasKey() = configured
        override suspend fun saveKey(value: String) { configured = value.isNotBlank() }
        override suspend fun forgetKey() { configured = false }

        override suspend fun search(query: OpenSubtitleQuery, page: Int): OpenSubtitlePage {
            queries += query
            return OpenSubtitlePage(
                listOf(
                    OpenSubtitleMatch(41, "A.srt", null, query.language, 5),
                    OpenSubtitleMatch(42, "B.srt", null, query.language, 2),
                ),
                hasNext = false,
            )
        }

        override suspend fun download(fileId: Int): OpenSubtitleDownload {
            downloads += fileId
            downloadError?.let { throw it }
            return OpenSubtitleDownload("1\n00:00:00,000 --> 00:00:01,000\nHello\n\n".encodeToByteArray(), 2)
        }
    }
}
