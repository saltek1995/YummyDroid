package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.flow.MutableStateFlow
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.MainActivityRequest
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.requestForAppLink
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class LinkedContentDialogTest {
    @get:Rule val compose = createComposeRule()
    private val request = mutableStateOf<MainActivityRequest?>(null)
    private val viewer = mutableStateOf<UserProfile?>(null)
    private var played: VideoVariant? = null
    private var startPositionMs: Long? = null

    @Test
    fun newIntentReplacesColdStartContinuationAndRepeatedLinksAreConsumedOnceEach() {
        val state = MutableStateFlow(YummyDroidUiState(auth = AuthUiState(loading = true)))
        val actions = noOpActions()
        val consumed = mutableListOf<MainActivityRequest>()
        var closed = 0
        request.value = requestForAppLink("yummydroid://continue")
        compose.setContent {
            LinkedContentProvider(
                request = request.value,
                state = state,
                consume = { current ->
                    val active = current === request.value
                    if (active) {
                        consumed += current
                        request.value = null
                    }
                    active
                },
                actions = actions,
                play = { _, _, _ -> error("Section links cannot play video") },
            ) {
                LocalLinkedContent.current?.invoke { closed++ }
            }
        }
        val first = requestForAppLink("yummydroid://downloads")
        val second = requestForAppLink("yummydroid://downloads")
        compose.runOnIdle {
            assertEquals(0, closed)
            request.value = first
        }
        compose.runOnIdle {
            assertEquals(listOf(first), consumed)
            request.value = second
        }
        compose.runOnIdle { state.value = YummyDroidUiState() }
        compose.runOnIdle {
            assertEquals(listOf(first, second), consumed)
            assertEquals(2, closed)
            assertNull(request.value)
        }
    }

    @Test
    fun episodeWaitsForWatchAndUsesTheRepositoryVariant() {
        open("https://ru.yummyani.me/catalog/item/42#yummydroid-video=27") { path ->
            check(path == "/anime/42")
            """{"anime_id":42,"title":"Fixture","videos":[
                {"video_id":26,"number":"1","iframe_url":"https://offline.invalid/1"},
                {"video_id":27,"number":"2","iframe_url":"https://offline.invalid/2"}
            ]}"""
        }
        awaitText("Fixture · Episode 2")
        compose.runOnIdle { assertNull(played) }
        compose.onNodeWithText("Watch").performClick()
        compose.runOnIdle {
            assertNull(request.value)
            assertEquals(27L, played?.id)
            assertEquals("https://offline.invalid/2", played?.url)
            assertEquals(0L, startPositionMs)
        }
    }

    @Test
    fun numberedEpisodeRequiresVoiceSelectionThenAnExplicitWatchAction() {
        open("yummydroid://play/42?episode=2&positionMs=61000") { path ->
            check(path == "/anime/42")
            """{"anime_id":42,"title":"Fixture","videos":[
                {"video_id":26,"number":"1","data":{"dubbing":"Other"},"iframe_url":"https://offline.invalid/1"},
                {"video_id":27,"number":"2","data":{"dubbing":"Alpha"},"iframe_url":"https://offline.invalid/2"},
                {"video_id":28,"number":"2","data":{"dubbing":"Beta"},"iframe_url":"https://offline.invalid/3"}
            ]}"""
        }
        awaitText("Choose voice")
        compose.onNodeWithText("Watch from 01:01").assertDoesNotExist()
        compose.onNodeWithText("Other").assertDoesNotExist()
        compose.onNodeWithText("Beta").performClick()
        compose.runOnIdle { assertNull(played) }
        compose.onNodeWithText("Watch from 01:01").performClick()
        compose.runOnIdle {
            assertNull(request.value)
            assertEquals(28L, played?.id)
            assertEquals(61_000L, startPositionMs)
        }
    }

    @Test
    fun historyCanBeResumedOrIgnoredWithoutWritingItOnPreview() {
        val storage = PlaybackProgressStorage(RuntimeEnvironment.getApplication())
        val progress = PlaybackProgress(
            animeId = 42, videoId = 27, groupKey = "Player|Alpha", episode = "2",
            positionMs = 75_000L, durationMs = 180_000L, updatedAtMs = 10L,
        )
        storage.save(progress)
        open("yummydroid://play/42?videoId=27") { path ->
            check(path == "/anime/42")
            """{"anime_id":42,"title":"Fixture","videos":[
                {"video_id":27,"number":"2","data":{"dubbing":"Alpha"},"iframe_url":"https://offline.invalid/2"}
            ]}"""
        }
        awaitText("Watch from 01:15")
        compose.runOnIdle {
            assertNull(played)
            assertEquals(listOf(progress), storage.readAnimeHistory(42))
        }
        compose.onNodeWithText("From start").performClick()
        compose.runOnIdle {
            assertEquals(27L, played?.id)
            assertEquals(0L, startPositionMs)
        }
    }

    @Test
    fun missingVariantCannotBeReplacedByAnotherVoiceOnPlay() {
        open("yummydroid://play/42?videoId=27") { path ->
            check(path == "/anime/42")
            """{"anime_id":42,"title":"Fixture","videos":[
                {"video_id":28,"number":"2","iframe_url":"https://offline.invalid/2"}
            ]}"""
        }
        awaitText("This version of the episode is unavailable. Open the anime page to choose another.")
        compose.onNodeWithText("Watch").assertDoesNotExist()
        compose.runOnIdle { pressDialogBack() }
        compose.runOnIdle {
            assertNull(played)
            assertNull(request.value)
        }
    }

    @Test
    fun aRestoredProfileLinkIsDismissedWhenTheViewerChanges() {
        viewer.value = UserProfile(42, "First", "")
        open("https://en.yummyani.me/users/id42") { path ->
            check(path == "/users/id42")
            """{"id":42,"nickname":"First","about":"Profile from the link"}"""
        }
        awaitText("Profile from the link", scrollTo = true)
        compose.runOnIdle { viewer.value = UserProfile(63, "Second", "") }
        compose.onNodeWithText("Profile from the link").assertDoesNotExist()
        compose.runOnIdle { assertNull(request.value) }
    }

    private fun open(url: String, reply: (String) -> String) {
        request.value = requestForAppLink(url)
        val repository = YummyAnimeRepository(api = profileNavigationApi { reply(it.url.encodedPath) })
        val actions = noOpActions()
        compose.setContent {
            LinkedContentProvider(
                request = request.value,
                state = remember { MutableStateFlow(YummyDroidUiState()) },
                consume = { current ->
                    val active = current === request.value
                    if (active) request.value = null
                    active
                },
                actions = actions,
                play = { video, _, positionMs ->
                    played = video
                    startPositionMs = positionMs
                },
            ) {
                CompositionLocalProvider(
                    LocalViewerId provides viewer.value?.id,
                    LocalCommunity provides CommunityContext(repository, viewer.value, onCommentChanged = { _, _ -> }),
                    LocalAppNavigationController provides remember { AppNavigationController() },
                    LocalUiLanguage provides ContentLanguage.English,
                ) {
                    YummyDroidTheme { LocalLinkedContent.current?.invoke({}) }
                }
            }
        }
    }

    private fun awaitText(text: String, scrollTo: Boolean = false) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        val node = compose.onNodeWithText(text)
        if (scrollTo) node.performScrollTo()
        node.assertIsDisplayed()
    }
}
