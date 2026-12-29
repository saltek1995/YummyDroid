package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.isolatedAuthContext
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeRecommendationsDialogTest {
    @get:Rule val compose = createComposeRule()

    private val viewer = mutableStateOf<Long?>(null)
    private val paths = CopyOnWriteArrayList<String>()
    private var opened: Long? = null
    private lateinit var input: InputModeManager

    @Test
    fun remoteArrowsStayInRecommendationsUntilBackIsPressed() {
        showRecommendations()
        compose.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        val entry = compose.onNodeWithText("Recommendations")
        entry.performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        awaitCard("First")
        val site = compose.onNodeWithText("Site picks")
        val similar = compose.onNodeWithText("Similar")
        site.performSemanticsAction(SemanticsActions.RequestFocus)
        repeat(2) {
            site.assertIsSelected().assertIsFocused().performKeyInput {
                pressKey(Key.DirectionLeft)
                pressKey(Key.DirectionRight)
            }
            awaitCard("Another")
            similar.assertIsSelected().assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
            awaitCard("First")
        }
        compose.assertCatalogPage("Recommendations")
        site.assertIsSelected().assertIsFocused().pressPageBack()
        site.assertDoesNotExist()
        entry.assertHasClickAction()
        compose.runOnIdle {
            assertNull(opened)
            assertEquals(listOf("/feed", "/anime", "/anime/42/recommendations", "/anime"), paths.toList())
        }
    }

    @Test
    fun reopenAndSwitchProfilesBeforeOpeningASimilarTitle() {
        showRecommendations()
        assertEquals(0, paths.size)
        compose.onNodeWithText("Recommendations").performClick()
        awaitCard("First")
        compose.assertCatalogPage("Recommendations")
        compose.onNodeWithText("Site picks").pressPageBack()
        compose.onNodeWithText("Site picks").assertDoesNotExist()
        compose.onNodeWithText("Recommendations").performClick()
        awaitCard("Second")
        compose.onNodeWithText("First").assertExists()
        compose.runOnIdle { viewer.value = 12 }
        awaitCard("First")
        compose.onNodeWithText("Similar").performClick()
        awaitCard("Another")
        compose.onNodeWithText("Site picks").performClick()
        compose.onNodeWithText("First").assertExists()
        compose.onNodeWithText("Similar").performClick()
        compose.onNodeWithText("Another").assertExists()
        compose.onNodeWithText("Similar to “Recent” from your history").assertExists()
        compose.onNodeWithText("Another").performClick()
        compose.runOnIdle { assertEquals(99L, opened) }
        assertEquals(
            listOf("/feed", "/anime", "/feed", "/anime", "/feed", "/anime", "/anime/42/recommendations", "/anime"),
            paths.toList(),
        )
    }

    @Test
    fun retryThenRefreshLoadsTheLatestSitePicks() {
        showRecommendations(failFirst = true)
        compose.onNodeWithText("Recommendations").performClick()
        awaitText("Could not load recommendations.")
        compose.onNodeWithText("Retry").performClick()
        awaitCard("First")
        compose.onNodeWithContentDescription("Refresh").performClick()
        awaitCard("Updated")
        compose.onNodeWithText("First").assertDoesNotExist()
        assertEquals(listOf("/feed", "/feed", "/anime", "/feed", "/anime"), paths.toList())
    }

    private fun showRecommendations(failFirst: Boolean = false) {
        val context = isolatedAuthContext("Recommendations")
        val account = AuthStorage(context)
        account.saveSession("token", UserProfile(12, "Reader", ""))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            paths.add(path)
            val response = when (path) {
                "/feed" -> if (failFirst && paths.count { it == "/feed" } > 2) {
                    """{"recommends":[{"anime_id":12,"title":"Updated"}]}"""
                } else {
                    """{"recommends":[{"anime_id":10,"title":"First"},{"anime_id":11,"title":"Second"}]}"""
                }
                "/anime/42/recommendations" -> """[{"anime_id":99,"title":"Another"}]"""
                "/anime" -> request.url.queryParameterValues("ids").joinToString(prefix = "[", postfix = "]") {
                    """{"anime_id":$it,"year":2024,"type":{"name":"TV"}}"""
                }
                else -> error("Unexpected path: $path")
            }
            val code = if (failFirst && paths.size == 1) 503 else 200
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body("""{"response":$response}""".toResponseBody()).build()
        }.build()
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = account)
        val recent = PlaybackProgress(42, 5, "Recent", "", "group", "1", 1_000, 30_000, 3_000)
        val show = mutableStateOf(false)
        compose.setContent {
            input = LocalInputModeManager.current
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    if (show.value) {
                        HomeRecommendationsDialog(
                            repository, viewer.value, recent,
                            onDismiss = { show.value = false },
                            onOpenAnime = { opened = it },
                        )
                    } else {
                        HomeRecommendationEntry(false, false, false, Modifier) { show.value = true }
                    }
                }
            }
        }
    }

    private fun awaitCard(title: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasText(title) and hasText("2024 • TV")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitText(value: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
