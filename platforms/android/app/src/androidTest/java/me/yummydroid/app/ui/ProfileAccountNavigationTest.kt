package me.yummydroid.app.ui

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import me.yummydroid.app.R
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.isolatedAuthContext
import me.yummydroid.app.localizedString
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class ProfileAccountNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val language by lazy {
        val deviceLanguage = compose.activity.resources.configuration.locales[0].language
        ContentLanguage.entries.find { it.apiCode == deviceLanguage } ?: ContentLanguage.Russian
    }
    private val requests = CopyOnWriteArrayList<String>()

    @Test
    fun backReturnsToProfileFromAccountSectionsAndDiscardsAnUnsavedPrivacyChange() {
        val profile = UserProfile(42, "Yuki", "")
        val storage = AuthStorage(isolatedAuthContext("ProfileAccountNavigationTest"))
        storage.saveSession("fixture", profile)
        try {
            val repository = YummyAnimeRepository(api = offlineApi(), authStorage = storage)
            val uiLanguage = language
            compose.setContent { ProfileNavigationFixture(repository, profile, uiLanguage) }
            visit(R.string.ui_library, label(R.string.library_empty))
            visit(R.string.community_messages, label(R.string.messages_empty))
            visit(R.string.people_friends, label(R.string.people_empty))
            node(R.string.home_community).assertDoesNotExist()
            node(R.string.community_collections).assertDoesNotExist()
            visit(R.string.ui_notifications, label(R.string.ui_no_notifications))
            visit(R.string.social_my_page, PUBLIC_ABOUT) {
                node(R.string.profile_my_reviews).assertHasClickAction()
                node(R.string.profile_my_posts).assertHasClickAction()
                node(R.string.community_collections).assertDoesNotExist()
                // The profile menu is unmounted while viewing the public page.
                node(R.string.people_friends).assertDoesNotExist()
            }
            node(R.string.people_friends).assertHasClickAction()
            visit(R.string.edit_my_profile, label(R.string.profile_edit_list_visibility), discardAfterBack = true) {
                node(R.string.profile_edit_save).assertHasNoClickAction()
                node(R.string.profile_edit_only_me).performScrollTo().performClick()
                node(R.string.profile_edit_only_me).assertIsSelected()
                node(R.string.profile_edit_save).assertHasClickAction()
            }
            node(R.string.people_friends).assertHasClickAction()
            visit(R.string.edit_my_profile, label(R.string.profile_edit_list_visibility)) {
                node(R.string.profile_edit_friends).assertIsSelected()
                node(R.string.profile_edit_save).assertHasNoClickAction()
            }
            assertTrue(requests.any { it.startsWith("GET /users/42/lists") })
            assertTrue(requests.contains("GET /profile"))
            assertTrue(requests.all { it.startsWith("GET ") })
        } finally {
            storage.clear()
        }
    }

    @Test
    fun signedInCollectionsEntryReturnsWithoutOpeningTheProfile() {
        val profile = UserProfile(42, "Yuki", "")
        val storage = AuthStorage(isolatedAuthContext("ProfileAccountNavigationTest"))
        storage.saveSession("fixture", profile)
        try {
            val repository = YummyAnimeRepository(api = offlineApi(), authStorage = storage)
            val uiLanguage = language
            compose.setContent { ProfileNavigationFixture(repository, profile, uiLanguage, entry = ProfileArea.Collections) }
            val empty = label(R.string.collections_empty)
            compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodesWithText(empty).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(label(R.string.collection_create)).assertIsDisplayed()
            node(R.string.ui_library).assertDoesNotExist()
            backFromPage(R.string.community_collections)
            compose.onNodeWithText(empty).assertDoesNotExist()
            node(R.string.home_community).assertDoesNotExist()
            node(R.string.ui_library).assertDoesNotExist()
            assertTrue(requests.contains("GET /collection"))
        } finally {
            storage.clear()
        }
    }

    private fun label(id: Int) = compose.activity.localizedString(id, language)
    private fun node(id: Int) = if (id == R.string.social_my_page) {
        compose.onNodeWithContentDescription(label(id))
    } else compose.onNodeWithText(label(id))

    private fun visit(action: Int, expected: String, discardAfterBack: Boolean = false, inspect: () -> Unit = {}) {
        node(action).performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty()
        }
        val section = compose.onNodeWithText(expected)
        if (action == R.string.edit_my_profile) section.performScrollTo()
        section.assertIsDisplayed()
        inspect()
        if (action == R.string.ui_library) {
            backFromPage(action)
        } else {
            pressSectionBack(section.fetchSemanticsNode().root as ViewRootForTest, discardAfterBack)
        }
        if (discardAfterBack) {
            node(R.string.reading_discard_prompt).performScrollTo().assertIsDisplayed()
            node(R.string.reading_discard).performScrollTo().assertIsDisplayed().performClick()
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(expected).fetchSemanticsNodes().isEmpty()
        }
        node(action).performScrollTo().assertIsDisplayed()
    }

    private fun backFromPage(id: Int) {
        val title = label(id)
        val page = compose.assertCatalogPage(title)
        val root = page.fetchSemanticsNode().root as ViewRootForTest
        val focused = compose.runOnIdle {
            check(root.view.findViewTreeOnBackPressedDispatcherOwner() === compose.activity)
            root.view.hasWindowFocus()
        }
        fun visible() = compose.onAllNodes(hasDialogTitle(title)).fetchSemanticsNodes().isNotEmpty()
        if (focused) {
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(timeoutMillis = 5_000) {
                !visible() || compose.runOnIdle { !root.view.hasWindowFocus() }
            }
        }
        // The system confirmation for immersive mode can take focus before the key arrives.
        if (visible()) page.pressPageBack()
        page.assertDoesNotExist()
    }

    private fun pressSectionBack(root: ViewRootForTest, expectDiscard: Boolean) {
        val dialog = compose.runOnIdle { root.view.findViewTreeOnBackPressedDispatcherOwner() as ComponentDialog }
        dismissKeyboard(root, dialog)
        val sendDeviceBack = compose.runOnIdle { root.view.hasWindowFocus() }
        if (sendDeviceBack) {
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.runOnIdle { !dialog.isShowing || !root.view.hasWindowFocus() }
            }
            // The discard dialog takes focus while the editor stays open. A second Back would cancel it.
            if (expectDiscard) {
                val prompt = label(R.string.reading_discard_prompt)
                if (compose.onAllNodesWithText(prompt).fetchSemanticsNodes().isNotEmpty()) return
            }
        }
        // Android's immersive confirmation can take focus even between the focus check and key delivery.
        // Route Back to this dialog only if the device event could not reach its window.
        compose.runOnIdle {
            if (dialog.isShowing && (!sendDeviceBack || !root.view.hasWindowFocus())) {
                dialog.onBackPressedDispatcher.onBackPressed()
            }
        }
    }

    private fun dismissKeyboard(root: ViewRootForTest, dialog: ComponentDialog) {
        val ime = WindowInsetsCompat.Type.ime()
        fun keyboardVisible() = ViewCompat.getRootWindowInsets(root.view)?.isVisible(ime) == true
        compose.runOnIdle {
            if (keyboardVisible()) WindowCompat.getInsetsController(checkNotNull(dialog.window), root.view).hide(ime)
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.runOnIdle { !root.view.hasWindowFocus() || !keyboardVisible() }
        }
    }

    private fun offlineApi() = profileNavigationApi { request ->
        val path = request.url.encodedPath
        requests += "${request.method} $path"
        if (request.method != "GET") throw IOException("Unexpected mutation: ${request.method}")
        if (path == "/collection") {
            check(request.header("Authorization") == null && request.url.queryParameter("owner_id") == null)
        }
        if (path != "/users/id42" && path != "/collection" && request.header("Authorization") != "Bearer fixture") {
            throw IOException("Missing profile authentication")
        }
        profileResponse(path)
    }

    private fun profileResponse(path: String) = when {
        path.startsWith("/users/42/lists") || path == "/users/42/friends/friends" || path == "/collection" -> "[]"
        path == "/dialogs" -> """{"dialogs":[]}"""
        path == "/users/id42" -> """{"id":42,"nickname":"Yuki","about":"$PUBLIC_ABOUT"}"""
        path == "/profile" -> """{"id":42,"about":"$PUBLIC_ABOUT","lists_privacy":"friends"}"""
        else -> throw IOException("Missing profile fixture for $path")
    }

    private companion object {
        const val PUBLIC_ABOUT = "Offline profile description"
    }
}
