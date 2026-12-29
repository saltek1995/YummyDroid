package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.CachedProfileNotifications
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** These checks need actual Android window focus as a dialog opens above the activity. */
@RunWith(AndroidJUnit4::class)
class DialogRemoteInputTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun profileRowsKeepOneRemotePathAcrossBadgesDividersAndScrolling() {
        val profile = UserProfile(42, "Yuki", "", unreadNotifications = 12, unreadMessages = 3)
        val repository = YummyAnimeRepository(api = profileNavigationApi { error("Menu navigation must stay local") })
        show { ProfileNavigationFixture(repository, profile, ContentLanguage.English) }
        fun left(label: String) = compose.onNodeWithText(label).getUnclippedBoundsInRoot().left
        // Shortcut and account groups have different breakpoints. Shortcuts fill columns first.
        val pairedShortcuts = left("Library") != left("Messages")
        val pairedAccount = left("Edit profile") != left("Change password")
        val rows = buildList<List<String>> {
            fun addPair(first: String, second: String, paired: Boolean) {
                if (paired) add(listOf(first, second)) else {
                    add(listOf(first))
                    add(listOf(second))
                }
            }
            if (pairedShortcuts) {
                add(listOf("Library", "Messages"))
                add(listOf("Subscriptions", "Friends"))
                add(listOf("Notifications", "Profile on the website"))
            } else {
                listOf("Library", "Subscriptions", "Notifications", "Messages", "Friends", "Profile on the website")
                    .forEach { add(listOf(it)) }
            }
            addPair("Edit profile", "Change password", pairedAccount)
            add(listOf("YummyID"))
            if (compose.onAllNodesWithText("Scan QR").fetchSemanticsNodes().isNotEmpty()) {
                addPair("Scan QR", "Accounts on this device", pairedAccount)
                add(listOf("Sign out"))
            } else addPair("Accounts", "Sign out", pairedAccount)
        }
        fun press(label: String, key: Key) {
            val current = compose.onNode(isFocused()).fetchSemanticsNode()
            assertTrue("Expected $label before $key, focused ${current.config}",
                compose.onNodeWithText(label).fetchSemanticsNode().id == current.id)
            compose.onNodeWithText(label).assertIsDisplayed().performKeyInput { pressKey(key) }
        }
        compose.onNodeWithText("Library").performSemanticsAction(SemanticsActions.RequestFocus)
        rows.forEachIndexed { index, row ->
            if (row.size == 2) {
                press(row.first(), Key.DirectionRight)
                press(row.last(), Key.DirectionLeft)
            }
            if (index < rows.lastIndex) press(row.first(), Key.DirectionDown)
        }
        rows.asReversed().forEach { row -> press(row.first(), Key.DirectionUp) }
        compose.onNodeWithContentDescription("My profile").assertIsFocused().assertIsDisplayed()
        compose.onNodeWithText("Collections").assertDoesNotExist()
        compose.onNodeWithText("Community").assertDoesNotExist()
        for (removed in listOf("Watch later", "Saved profiles", "Saved discussions")) {
            compose.onNodeWithText(removed).assertDoesNotExist()
        }
        val shortcut = compose.onNodeWithText("Notifications")
        shortcut.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
        press("Notifications", Key.DirectionCenter)
        val panel = compose.onNode(hasDialogTitle("Notifications")).assertIsDisplayed()
        panel.pressDialogBack()
        panel.assertDoesNotExist()
        shortcut.assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun remoteMovesASectionAndKeepsFocusOnItUntilApplied() {
        var saved: AppSettings? = null
        var dismissed = false
        show { HomeSectionOrderDialog(AppSettings(), onSettingsChange = { saved = it }, onDismiss = { dismissed = true }) }
        move("Move Catalog down", steps = 3)
        compose.onNodeWithContentDescription("Move Catalog up").assertIsFocused()
        compose.runOnIdle { assertNull(saved) }
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle {
            assertEquals(listOf("History", "Schedule", "Downloads", "Catalog"), saved?.savedHomeSectionOrder(7))
            assertTrue(dismissed)
        }
    }

    @Test
    fun remoteMovesDetailsSectionAndSavesItForTheViewer() {
        var saved: AppSettings? = null
        var phone = false
        show {
            phone = usePhoneLayout()
            DetailsSectionOrderDialog(AppSettings(), onSettingsChange = { saved = it }, onDismiss = {})
        }
        val defaults = defaultDetailsSectionOrder
        val section = DetailsFocusBlock.Recommendations
        compose.onNodeWithText("Episodes").assertDoesNotExist()
        compose.onNodeWithText("Community").assertDoesNotExist()
        compose.onNodeWithText("Subscriptions").assertDoesNotExist()
        move("Move Similar up", steps = defaults.indexOf(section))
        compose.onNodeWithContentDescription("Move Similar down").assertIsFocused()
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle {
            assertEquals(listOf(section) + (defaults - section), saved?.detailsSectionOrder(7, phone))
            assertEquals(defaults, saved?.detailsSectionOrder(null, phone))
            assertEquals(defaults, saved?.detailsSectionOrder(7, !phone))
        }
    }

    @Test
    fun remoteCanChooseAnExampleAndBackReturnsToHelp() {
        show { HelpDialog { error("The guide must not close Help") } }
        val entry = compose.onNodeWithText("First steps")
        entry.performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Search").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        val filters = compose.onNodeWithText("Filters")
        filters.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        filters.assertIsSelected()
        compose.onNodeWithText("Expand Genres", substring = true).assertIsDisplayed()
        filters.pressDialogBack()
        filters.assertDoesNotExist()
        entry.assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun remoteOpensAndScrollsTheOfflineMessageThenReturnsToTheSameRow() {
        val first = SiteNotification(1, "Title 1", "Short text", "", "news", "", 0, 1, false)
        val body = (1..70).joinToString("\n") { "Message line $it" }
        val second = first.copy(id = 2, title = "Title 2", text = body)
        val saved = CachedProfileNotifications(7, 123, listOf(first, second))
        show { OfflineNotificationInbox(7, emptySet(), { saved }, { error("Closed inbox") }) }
        val row = compose.onNodeWithText("Title 2")
        row.performSemanticsAction(SemanticsActions.RequestFocus)
        row.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Title 1").assertDoesNotExist()
        val scroll = compose.onNode(hasScrollAction())
        scroll.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        val range = scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(compose.runOnIdle { range.value() > 0f })
        scroll.pressDialogBack()
        compose.onNodeWithText("Title 1").assertIsDisplayed()
        row.assertIsFocused().assertIsDisplayed()
    }

    private fun move(label: String, steps: Int) {
        val arrow = compose.onNodeWithContentDescription(label)
        arrow.performSemanticsAction(SemanticsActions.RequestFocus)
        repeat(steps) { arrow.assertIsFocused().performKeyInput { pressKey(Key.Enter) } }
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        lateinit var input: InputModeManager
        compose.setContent {
            input = LocalInputModeManager.current
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalViewerId provides 7L,
            ) { ShelfTheme(content) }
        }
        compose.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
    }
}
