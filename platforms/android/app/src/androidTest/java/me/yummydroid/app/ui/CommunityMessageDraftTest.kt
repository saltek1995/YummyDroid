package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.SocialDraft
import me.yummydroid.app.data.SocialDraftKey
import me.yummydroid.app.data.SocialDraftKind
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.isolatedAuthContext
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommunityMessageDraftTest {
    @get:Rule val compose = createComposeRule()

    private val recipient = mutableStateOf(7L)
    private val key = SocialDraftKey(42, SocialDraftKind.Message, 7)
    private val saved = Collections.synchronizedMap(mutableMapOf<SocialDraftKey, SocialDraft?>())
    private val submissions = CopyOnWriteArrayList<JSONObject>()

    @Test
    fun restoredReplyIsPrivateToItsRecipientAndWaitsForTheOriginalPage() {
        val movedToHistory = AtomicBoolean(false)
        val recent = (41..60).joinToString(prefix = "[", postfix = "]") { id ->
            """{"id":$id,"from_id":7,"text":"Recent $id","read":true}"""
        }
        show(history = { cursor ->
            when {
                !movedToHistory.get() -> """[{"id":40,"from_id":7,"text":"Question","read":true}]"""
                cursor == "41" -> """[{"id":40,"from_id":7,"text":"Updated question","read":true}]"""
                else -> recent
            }
        })
        awaitAction("Reply")
        compose.onNodeWithContentDescription("Reply").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("My answer")
        compose.waitUntil(5_000) { saved[key] == SocialDraft("My answer", 40) }

        compose.runOnIdle { recipient.value = 8L }
        awaitText("Other conversation")
        compose.onNodeWithText("My answer").assertDoesNotExist()
        compose.onNodeWithContentDescription("Cancel reply").assertDoesNotExist()

        movedToHistory.set(true)
        compose.runOnIdle { recipient.value = 7L }
        awaitText("Recent 60")
        awaitText("Original message unavailable")
        compose.onNodeWithText("My answer").assertExists()
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithText("Earlier messages").performClick()
        awaitText("Updated question")
        awaitAction("Block user")
        assertTrue(submissions.isEmpty())
        compose.onNodeWithContentDescription("Send").assertIsEnabled().performClick()
        awaitText("Delivered")
        assertEquals(40L, submissions.single().getLong("answer_msg_id"))
        compose.onNodeWithContentDescription("Cancel reply").assertDoesNotExist()
        compose.onNodeWithText("My answer").assertDoesNotExist()
        compose.waitUntil(5_000) { saved[key] == null }
    }

    @Test
    fun aDeletedOriginalRequiresCancellationAndSendKeepsNewerEdits() {
        saved[key] = SocialDraft("Answer", 40)
        val release = CountDownLatch(1)
        show(
            history = { """[{"id":40,"from_id":7,"deleted":true,"read":true}]""" },
            beforeResponse = { check(release.await(15, TimeUnit.SECONDS)) },
        )
        awaitText("Answer")
        awaitText("Message deleted")
        awaitAction("Block user")
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Cancel reply").performClick()
        compose.waitUntil(5_000) { saved[key] == SocialDraft("Answer") }
        try {
            compose.onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            compose.waitUntil(5_000) { submissions.isNotEmpty() }
            compose.onNode(hasSetTextAction()).performTextReplacement("One more thing")
        } finally {
            release.countDown()
        }
        awaitText("Delivered")
        assertFalse(submissions.single().has("answer_msg_id"))
        compose.onNodeWithText("One more thing").assertExists()
        compose.waitUntil(5_000) { saved[key] == SocialDraft("One more thing") }
    }

    private fun show(history: (String?) -> String, beforeResponse: () -> Unit = {}) {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when ("${request.method} ${request.url.encodedPath}") {
                "GET /dialogs" -> """{"dialogs":[{"user_id":7,"banned":false}]}"""
                "GET /dialogs/7/messages" -> history(request.url.queryParameter("start_from"))
                "GET /dialogs/8/messages" -> """[{"id":12,"from_id":8,"text":"Other conversation","read":true}]"""
                "POST /dialogs/7/messages" -> {
                    submissions.add(JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8()))
                    beforeResponse()
                    """{"id":61,"from_id":42,"to_id":7,"text":"Delivered"}"""
                }
                else -> error("Unexpected request ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("""{"response":$body}""".toResponseBody()).build()
        }.build()
        val profile = UserProfile(42, "reader", "")
        val auth = AuthStorage(isolatedAuthContext("CommunityMessageDraftTest"))
        auth.saveSession("token", profile)
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
        compose.setContent {
            // Recreate the coordinator as well as the thread to exercise storage recovery.
            val drafts = remember(recipient.value) {
                SocialDrafts(
                    read = { saved[it] },
                    save = { key, value -> saved[key] = value },
                    clear = { key, value -> saved.remove(key, value) },
                )
            }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalSocialDrafts provides drafts,
            ) {
                YummyDroidTheme {
                    CommunityMessages(repository, profile.id, recipient.value, "Peer") { error("Unexpected dismissal") }
                }
            }
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun awaitAction(label: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
    }
}
