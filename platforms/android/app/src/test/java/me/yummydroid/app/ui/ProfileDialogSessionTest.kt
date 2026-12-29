package me.yummydroid.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.SubscriptionInboxState
import me.yummydroid.app.R
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.localizedString
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class ProfileDialogSessionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val first = UserProfile(42, "Юки", "", unreadNotifications = 12, unreadMessages = 3)
    private var language = ContentLanguage.Russian
    private val viewer = mutableStateOf<UserProfile?>(first)
    private val destinations = mutableListOf<ProfileArea>()
    private val refreshes = mutableListOf<ProfileMenuEntry>()
    private var modalInput: ((InputAction) -> Boolean)? = null

    @Test
    fun subscriptionsStayClosedAfterSwitchingViewersAndReturning() {
        checkViewerSwitch(R.string.ui_subscriptions, R.string.ui_no_subscriptions, ProfileMenuEntry.Subscriptions)
    }

    @Test
    fun notificationsStayClosedAfterSwitchingViewersAndReturning() {
        checkViewerSwitch(R.string.ui_notifications, R.string.ui_no_notifications, ProfileMenuEntry.Notifications)
    }

    @Test
    fun guestCanChooseAnAccountWithoutPrivateOrLocalShortcuts() {
        viewer.value = null
        showProfile()
        node(R.string.profile_password_login).assertHasClickAction()
        node(R.string.ui_sign_in).assertDoesNotExist()
        node(R.string.saved_accounts_title).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(ProfileArea.Accounts), destinations) }
        assertLocalShortcutsAbsent()
        listOf(
            R.string.ui_library, R.string.ui_subscriptions, R.string.ui_notifications,
            R.string.community_messages, R.string.people_friends, R.string.edit_my_profile,
            R.string.change_password_title, R.string.ui_sign_out, R.string.tv_pairing_send, R.string.tv_pairing_receive,
        ).forEach { node(it).assertDoesNotExist() }
        compose.onNodeWithText("YummyID").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun televisionOnlyReceivesALoginWhenSignedOut() {
        viewer.value = null
        showProfile()
        node(R.string.tv_pairing_receive).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(ProfileArea.Pairing), destinations)
            viewer.value = first
        }
        node(R.string.tv_pairing_receive).assertDoesNotExist()
        node(R.string.tv_pairing_send).assertDoesNotExist()
        node(R.string.ui_library).assertHasClickAction()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun signedInPhoneRowsOpenTheirOwnAccountDestinations() {
        showProfile()
        captureMenu("phone-profile-menu")
        assertMenuLayout(columns = 2)
        val header = compose.onNode(hasText(first.nickname) and hasContentDescription(label(R.string.social_my_page)))
        header.assertHasClickAction().assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(listOf(ProfileArea.Me), destinations) }
        node(R.string.social_my_page).assertDoesNotExist()
        val routes = listOf(
            R.string.ui_library to ProfileArea.Library,
            R.string.community_messages to ProfileArea.Messages,
            R.string.people_friends to ProfileArea.Friends,
            R.string.edit_my_profile to ProfileArea.Edit,
            R.string.change_password_title to ProfileArea.Password,
            R.string.tv_pairing_send to ProfileArea.Pairing,
            R.string.saved_accounts_title to ProfileArea.Accounts,
        )
        routes.forEach { (label, _) -> node(label).performScrollTo().performClick() }
        compose.runOnIdle {
            assertEquals(listOf(ProfileArea.Me) + routes.map { it.second }, destinations)
            assertEquals(emptyList(), refreshes)
            assertNull(modalInput)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun accountCenterIsOneExternalActionWithNoViewerOrSessionInTheUrl() {
        showProfile()
        compose.onNodeWithText("YummyID").performScrollTo().assertHasClickAction()
        captureMenu("phone-profile-yummyid", "YummyID")
        compose.onNodeWithText("YummyID").performClick()
        compose.runOnIdle {
            val intent = org.robolectric.Shadows.shadowOf(compose.activity).nextStartedActivity
            assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
            assertEquals("https://auth.yummyid.me/account", intent.dataString)
            assertNull(intent.extras)
            assertTrue(destinations.isEmpty())
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun accountCenterOnTvOpensOnlyTheAccountQr() {
        showProfile()
        compose.onNodeWithText("YummyID").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(ProfileArea.YummyId), destinations)
            assertNull(org.robolectric.Shadows.shadowOf(compose.activity).nextStartedActivity)
        }
    }

    @Test
    fun remoteMovesAcrossShortcutsAndDownThroughTheWebsiteToAccountActions() {
        showProfile()
        compose.runOnIdle {
            val decor = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
        fun press(id: Int, key: Key) = node(id).assertIsFocused().performKeyInput { pressKey(key) }
        node(R.string.ui_subscriptions).performSemanticsAction(SemanticsActions.RequestFocus)
        press(R.string.ui_subscriptions, Key.DirectionRight)
        press(R.string.people_friends, Key.DirectionLeft)
        press(R.string.ui_subscriptions, Key.DirectionDown)
        press(R.string.ui_notifications, Key.DirectionRight)
        press(R.string.social_site_profile, Key.DirectionLeft)
        press(R.string.ui_notifications, Key.DirectionDown)
        node(R.string.edit_my_profile).assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w840dp-h720dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun wideMenuPairsShortcutsAndKeepsBadgesWithTheirActions() {
        showProfile()
        captureMenu("wide-profile-menu")
        assertMenuLayout(columns = 2)
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi", fontScale = 1.6f)
    fun largePhoneTextKeepsASingleColumnWithFullLabelsAndReachableActions() {
        showProfile()
        assertMenuLayout(columns = 1)
        node(R.string.ui_sign_out).performScrollTo().assertIsDisplayed().assertHasClickAction()
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi", fontScale = 1.4f)
    fun narrowUkrainianMenuStacksLongActions() {
        language = ContentLanguage.Ukrainian
        showProfile()
        assertMenuLayout(columns = 1)
        node(R.string.saved_accounts_title).performScrollTo().assertIsDisplayed().assertHasClickAction()
    }

    private fun assertLocalShortcutsAbsent() {
        for (label in listOf("Отложенные серии", "Сохранённые профили", "Сохранённые обсуждения")) {
            compose.onNodeWithText(label).assertDoesNotExist()
        }
    }

    private fun assertMenuLayout(columns: Int) {
        assertLocalShortcutsAbsent()
        val shortcuts = listOf(
            R.string.ui_library, R.string.ui_subscriptions,
            R.string.ui_notifications, R.string.community_messages, R.string.people_friends,
            R.string.social_site_profile,
        )
        fun checkedBounds(id: Int): DpRect {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label(id), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val text = layouts.single()
            val last = text.lineCount - 1
            assertEquals(label(id).length, text.getLineEnd(last), label(id))
            for (line in 0..last) {
                assertFalse(text.isLineEllipsized(line), label(id))
                assertTrue(text.getLineRight(line) <= text.size.width + 1f,
                    "${label(id)} line $line ends at ${text.getLineRight(line)} with width ${text.size.width}")
            }
            return node(id).assertHasClickAction().assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
        }
        val bounds = shortcuts.map(::checkedBounds)
        val rows = if (columns == 1) bounds.map { listOf(it) } else {
            val middle = (bounds.size + 1) / 2
            bounds.take(middle).mapIndexed { index, left -> listOfNotNull(left, bounds.getOrNull(middle + index)) }
        }
        rows.forEach { row ->
            assertTrue(row.all { it.top == row.first().top })
            assertTrue(row.zipWithNext().all { (left, right) -> left.right <= right.left })
            assertEquals(rows.first().take(row.size).map { it.left to it.right }, row.map { it.left to it.right })
        }
        assertTrue(rows.zipWithNext().all { (above, below) -> above.maxOf { it.bottom } <= below.minOf { it.top } })
        for ((id, count) in listOf(R.string.ui_notifications to "12", R.string.community_messages to "3")) {
            compose.onNode(hasText(label(id)) and hasText(count)).assertHasClickAction()
        }
        listOf(
            R.string.home_community, R.string.community_collections, R.string.people_search,
            R.string.reading_news, R.string.reading_reviews, R.string.community_bloggers,
        ).forEach { node(it).assertDoesNotExist() }
        val account = listOf(
            R.string.edit_my_profile, R.string.change_password_title,
            R.string.tv_pairing_send, R.string.saved_accounts_title, R.string.ui_sign_out,
        ).map(::checkedBounds)
        val center = compose.onNodeWithText("YummyID").assertHasClickAction().getUnclippedBoundsInRoot()
        assertTrue(account.take(2).maxOf { it.bottom } <= center.top)
        assertTrue(center.bottom <= account.drop(2).minOf { it.top })
        assertEquals(rows.first().first().left, center.left)
        assertEquals(rows.first().last().right, center.right)
        if (columns == 1) assertTrue(account.zipWithNext().all { (above, below) -> above.bottom <= below.top })
        assertTrue(bounds.maxOf { it.bottom } <= account.first().top)
        assertTrue(account.dropLast(1).maxOf { it.bottom } <= account.last().top)
    }

    private fun captureMenu(name: String, visibleLabel: String = first.nickname) {
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText(visibleLabel).assertIsDisplayed()
        val image = compose.runOnIdle {
            val dialog = ShadowDialog.getShownDialogs().filterIsInstance<ComponentDialog>().last { it.isShowing }
            val view = checkNotNull(dialog.window).decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        assertTrue((0 until image.height step 8).any { image.getPixel(image.width / 2, it) != 0 })
        val directory = File("build/reports/gui-audit").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun checkViewerSwitch(row: Int, emptyState: Int, child: ProfileMenuEntry) {
        showProfile()
        node(row).performScrollTo().performClick()
        node(emptyState).assertIsDisplayed()
        if (child == ProfileMenuEntry.Subscriptions) compose.assertCatalogPage(label(row))
        compose.runOnIdle {
            assertNotNull(modalInput)
            viewer.value = first.copy(unreadNotifications = 2)
        }
        node(emptyState).assertIsDisplayed()
        for (next in listOf(UserProfile(71, "Second viewer", ""), first)) {
            compose.runOnIdle { viewer.value = next }
            compose.onNodeWithText(next.nickname).assertIsDisplayed()
            node(R.string.ui_no_subscriptions).assertDoesNotExist()
            node(R.string.ui_no_notifications).assertDoesNotExist()
            compose.runOnIdle {
                assertNull(modalInput)
                assertEquals(listOf(child), refreshes)
            }
        }
    }

    private fun label(id: Int) = compose.activity.localizedString(id, language)
    private fun node(id: Int) = compose.onNodeWithText(label(id))

    private fun showProfile() {
        compose.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        val callbacks = ProfileDialogCallbacks(
            onOpenAnime = {}, onOpenAnimeTarget = {}, onUnsubscribeVideoSubscription = {},
            onRefreshVideoSubscriptions = { refreshes += ProfileMenuEntry.Subscriptions },
            onRefreshProfileNotifications = { refreshes += ProfileMenuEntry.Notifications },
            onMarkProfileNotificationRead = {}, onMarkAllProfileNotificationsRead = {}, onDeleteProfileNotification = {},
            onLogout = {}, onRegisterModalInputActionHandler = { modalInput = it }, onDismiss = {},
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides language,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                ClassicAuditTheme {
                    ProfileDialog(
                        state = ProfileDialogState(
                            auth = AuthUiState(profile = viewer.value),
                            siteBaseUrl = "https://example.invalid",
                            subscriptions = SubscriptionInboxState(),
                            notifications = LoadState.Ready(emptyList()),
                        ),
                        callbacks = callbacks,
                    ) { _, page, _, dismiss ->
                        androidx.compose.runtime.LaunchedEffect(page) {
                            destinations += checkNotNull(page.area)
                            dismiss()
                        }
                    }
                }
            }
        }
    }
}
