package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ContentLanguage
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommunityMessagesDialogTest {
    @get:Rule val compose = createComposeRule()

    private val requests = CopyOnWriteArrayList<String>()
    private val receipts = CopyOnWriteArrayList<Pair<Long, Int>>()
    private val viewer = mutableStateOf(UserProfile(42, "reader", "", unreadMessages = 8))
    private lateinit var account: AuthStorage

    @Test
    fun recipientSelectionOpensTheThreadDirectlyAndBackReturnsToTheUpdatedInbox() {
        showMessages { route ->
            when (route) {
                "GET /dialogs" -> if ("POST /dialogs/7/messages" in requests) {
                    200 to """{"dialogs":[{"user_id":7,"nickname":"Alice","banned":false}]}"""
                } else {
                    200 to """{"dialogs":[]}"""
                }
                "GET /users" -> 200 to """{"items":[{"id":7,"nickname":"Alice"}]}"""
                "GET /dialogs/7/messages" -> 200 to "[]"
                "POST /dialogs/7/messages" -> 200 to """{"id":11,"from_id":42,"to_id":7,"text":"Delivered"}"""
                else -> error("Unexpected request: $route")
            }
        }
        awaitText("No conversations yet")
        compose.onNodeWithContentDescription("New conversation").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Ali")
        awaitText("Alice")
        compose.onNodeWithText("Alice").performClick()
        awaitText("Send the first message")
        assertEquals(0, requests.count { it == "GET /users/id7" })
        compose.onNodeWithText("Could not check whether this user is blocked.").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextInput("Hello")
        compose.onNodeWithContentDescription("Send").performClick()
        awaitText("Delivered")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithContentDescription("Block user").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, requests.count { it == "POST /dialogs/7/messages" })
        returnToInbox()
        compose.onNodeWithText("Delivered").assertExists()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun returningFromThePeerProfilePreservesTheDraftAndBackCancelsOnlyTheReply() {
        showMessages { route ->
            when (route) {
                "GET /dialogs" -> 200 to """{"dialogs":[{"user_id":7,"nickname":"Alice","banned":false}]}"""
                "GET /dialogs/7/messages" -> 200 to """[{"id":10,"from_id":7,"text":"Question","read":true}]"""
                "GET /users/id7" -> 200 to """{"id":7,"nickname":"Alice"}"""
                "GET /users/42/friends/7" -> 200 to """{"status":"friends"}"""
                else -> error("Unexpected request: $route")
            }
        }
        awaitText("Alice")
        compose.onNodeWithText("Alice").performClick()
        awaitText("Question")
        compose.onNodeWithContentDescription("Reply").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Unsent")
        compose.onNode(hasText("Alice") and hasClickAction()).performClick()
        awaitText("You are friends")
        compose.onNode(hasText("Message") and hasAnyAncestor(hasDialogTitle("Profile"))).performClick()
        compose.onNodeWithContentDescription("Cancel reply").pressDialogBack()
        compose.onNodeWithContentDescription("Cancel reply").assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("Unsent")).assertExists()
        returnToInbox()
        assertEquals(1, requests.count { it == "GET /dialogs/7/messages" })
    }

    @Test
    fun directThreadAcknowledgesTheWholeDialogAndKeepsTheQuotedDraftUntilSuccess() {
        showMessages(recipientId = 7) { route ->
            when (route) {
                "GET /dialogs" -> 200 to """{"dialogs":[{"user_id":7,"unread_count":25,"banned":false}]}"""
                "GET /dialogs/7/messages" -> 200 to """[{"id":40,"from_id":7,"text":"Question","read":false}]"""
                "POST /dialogs/7/messages/read" -> 200 to """{"ok":true}"""
                "POST /dialogs/7/messages" -> if (requests.count { it == route } == 1) {
                    200 to """{"id":41,"from_id":42,"to_id":12,"text":"Wrong peer"}"""
                } else {
                    200 to """{"id":41,"from_id":42,"to_id":7,"text":"Delivered","answer_to_id":40,"message_to_answer":"Question"}"""
                }
                else -> error("Unexpected request: $route")
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) { receipts.isNotEmpty() }
        assertEquals(listOf(42L to 25), receipts.toList())
        compose.onNodeWithContentDescription("Reply").performClick()
        compose.onNodeWithContentDescription("Cancel reply").performClick()
        compose.onNodeWithContentDescription("Cancel reply").assertDoesNotExist()
        compose.onNodeWithContentDescription("Reply").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("My answer")
        compose.onNodeWithContentDescription("Send").performClick()
        awaitText("Could not send your message. Try again.")
        compose.onNodeWithContentDescription("Cancel reply").assertExists()
        compose.onNodeWithText("My answer").assertExists()
        compose.onNodeWithText("Wrong peer").assertDoesNotExist()
        compose.onNodeWithContentDescription("Send").performClick()
        awaitText("Delivered")
        compose.onNodeWithContentDescription("Cancel reply").assertDoesNotExist()
        compose.onNodeWithText("My answer").assertDoesNotExist()
    }

    @Test
    fun earlierMessagesDoNotDoubleCountReadReceiptsOrReplaceTheLatestPreview() {
        val recent = (31..50).joinToString(prefix = "[", postfix = "]") { id ->
            """{"id":$id,"from_id":42,"text":"Recent $id","read":true}"""
        }
        showMessages { route ->
            when (route) {
                "GET /dialogs" -> 200 to """{"dialogs":[
                    {"user_id":7,"nickname":"Peer","unread_count":3,"last_message":"Old preview","banned":false}
                ]}"""
                "GET /dialogs/7/messages" -> if (requests.count { it == route } == 1) {
                    200 to recent
                } else {
                    200 to """[{"id":31,"from_id":42,"text":"Overlap"},{"id":10,"from_id":7,"text":"Older","read":false}]"""
                }
                "POST /dialogs/7/messages/read" -> 200 to """{"ok":true}"""
                else -> error("Unexpected request: $route")
            }
        }
        awaitText("Peer")
        compose.onNodeWithText("Peer").performClick()
        awaitText("Recent 50")
        compose.waitUntil(timeoutMillis = 5_000) { receipts.isNotEmpty() }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithText("Earlier messages").performClick()
        awaitText("Older")
        compose.onNodeWithText("Overlap").assertDoesNotExist()
        returnToInbox()
        compose.onNodeWithText("Recent 50").assertExists()
        compose.onNodeWithText("Old preview").assertDoesNotExist()
        assertEquals(listOf(42L to 3), receipts.toList())
        assertEquals(1, requests.count { it == "POST /dialogs/7/messages/read" })
    }

    @Test
    fun foregroundConversationReceivesNewMessagesAndAccountSwitchClearsTheDraft() {
        showMessages(recipientId = 7) { route ->
            when (route) {
                "GET /dialogs" -> 200 to """{"dialogs":[{"user_id":7,"banned":false}]}"""
                "GET /dialogs/7/messages" -> when (requests.count { it == route }) {
                    1 -> 200 to """[{"id":10,"from_id":7,"text":"First","read":true}]"""
                    2 -> 200 to """[
                        {"id":10,"from_id":7,"text":"First","read":true},
                        {"id":11,"from_id":7,"text":"New arrival","read":false}
                    ]"""
                    else -> 200 to """[{"id":12,"from_id":7,"text":"Other account","read":true}]"""
                }
                "POST /dialogs/7/messages/read" -> 200 to """{"ok":true}"""
                else -> error("Unexpected request: $route")
            }
        }
        awaitText("First")
        compose.onNode(hasSetTextAction()).performTextInput("Private draft")
        compose.mainClock.advanceTimeBy(15_100)
        awaitText("New arrival")
        compose.waitUntil(timeoutMillis = 5_000) { receipts.isNotEmpty() }
        compose.onNodeWithText("Private draft").assertExists()
        compose.runOnIdle {
            val next = UserProfile(99, "other", "")
            account.saveSession("new-token", next)
            viewer.value = next
        }
        awaitText("Other account")
        compose.onNodeWithText("Private draft").assertDoesNotExist()
        compose.onNodeWithText("New arrival").assertDoesNotExist()
        assertEquals(listOf(42L to 1), receipts.toList())
    }

    @Test
    fun openReadRetryAndReturnToUpdatedInbox() {
        showMessages { route ->
            when (route) {
                "GET /dialogs" -> 200 to """{"dialogs":[{"user_id":7,"nickname":"Peer","unread_count":4,"banned":false}]}"""
                "GET /dialogs/7/messages" -> {
                    val text = if (requests.count { it == route } == 1) "Hello" else "Refreshed"
                    200 to """[{"id":10,"from_id":7,"text":"$text","read":false}]"""
                }
                "POST /dialogs/7/messages/read" -> 200 to """{"ok":true}"""
                "POST /dialogs/7/messages" -> if (requests.count { it == route } == 1) {
                    503 to "{}"
                } else {
                    200 to """{"id":11,"from_id":42,"text":"Delivered"}"""
                }
                else -> error("Unexpected request: $route")
            }
        }

        awaitText("Peer")
        compose.onNodeWithText("Peer").performClick()
        awaitText("Hello")
        compose.waitUntil(timeoutMillis = 5_000) { receipts.isNotEmpty() }
        assertEquals(listOf(42L to 4), receipts.toList())
        compose.onNodeWithContentDescription("Refresh").performClick()
        awaitText("Refreshed")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithContentDescription("Block user").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction()).performTextInput("Reply")
        compose.onNodeWithContentDescription("Send").performClick()
        awaitText("Could not send your message. Try again.")
        compose.onNodeWithText("Reply").assertExists()
        compose.onNodeWithContentDescription("Send").performClick()
        awaitText("Delivered")
        compose.onNodeWithText("Reply").assertDoesNotExist()
        returnToInbox()
        compose.onNodeWithText("Delivered").assertExists()
        compose.onNodeWithText("4").assertDoesNotExist()
        assertEquals(listOf(42L to 4), receipts.toList())
        assertEquals(1, requests.count { it == "POST /dialogs/7/messages/read" })
        assertEquals(2, requests.count { it == "POST /dialogs/7/messages" })
    }

    @Test
    fun directThreadCountsOnlyNewIncomingMessagesAfterSuccessfulConfirmation() {
        showMessages(recipientId = 7) { route ->
            when (route) {
                "GET /dialogs" -> 200 to """{"dialogs":[{"user_id":7,"banned":false}]}"""
                "GET /dialogs/7/messages" -> {
                    val extra = if (requests.count { it == route } == 3) {
                        """,{"id":14,"from_id":7,"text":"New","read":false}"""
                    } else ""
                    200 to """[
                        {"id":10,"from_id":7,"text":"Already read","read":true},
                        {"id":11,"from_id":7,"text":"First","read":false},
                        {"id":12,"from_id":42,"text":"Outgoing","read":false},
                        {"id":13,"from_id":7,"text":"Second","read":false}$extra
                    ]"""
                }
                "POST /dialogs/7/messages/read" -> 200 to """{"ok":${requests.count { it == route } > 1}}"""
                else -> error("Unexpected request: $route")
            }
        }

        awaitText("Could not mark messages as read. Refresh the conversation to try again.")
        assertEquals(0, receipts.size)
        compose.onNodeWithContentDescription("Refresh").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { receipts.isNotEmpty() }
        assertEquals(listOf(42L to 2), receipts.toList())
        compose.onNodeWithContentDescription("Refresh").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { receipts.size >= 2 }
        assertEquals(listOf(42L to 2, 42L to 1), receipts.toList())
    }

    @Test
    fun ownMessageActionsKeepBothDraftsOnFailureAndUpdateTheLastPreview() {
        showMessages { route ->
            when (route) {
                "GET /dialogs" -> 200 to """{"dialogs":[
                    {"user_id":7,"nickname":"Peer","unread_count":1,"last_message":"Original","banned":false}
                ]}"""
                "GET /dialogs/7/messages" -> 200 to """[
                    {"id":10,"from_id":7,"text":"Incoming","read":false},
                    {"id":11,"from_id":42,"text":"Original","read":false}
                ]"""
                "POST /dialogs/7/messages/read" -> 200 to """{"ok":true}"""
                "PUT /dialogs/messages/11" -> if (requests.count { it == route } == 1) {
                    503 to "{}"
                } else {
                    200 to """{"id":11,"from_id":42,"text":"Saved edit"}"""
                }
                "DELETE /dialogs/messages/11" -> 200 to """{"id":11,"from_id":42,"deleted":true,"deleted_by_id":42}"""
                "POST /dialogs/messages/11/restore" -> 200 to """{"id":11,"from_id":42,"text":"Restored"}"""
                else -> error("Unexpected request: $route")
            }
        }

        awaitText("Peer")
        compose.onNodeWithText("Peer").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { receipts.isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextReplacement("Unsent draft")
        compose.onNodeWithContentDescription("Edit message").performClick()
        compose.onNode(hasSetTextAction() and hasText("Original")).performTextReplacement("Revision")
        compose.onNodeWithText("Save").performClick()
        awaitText("Could not update the message. Try again.")
        compose.onNode(hasSetTextAction() and hasText("Revision")).assertExists()
        compose.onNodeWithText("Save").performClick()
        awaitText("Saved edit")
        compose.onNode(hasSetTextAction() and hasText("Unsent draft")).assertExists()

        compose.onNodeWithContentDescription("Delete message").performClick()
        compose.onNodeWithText("Delete").assertHasClickAction()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, requests.count { it.startsWith("DELETE") })
        compose.onNodeWithContentDescription("Delete message").performClick()
        compose.onNodeWithText("Delete").performClick()
        awaitText("Message deleted")
        compose.onNodeWithContentDescription("Edit message").assertDoesNotExist()
        compose.onNodeWithContentDescription("Restore message").performClick()
        compose.onNodeWithText("Restore").assertHasClickAction()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, requests.count { it == "POST /dialogs/messages/11/restore" })
        compose.onNodeWithContentDescription("Restore message").performClick()
        compose.onNodeWithText("Restore").performClick()
        awaitText("Restored")
        compose.onNode(hasSetTextAction() and hasText("Unsent draft")).assertExists()
        returnToInbox()
        compose.onNodeWithText("Restored").assertExists()
        compose.onNodeWithText("1").assertDoesNotExist()
        assertEquals(listOf(42L to 1), receipts.toList())
        assertEquals(1, requests.count { it == "POST /dialogs/7/messages/read" })
        assertEquals(2, requests.count { it == "PUT /dialogs/messages/11" })
        assertEquals(1, requests.count { it == "DELETE /dialogs/messages/11" })
        assertEquals(1, requests.count { it == "POST /dialogs/messages/11/restore" })
    }

    @Test
    fun blockingRequiresConfirmationAndUpdatesTheInboxOnlyAfterSuccess() {
        showMessages { route ->
            when (route) {
                "GET /dialogs" -> 200 to """{"dialogs":[{"user_id":7,"nickname":"Peer","banned":false}]}"""
                "GET /dialogs/7/messages" -> 200 to """[{"id":10,"from_id":7,"text":"Hello","read":true}]"""
                "POST /dialogs/7/ban" -> 200 to (requests.count { it == route } > 1).toString()
                "DELETE /dialogs/7/ban" -> 200 to "true"
                else -> error("Unexpected request: $route")
            }
        }
        awaitText("Peer")
        compose.onNodeWithText("Peer").performClick()
        awaitText("Hello")
        compose.onNode(hasSetTextAction()).performTextReplacement("Unsent draft")
        compose.onNodeWithContentDescription("Block user").performClick()
        compose.onNode(hasDialogTitle("Block Peer?")).assertExists()
        compose.onNodeWithText("Block user").assertHasClickAction()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, requests.count { it == "POST /dialogs/7/ban" })

        compose.onNodeWithContentDescription("Block user").performClick()
        compose.onNodeWithText("Block user").performClick()
        awaitText("Could not complete the action. Try again.")
        compose.onNodeWithText("Retry").performClick()
        awaitText("User blocked")
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithContentDescription("Unblock user").performClick()
        compose.onNode(hasDialogTitle("Unblock Peer?")).assertExists()
        compose.onNodeWithText("Unblock user").performClick()
        awaitText("Unsent draft")
        compose.onNodeWithContentDescription("Block user").performClick()
        compose.onNodeWithText("Block user").performClick()
        awaitText("User blocked")
        returnToInbox()
        compose.onNodeWithText("User blocked").assertExists()
        assertEquals(3, requests.count { it == "POST /dialogs/7/ban" })
        assertEquals(1, requests.count { it == "DELETE /dialogs/7/ban" })
    }

    @Test
    fun directPeerStatusCanBeRetriedAndOnlyAConfirmedIncomingReportIsSent() {
        showMessages(recipientId = 7) { route ->
            when (route) {
                "GET /dialogs" -> if (requests.count { it == route } == 1) {
                    503 to "{}"
                } else {
                    200 to """{"dialogs":[{"user_id":7,"banned":true}]}"""
                }
                "GET /dialogs/7/messages" -> 200 to """[
                    {"id":10,"from_id":42,"text":"Mine"},
                    {"id":11,"from_id":7,"deleted":true,"read":true},
                    {"id":12,"from_id":7,"text":"Received","read":true}
                ]"""
                "POST /dialogs/messages/12/claim" -> 200 to (requests.count { it == route } > 1).toString()
                else -> error("Unexpected request: $route")
            }
        }
        awaitText("Could not check whether this user is blocked.")
        compose.onNodeWithText("Retry").performClick()
        awaitText("User blocked")
        awaitText("Received")
        compose.onNodeWithContentDescription("Unblock user").assertExists()
        compose.onNodeWithContentDescription("Report message").performClick()
        compose.onNodeWithText("Send report").assertHasClickAction()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, requests.count { it.endsWith("/claim") })
        compose.onNodeWithContentDescription("Report message").performClick()
        compose.onNodeWithText("Send report").performClick()
        awaitText("Could not complete the action. Try again.")
        compose.onNodeWithText("Retry").performClick()
        awaitText("Report sent")
        compose.onNodeWithContentDescription("Report message").assertDoesNotExist()
        assertEquals(2, requests.count { it == "GET /dialogs" })
        assertEquals(2, requests.count { it == "POST /dialogs/messages/12/claim" })
    }

    private fun showMessages(recipientId: Long? = null, respond: (String) -> Pair<Int, String>) {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val route = "${request.method} ${request.url.encodedPath}"
            requests.add(route)
            val (status, response) = respond(route)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture").body("""{"response":$response}""".toResponseBody()).build()
        }.build()
        account = AuthStorage(isolatedAuthContext("CommunityMessagesDialogTest"))
        account.saveSession("token", viewer.value)
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = account)
        compose.setContent {
            val profile = viewer.value
            val community = CommunityContext(
                repository, profile,
                onMessagesRead = { id, count -> receipts.add(id to count) },
                onCommentChanged = { _, _ -> },
            )
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalCommunity provides community,
            ) {
                YummyDroidTheme {
                    CommunityMessages(repository, profile.id, recipientId, "Peer") { error("Unexpected dismissal") }
                }
            }
        }
    }

    private fun returnToInbox() {
        compose.onNodeWithContentDescription("Refresh").pressDialogBack()
        compose.onNodeWithContentDescription("New conversation").assertHasClickAction()
    }

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
