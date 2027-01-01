package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.After
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@Config(qualifiers = "w412dp-h900dp-mdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
class CommentThreadRestorationTest : RobolectricComposeFixture() {
    private val viewer = UserProfile(42L, "Me", "")
    private val auth by lazy { GuiAuditSession.create(RuntimeEnvironment.getApplication()) }
    private val reads = CopyOnWriteArrayList<String>()
    private var dismissed by mutableStateOf(false)

    @After
    fun clearViewer() {
        auth.clear()
    }

    @Test
    fun replyRestoresTheDraftAndFocusAgainstTheReloadedRecipientAndBackUnwindsEachLevel() {
        val restoration = openReply()
        compose.onNode(hasSetTextAction()).performTextReplacement("A private reply")
        compose.onNodeWithContentDescription("Mark as spoiler").performClick()

        restoration.emulateSavedInstanceStateRestore()

        awaitText("Reply with a spoiler to Robin")
        compose.onNode(hasSetTextAction() and hasText("A private reply")).assertIsFocused()
        compose.onNodeWithContentDescription("Remove spoiler flag").assertExists()
        back()
        awaitText("Updated reply")
        node("A private reply").assertDoesNotExist()
        node("Replies · 1").assertDoesNotExist()
        back()
        awaitText("Replies · 1")
        node("Updated opening").assertExists()
        node("Updated reply").assertDoesNotExist()
        assertFalse(dismissed)
        back()
        assertTrue(dismissed)
        assertEquals(listOf(feed, children, feed, children), reads.toList())
    }

    @Test
    fun editRestoresOnTheFeedButADeleteConfirmationDoesNotReopen() {
        val restoration = openDirectory()
        node("Edit").performScrollTo().performClick()
        node("Save").assertExists()
        compose.onNode(hasSetTextAction()).performTextReplacement("Unsaved edit")

        restoration.emulateSavedInstanceStateRestore()

        awaitText("Save")
        compose.onNode(hasSetTextAction() and hasText("Unsaved edit")).assertIsFocused()
        back()
        node("Updated opening").assertExists()
        node("Delete").performScrollTo().performClick()
        node("Delete this comment?").assertExists()

        restoration.emulateSavedInstanceStateRestore()

        awaitText("Updated opening")
        node("Delete this comment?").assertDoesNotExist()
        node("Save").assertDoesNotExist()
        assertEquals(listOf(feed, feed, feed), reads.toList())
    }

    @Test
    fun removedRootLeavesTheReloadedDirectoryOpenWithoutRequestingStaleReplies() {
        val restoration = openReply(removeRoot = true)
        compose.onNode(hasSetTextAction()).performTextReplacement("For the missing thread")

        restoration.emulateSavedInstanceStateRestore()

        awaitText("Replacement comment")
        node("For the missing thread").assertDoesNotExist()
        node("Reply to Bob").assertDoesNotExist()
        assertEquals(listOf(feed, children, feed), reads.toList())
        back()
        assertTrue(dismissed)
    }

    @Test
    fun leavingWhileRepliesReloadPreventsTheEditorFromOpeningOverTheDirectory() {
        val release = CountDownLatch(1)
        val restoration = openDirectory {
            check(release.await(10, TimeUnit.SECONDS))
        }
        openThread()
        // The root also exists in the directory. Its ID alone must not reopen the editor there.
        compose.onAllNodesWithText("Reply")[0].performClick()
        awaitText("Reply to Me")
        try {
            restoration.emulateSavedInstanceStateRestore()
            compose.waitUntil(5_000) {
                // Apply the restored feed before waiting for its follow-up request.
                compose.waitForIdle()
                reads.count { it == children } == 2
            }
            back()
            awaitText("Replies · 1")
        } finally {
            release.countDown()
        }
        node("Reply to Me").assertDoesNotExist()
        node("Updated opening").assertExists()
        back()
        assertTrue(dismissed)
    }

    private fun openThread() {
        node("Replies · 1").performScrollTo().performClick()
        awaitText("First reply")
    }

    private fun openReply(removeRoot: Boolean = false): StateRestorationTester {
        val restoration = openDirectory(removeRoot)
        openThread()
        compose.onAllNodesWithText("Reply")[1].performScrollTo().performClick()
        awaitText("Reply to Bob")
        return restoration
    }

    private fun openDirectory(
        removeRoot: Boolean = false,
        beforeReloadingReplies: () -> Unit = {},
    ): StateRestorationTester {
        auth.saveSession("fixture", viewer)
        val api = profileNavigationApi { request ->
            assertEquals("GET", request.method)
            val path = request.url.encodedPath
            val reloaded = path in reads
            reads += path
            when (path) {
                feed -> directoryPage(reloaded, removeRoot)
                children -> {
                    if (reloaded) beforeReloadingReplies()
                    repliesPage(reloaded)
                }
                else -> error("Unexpected discussion request: $path")
            }
        }
        val repository = YummyAnimeRepository(api = api, authStorage = auth)
        val community = CommunityContext(repository, viewer) { _, _ -> error("Unexpected comment update") }
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalCommunity provides community,
                LocalClientInput provides remember { ClientInput().apply { navigationKeyUsed() } },
            ) {
                YummyDroidTheme {
                    if (!dismissed) CommentDirectory(73L) { dismissed = true }
                }
            }
        }
        awaitText("Opening")
        return restoration
    }

    private fun directoryPage(reloaded: Boolean, removeRoot: Boolean): String {
        if (reloaded && removeRoot) {
            return """{"comments":[{"id":11,"name":"Other","user_id":13,"text":"Replacement comment"}]}"""
        }
        val text = if (reloaded) "Updated opening" else "Opening"
        return """{"comments":[{"id":5,"name":"Me","user_id":42,"text":"$text","children_count":1}]}"""
    }

    private fun repliesPage(reloaded: Boolean): String {
        val author = if (reloaded) "Robin" else "Bob"
        val text = if (reloaded) "Updated reply" else "First reply"
        return """{"comments":[{"id":9,"name":"$author","user_id":8,"text":"$text"}]}"""
    }

    private fun node(text: String) = compose.onNodeWithText(text)

    private fun back() {
        compose.runOnIdle { pressDialogBack() }
        compose.waitForIdle()
    }

    private companion object {
        const val feed = "/comments/anime/73"
        const val children = "/comments/5/children"
    }
}
