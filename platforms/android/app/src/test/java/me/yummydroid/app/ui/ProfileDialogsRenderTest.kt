package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.core.view.drawToBitmap
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.LoadState
import me.yummydroid.app.SubscriptionInboxState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.formatNotificationTimestamp
import me.yummydroid.app.siteNotification
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w320dp-h568dp-mdpi")
class ProfileDialogsRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val notices = listOf(
        siteNotification(1, "Тихий город", "Вышла новая серия", dateSeconds = 1_798_500_000),
        siteNotification(2, "Сад воспоминаний", "Доступна третья серия", dateSeconds = 1_798_400_000, viewed = true),
    )
    private val deleteHandler: (Long, Set<Long>, (Set<Long>) -> Unit) -> Unit = { _, _, _ -> error("Unexpected deletion") }

    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    fun compactProfileCountsKeepClearOfLabels() =
        checkProfileAndNotifications("compact-phone", InterfaceMode.Phone)

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi", fontScale = 1.6f)
    fun narrowProfileCountsAndNotificationsScaleWithText() =
        checkProfileAndNotifications("large-text-phone", InterfaceMode.Phone)

    @Test
    @Config(qualifiers = "w840dp-h720dp-land-mdpi")
    fun tabletProfileCountsStayWithTheirRows() =
        checkProfileAndNotifications("tablet", InterfaceMode.Automatic)

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun televisionProfileCountsStayWithTheirRows() =
        checkProfileAndNotifications("tv", InterfaceMode.Television)

    private fun checkProfileAndNotifications(prefix: String, mode: InterfaceMode) {
        val state = ProfileDialogState(
            auth = AuthUiState(profile = UserProfile(42, "Юки", "", unreadNotifications = 127, unreadMessages = 12)),
            siteBaseUrl = "https://example.invalid",
            subscriptions = SubscriptionInboxState(),
            notifications = LoadState.Ready(notices),
        )
        val callbacks = ProfileDialogCallbacks(
            onOpenAnime = {}, onOpenAnimeTarget = {},
            onUnsubscribeVideoSubscription = {}, onRefreshVideoSubscriptions = {}, onRefreshProfileNotifications = {},
            onMarkProfileNotificationRead = {}, onMarkAllProfileNotificationsRead = {}, onDeleteProfileNotification = {},
            onLogout = {}, onRegisterModalInputActionHandler = {}, onDismiss = {},
        )
        show(mode) {
            CompositionLocalProvider(LocalDeleteProfileNotifications provides deleteHandler) {
                ProfileDialog(state, callbacks) { _, _, _, _ -> error("Unexpected child page") }
            }
        }
        compose.captureDialog("$prefix-profile-menu")
        for ((label, count) in listOf("Уведомления" to "99+", "Сообщения" to "12")) {
            val row = compose.onNode(hasText(label) and hasText(count)).assertHasClickAction().performScrollTo()
            val title = compose.onNodeWithText(label, useUnmergedTree = true)
            val badge = compose.onNodeWithText(count, useUnmergedTree = true)
            assertRow(title, badge)
            val bounds = row.getUnclippedBoundsInRoot()
            val counter = badge.getUnclippedBoundsInRoot()
            assertTrue(counter.right <= bounds.right && counter.top >= bounds.top && counter.bottom <= bounds.bottom)
            for (node in listOf(title, badge)) {
                val layouts = mutableListOf<TextLayoutResult>()
                node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val layout = layouts.single()
                val text = layout.layoutInput.text
                val last = layout.lineCount - 1
                val geometry = "$prefix · $text · ${layout.size} · ${layout.getLineRight(last)} × ${layout.getLineBottom(last)}"
                assertEquals(text.length, layout.getLineEnd(last), geometry)
                assertTrue(layout.getLineBottom(last) <= layout.size.height + 1f, geometry)
                for (line in 0..last) {
                    assertTrue(!layout.isLineEllipsized(line), geometry)
                    assertTrue(layout.getLineRight(line) - layout.getLineLeft(line) <= layout.size.width + 1f, geometry)
                }
                if (prefix == "compact-phone") assertEquals(1, layout.lineCount, geometry)
            }
        }
        val notifications = compose.onNodeWithText("Уведомления")
        notifications.performScrollTo().performClick()
        compose.onNodeWithText("Тихий город").assertIsDisplayed()
        assertNotificationHeader(wrap = prefix == "large-text-phone")
        compose.captureDialog("$prefix-profile-notifications")
        compose.runOnIdle { pressDialogBack() }
        compose.onNodeWithText("Тихий город").assertDoesNotExist()
        notifications.assertIsDisplayed().assertHasClickAction()
    }

    private fun assertNotificationHeader(wrap: Boolean) {
        val timestamp = formatNotificationTimestamp(notices.first().dateSeconds)
        val header = compose.onNodeWithText(timestamp, substring = true, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        header.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val text = layout.layoutInput.text.text
        assertTrue(text.endsWith("Новые серии"), text)
        assertEquals(wrap, layout.lineCount > 1, text)
        val geometry = "$text · ${layout.size} · ${layout.multiParagraph.width} × ${layout.multiParagraph.height}"
        assertTrue(!layout.hasVisualOverflow, geometry)
        assertTrue((0 until layout.lineCount).none(layout::isLineEllipsized), geometry)
        assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1), geometry)
        val title = compose.onNodeWithText("Тихий город", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val bounds = header.getUnclippedBoundsInRoot()
        assertTrue(bounds.bottom <= title.top && bounds.right <= action("Прочитано").getUnclippedBoundsInRoot().left)
    }

    @Test
    fun notificationActionsShareOneRowAboveTheList() {
        show {
            CompositionLocalProvider(LocalDeleteProfileNotifications provides deleteHandler) {
                ProfileNotificationsDialog(
                    LoadState.Ready(notices), {}, {}, {}, {}, {}, {}, profileId = 42L,
                )
            }
        }
        compose.captureDialog("phone-profile-notifications")
        assertNotificationHeader(wrap = true)
        val mark = compose.onNodeWithText("Прочитать все").assertHasClickAction()
        assertRow(mark, action("Выбрать уведомления"), action("Категории уведомлений"), action("Обновить"))
        val first = compose.onNodeWithText("Тихий город").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(mark.getUnclippedBoundsInRoot().bottom <= first.top)
        val title = compose.onNodeWithText("Тихий город", useUnmergedTree = true)
        val read = action("Прочитано")
        val remove = compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Удалить"))[0].assertHasClickAction()
        assertRow(title, read, remove)
        for (button in listOf(read, remove)) {
            val bounds = button.getUnclippedBoundsInRoot()
            assertTrue(bounds.right - bounds.left >= 48.dp && bounds.bottom - bounds.top >= 48.dp, "Small target $bounds")
        }
        assertTrue(first.bottom - first.top <= 100.dp, "Unexpected notification height $first")
    }

    @Test
    fun emptySubscriptionsKeepRefreshBesideTheStatus() =
        checkEmptySubscriptions(AppAppearance.Classic, "phone-subscriptions-empty-classic")

    @Test
    fun emptySubscriptionsKeepRefreshBesideTheStatusInLightTheme() =
        checkEmptySubscriptions(AppAppearance.Light, "phone-subscriptions-empty-light")

    private fun checkEmptySubscriptions(appearance: AppAppearance, capture: String) {
        val state = YummyDroidUiState(
            auth = AuthUiState(profile = UserProfile(42, "Юки", "")),
            featured = LoadState.Ready(emptyList()),
            settings = AppSettings(interfaceMode = InterfaceMode.Phone, appearance = appearance),
        )
        var handler: ((InputActionEvent) -> Boolean)? = null
        val actions = noOpActions(
            register = { handler = it },
            repository = YummyAnimeRepository(api = profileNavigationApi { error("Unexpected request in subscriptions") }),
        )
        compose.setContent { YummyDroidTheme { YummyDroidApp(state, false, false, 0, actions) } }
        action("Профиль").performClick()
        compose.onNodeWithText("Подписки").performScrollTo().performClick()
        val page = compose.assertCatalogPage("Подписки")
        compose.onNodeWithContentDescription("Назад").assertDoesNotExist()
        action("Каталог")
        compose.captureCatalogPage(capture)
        val status = compose.onNodeWithText("Подписок нет")
        val refresh = action("Обновить")
        assertRow(status, refresh)
        val bounds = page.getUnclippedBoundsInRoot()
        assertEquals(compose.onRoot().getUnclippedBoundsInRoot(), bounds)
        val button = refresh.getUnclippedBoundsInRoot()
        assertTrue(button.bottom - bounds.top <= 120.dp, "Empty state should stay near the top: $button")
        val label = status.fetchSemanticsNode().boundsInWindow
        val image = compose.runOnIdle { compose.activity.window.decorView.drawToBitmap() }
        try {
            val background = image.getPixel(0, label.center.y.toInt())
            assertEquals(appearance == AppAppearance.Light, ColorUtils.calculateLuminance(background) > 0.5, capture)
            val readable = (label.top.toInt() until label.bottom.toInt()).sumOf { y ->
                (label.left.toInt() until label.right.toInt()).count { x ->
                    ColorUtils.calculateContrast(image.getPixel(x, y), background) >= 4.5
                }
            }
            assertTrue(readable >= label.width, "$capture has only $readable high-contrast text pixels")
        } finally {
            image.recycle()
        }
        refresh.performClick()
        status.assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(checkNotNull(handler)(InputActionEvent(InputAction.Back, followsPointerInput = true)))
        }
        page.assertDoesNotExist()
        compose.onNode(hasDialogTitle("Профиль")).assertIsDisplayed()
        compose.onNodeWithText("Подписки").assertIsDisplayed().assertHasClickAction()
    }

    @Test
    fun singleSubscriptionResizesItsPosterAndKeepsUnsubscribeSeparate() {
        val subscription = VideoSubscription(7L, "Тихий город", "", "CVH", "AniLibria")
        val size = mutableStateOf(PosterCardSize.Compact)
        var opened: Long? = null
        var removed: VideoSubscription? = null
        show {
            CompositionLocalProvider(LocalPosterCardSize provides size.value) {
                ProfileSubscriptionsDialog(
                    SubscriptionInboxState(LoadState.Ready(listOf(subscription))), { opened = it }, { removed = it }, {}, {},
                )
            }
        }
        val unsubscribe = compose.onNodeWithText("Отписаться")
        fun posterWidth() = compose.onNodeWithText(subscription.title).assertIsDisplayed().assertHasClickAction()
            .getUnclippedBoundsInRoot().let { bounds ->
                val width = bounds.right - bounds.left
                assertEquals(width.value * 1.5f, (bounds.bottom - bounds.top).value, 1f)
                val button = unsubscribe.assertHasClickAction().getUnclippedBoundsInRoot()
                assertTrue(button.top >= bounds.bottom, "Unsubscribe overlaps the poster")
                assertEquals(bounds.left, button.left)
                assertEquals(bounds.right, button.right)
                width
            }
        compose.assertCatalogPage("Подписки")
        val compact = posterWidth()
        compose.runOnIdle { size.value = PosterCardSize.Standard }
        val standard = posterWidth()
        assertTrue(standard > compact)
        compose.runOnIdle { size.value = PosterCardSize.Large }
        assertTrue(posterWidth() > standard)
        compose.onNodeWithText("AniLibria • CVH").assertIsDisplayed()
        unsubscribe.assertIsDisplayed().performClick()
        compose.onNode(isDialog()).assertExists()
        compose.runOnIdle {
            assertEquals(null, opened)
            assertEquals(null, removed)
        }
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText(subscription.title).performClick()
        compose.runOnIdle {
            assertEquals(subscription.animeId, opened)
            assertEquals(null, removed)
        }
    }

    @Test
    fun inboxRetryStaysCompactAndNewConversationOpensInlineSearch() {
        // A missing session exercises the retry state. Only the public search can issue a request.
        val repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            check(request.url.encodedPath == "/users")
            """{"items":[{"id":7,"nickname":"Алиса"},{"id":8,"nickname":"Алина"}]}"""
        })
        show { CommunityMessages(repository, 42L, null, "") {} }
        val failure = awaitText("Не удалось загрузить переписку.")
        compose.captureDialog("phone-profile-inbox")
        val start = action("Новый диалог")
        assertRow(start, action("Обновить"))
        val panel = assertRetryRow(failure, "Сообщения")
        assertTrue(panel.bottom - panel.top <= 180.dp, "Unexpected inbox height $panel")
        start.performClick()
        val field = compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Обновить").assertDoesNotExist()
        field.performTextInput("Али")
        val first = awaitText("Алиса")
        compose.captureDialog("phone-profile-search")
        val search = field.getUnclippedBoundsInRoot()
        val refresh = action("Обновить").getUnclippedBoundsInRoot()
        assertTrue(refresh.top >= search.top && refresh.bottom <= search.bottom)
        assertTrue(search.bottom <= first.getUnclippedBoundsInRoot().top)
    }

    @Test
    fun friendListPickerLeavesRoomForResultsAndOpensEveryGroup() {
        val repository = YummyAnimeRepository(api = profileNavigationApi { error("Unexpected request") })
        show { CommunityPeople(repository, 42L, null, friends = true) {} }
        val failure = awaitText("Не удалось загрузить данные")
        val picker = compose.onNodeWithText("Друзья").assertHasClickAction()
        assertRow(picker, action("Обновить"))
        assertTrue(picker.getUnclippedBoundsInRoot().bottom <= failure.getUnclippedBoundsInRoot().top)
        assertRetryRow(failure, "Друзья")
        compose.captureDialog("phone-profile-friends")
        picker.performClick()
        val groups = listOf("Входящие заявки", "Исходящие заявки", "Подписчики", "Подписки")
            .map { compose.onNodeWithText(it).assertIsDisplayed().assertHasClickAction() }
        compose.captureDialog("phone-profile-friend-lists")
        groups[1].performClick()
        assertRow(compose.onNodeWithText("Исходящие заявки"), action("Обновить"))
    }

    private fun show(mode: InterfaceMode = InterfaceMode.Phone, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalInterfaceMode provides mode,
                LocalUiLanguage provides ContentLanguage.Russian,
            ) {
                YummyDroidTheme { AppAppearanceTheme(AppAppearance.Classic) { content() } }
            }
        }
    }

    private fun action(label: String) = compose.onNodeWithContentDescription(label).assertIsDisplayed().assertHasClickAction()

    private fun assertRetryRow(failure: SemanticsNodeInteraction, title: String): DpRect {
        val retry = compose.onNodeWithText("Повторить").assertHasClickAction()
        assertRow(failure, retry)
        val bounds = retry.getUnclippedBoundsInRoot()
        assertTrue(bounds.right - bounds.left >= 48.dp && bounds.bottom - bounds.top >= 48.dp, "Small target $bounds")
        val panel = compose.onNode(hasDialogTitle(title)).getUnclippedBoundsInRoot()
        assertEquals(failure.getUnclippedBoundsInRoot().left - panel.left, panel.right - bounds.right)
        return panel
    }

    private fun awaitText(text: String): SemanticsNodeInteraction {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun assertRow(vararg nodes: SemanticsNodeInteraction) {
        val bounds = nodes.map { it.assertIsDisplayed().getUnclippedBoundsInRoot() }
        assertTrue(bounds.maxOf { it.top } < bounds.minOf { it.bottom }, "Expected one row, got $bounds")
        assertTrue(bounds.zipWithNext().all { (left, right) -> left.right <= right.left }, "Overlapping controls $bounds")
    }
}
