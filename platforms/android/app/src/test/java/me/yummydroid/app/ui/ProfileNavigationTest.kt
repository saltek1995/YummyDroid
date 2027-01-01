package me.yummydroid.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.IOException
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.AppRoute
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.screenPath
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.localizedString
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "ru-rRU-w360dp-h800dp-mdpi")
class ProfileNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun onlyBackRestoresTheDirectoryWhenOpeningProfileFromAnAnime() {
        val modal = YummyDroidAppModalState().apply { showProfile(SiteMenuAction.Users.publicArea) }
        val repository = YummyAnimeRepository(api = offlineApi())
        val origin = YummyDroidUiState()
        val title = origin.copy(route = AppRoute.Details(13), navigationBackStack = origin.screenPath().push(true))
        compose.setContent {
            ProfileNavigationFixture(repository, null, ContentLanguage.Russian, modal = modal)
        }
        pane(R.string.people_search).assertIsDisplayed()
        compose.runOnIdle { modal.openSubscribedAnime(origin, 13) }
        pane(R.string.people_search).assertDoesNotExist()
        compose.runOnIdle { assertTrue(modal.returnToSubscriptions(title) {}) }
        pane(R.string.people_search).assertIsDisplayed()
        compose.runOnIdle { modal.openSubscribedAnime(origin, 13) }
        pane(R.string.people_search).assertDoesNotExist()
        compose.runOnIdle { modal.openProfile() }
        pane(R.string.people_search).assertDoesNotExist()
        node(R.string.saved_accounts_title).assertHasClickAction()
    }

    @Test
    fun readerCanInspectTheAuthorAndReturnToTheSameDiscussion() {
        val root = openGuestDiscussion()
        awaitText("Сора")
        compose.onNodeWithText("О развязке").assertDoesNotExist()
        captureProfile("phone-comment-thread")
        compose.onNodeWithContentDescription(label(R.string.social_author) + " · Мика").performClick()
        awaitText("Люблю старую анимацию и истории о космосе.")
        captureProfile("phone-public-profile")
        node(R.string.people_friends).performClick()
        awaitText("Юки")
        compose.onNodeWithContentDescription(label(R.string.ui_back)).assertDoesNotExist()
        compose.onNodeWithText("Юки").performClick()
        awaitText("Смотрю аниме с друзьями.")
        compose.onNodeWithContentDescription(label(R.string.ui_back)).assertDoesNotExist()
        back()
        awaitText("Друзья · Мика")
        compose.onNodeWithText("Юки").assertHasClickAction()
        back()
        awaitText("Люблю старую анимацию и истории о космосе.")
        node(R.string.people_stats).performClick()
        awaitText("Фантастика")
        captureProfile("phone-watch-stats")
        back()
        node(R.string.community_collections).performClick()
        awaitText("За пределами Земли")
        val collections = compose.assertCatalogPage("${label(R.string.community_collections)} · Мика")
        pressPageBack()
        collections.assertDoesNotExist()
        awaitText("Люблю старую анимацию и истории о космосе.")
        for ((title, empty) in listOf(
            R.string.reading_reviews to R.string.reading_user_empty,
            R.string.profile_posts to R.string.reading_empty_posts,
        )) {
            tapProfileAction(title)
            awaitText(label(empty))
            assertSectionPage(title)
            pressPageBack()
            node(empty).assertDoesNotExist()
            awaitText("Люблю старую анимацию и истории о космосе.")
        }
        back()
        awaitText("Сора")
        compose.onNodeWithText(root.text).assertIsDisplayed()
        compose.onNodeWithText("О развязке").assertDoesNotExist()
        node(R.string.social_spoiler).performClick()
        compose.onNodeWithText("О развязке").assertIsDisplayed()
    }

    private fun openGuestDiscussion(): AnimeComment {
        val guest = CommunityContext(YummyAnimeRepository(api = discussionApi()), null) { _, _ -> error("Guest write") }
        val root = AnimeComment(9, 7, "Мика", "", "Заметили, как меняется звёздное небо в заставке?", 0, 18, 1, 1)
        compose.setContent {
            val pages = remember { CatalogNavigation(YummyDroidAppModalState()).apply { owner = AppScreenKey.Home } }
            val retained = rememberSaveableStateHolder()
            CompositionLocalProvider(
                LocalCatalogNavigation provides pages,
                LocalCommunity provides guest,
                LocalOpenCommunityAnime provides { _: Long -> error("Unexpected navigation") },
                LocalUiLanguage provides ContentLanguage.Russian,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                CatalogTestSurface {
                    val page = pages.pageFor(pages.owner)
                    if (page == null) {
                        retained.SaveableStateProvider("discussion") {
                            CommentThreadDialog(guest, 17, root, { error("Guest write") }, { error("Lost discussion") })
                        }
                    } else {
                        val owner = checkNotNull(page.id)
                        check(owner == 7L)
                        val dismiss = { pages.close(page) { error("Unexpected menu") } }
                        when (page.target) {
                            CatalogTarget.UserCollections -> UserCollections(
                                guest.repository, owner, { error("Unexpected navigation") }, dismiss,
                            )
                            CatalogTarget.News, CatalogTarget.Reviews -> ReadingBrowser(
                                guest.repository, news = page.target == CatalogTarget.News,
                                ownerId = owner, onDismiss = dismiss,
                            )
                            else -> error("Unexpected author page: ${page.target}")
                        }
                    }
                }
            }
        }
        return root
    }

    private fun discussionApi() = profileNavigationApi { request ->
        check(request.method == "GET" && request.header("Authorization") == null)
        when (request.url.encodedPath) {
            "/comments/9/children" -> """{"comments":[
                {"id":10,"user_id":0,"name":"Сора","text":"[spoiler]О развязке[/spoiler]","likes":2}
            ]}"""
            "/users/id7" -> """{"id":7,"nickname":"Мика","about":"Люблю старую анимацию и истории о космосе."}"""
            "/users/7/friends/friends" -> """[{"id":8,"nickname":"Юки"}]"""
            "/users/id8" -> """{"id":8,"nickname":"Юки","about":"Смотрю аниме с друзьями."}"""
            "/users/7/stats/genres" -> """[
                {"title":"Приключения","count":44},{"title":"Фантастика","count":35},
                {"title":"Драма","count":21},{"title":"Музыка","count":12}
            ]"""
            "/users/7/reviews" -> "[]"
            "/posts" -> {
                check(request.url.queryParameter("user_id") == "7")
                "[]"
            }
            "/collection" -> {
                check(request.url.queryParameter("owner_id") == "7")
                """[{"id":5,"title":"За пределами Земли","owner":{"id":7,"nickname":"Мика"},"public":true}]"""
            }
            else -> throw IOException("Unexpected path")
        }
    }

    @Test
    fun guestCanChooseAnAccountWithoutPublicOrPrivateShortcuts() {
        openProfile(null)
        node(R.string.ui_you_are_not_signed_in).assertIsDisplayed()
        node(R.string.profile_password_login).assertIsDisplayed()
        listOf(
            R.string.ui_library, R.string.community_messages,
            R.string.people_friends, R.string.social_my_page, R.string.edit_my_profile, R.string.ui_sign_out,
        ).forEach { node(it).assertDoesNotExist() }

        assertPublicShortcutsAbsent()
        node(R.string.saved_accounts_title).assertIsDisplayed().assertHasClickAction()
        back()
        node(R.string.profile_password_login).assertDoesNotExist()
    }

    @Test
    fun guestNewsEntryReturnsFromArticleToNewsThenCloses() {
        openProfile(null, entry = ProfileArea.News)
        awaitText(HEADLINE)
        assertSectionPage(R.string.reading_news)
        node(R.string.reading_reviews).assertDoesNotExist()
        assertProfileClosed()
        compose.onNodeWithText(HEADLINE).performClick()
        awaitText(ARTICLE)
        assertSectionPage(R.string.reading_article)
        pressPageBack()
        compose.onNodeWithText(ARTICLE).assertDoesNotExist()
        assertSectionPage(R.string.reading_news)
        compose.onNodeWithText(HEADLINE).assertIsDisplayed()
        pressPageBack()
        compose.onNodeWithText(HEADLINE).assertDoesNotExist()
        node(R.string.reading_news).assertDoesNotExist()
        assertProfileClosed()
    }

    @Test
    fun signedInProfileOpensNotificationsAndReturnsToTheAccountActions() {
        val profile = UserProfile(
            id = 42, nickname = "Юки", avatarUrl = "", about = "Собираю коллекцию любимых сериалов",
            unreadMessages = 3, unreadNotifications = 5,
        )
        openProfile(profile)
        compose.onNodeWithText(profile.nickname).assertIsDisplayed()
        node(R.string.profile_password_login).assertDoesNotExist()
        compose.onNodeWithText("3").assertIsDisplayed()
        compose.onNodeWithText("5").assertIsDisplayed()
        assertCompactProfile()
        compose.onNodeWithContentDescription(label(R.string.social_my_page)).assertHasClickAction().assertIsDisplayed()
        captureProfile()

        listOf(
            R.string.ui_library, R.string.community_messages, R.string.people_friends,
            R.string.edit_my_profile,
        ).forEach { node(it).assertExists() }
        visit(R.string.ui_notifications, R.string.ui_no_notifications)
        node(R.string.ui_sign_out).performScrollTo().assertIsDisplayed()
        back()
        node(R.string.ui_sign_out).assertDoesNotExist()
    }

    @Test
    fun lightProfileKeepsAccountActionsAccessible() {
        val repository = YummyAnimeRepository(api = offlineApi())
        compose.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        compose.setContent {
            ProfileNavigationFixture(
                repository, UserProfile(42, "Юки", "", about = "Собираю коллекцию любимых сериалов",
                    unreadMessages = 3, unreadNotifications = 5),
                ContentLanguage.Russian, appearance = AppAppearance.Light,
            )
        }
        compose.mainClock.advanceTimeBy(600)
        node(R.string.community_messages).assertIsDisplayed()
        assertCompactProfile()
        captureProfile("phone-profile-light")
        visit(R.string.ui_notifications, R.string.ui_no_notifications)
    }

    @Test
    fun signedInReviewsEntryOpensOnlyReviewsWithoutOpeningTheAccount() {
        openProfile(UserProfile(42, "Юки", "", unreadMessages = 3), entry = ProfileArea.Reviews)
        awaitText(REVIEW_TITLE)
        assertSectionPage(R.string.reading_reviews)
        node(R.string.reading_news).assertDoesNotExist()
        compose.onNodeWithText(HEADLINE).assertDoesNotExist()
        assertProfileClosed()
        compose.onNodeWithText("3").assertDoesNotExist()
        captureProfile("phone-reviews", page = true)
        pressPageBack()
        node(R.string.reading_reviews).assertDoesNotExist()
        compose.onNodeWithText(REVIEW_TITLE).assertDoesNotExist()
        assertProfileClosed()
    }

    @Test
    fun guestCollectionsEntryHasNoCreateActionAndClosesDirectly() {
        openProfile(null, entry = ProfileArea.Collections)
        awaitText(label(R.string.collections_empty))
        compose.onNodeWithContentDescription(label(R.string.collection_create)).assertDoesNotExist()
        assertProfileClosed()
        backFromPage(R.string.community_collections)
        node(R.string.collections_empty).assertDoesNotExist()
        assertProfileClosed()
    }

    @Test
    fun guestPeopleEntryClosesDirectly() {
        openProfile(null, entry = ProfileArea.People)
        awaitText(label(R.string.people_search_hint))
        assertProfileClosed()
        back()
        node(R.string.people_search_hint).assertDoesNotExist()
        assertProfileClosed()
    }

    @Test
    fun guestBloggersEntryClosesDirectly() {
        openProfile(null, entry = ProfileArea.Bloggers)
        awaitText(label(R.string.bloggers_empty))
        assertSectionPage(R.string.community_bloggers)
        assertProfileClosed()
        pressPageBack()
        node(R.string.bloggers_empty).assertDoesNotExist()
        node(R.string.community_bloggers).assertDoesNotExist()
        assertProfileClosed()
    }

    private fun assertProfileClosed() {
        pane(R.string.home_community).assertDoesNotExist()
        listOf(
            R.string.profile_password_login, R.string.ui_sign_out, R.string.community_messages,
            R.string.people_friends, R.string.saved_accounts_title,
        ).forEach { node(it).assertDoesNotExist() }
    }

    private fun assertPublicShortcutsAbsent() {
        listOf(
            R.string.home_community, R.string.community_collections, R.string.people_search,
            R.string.reading_news, R.string.reading_reviews, R.string.community_bloggers,
        ).forEach { node(it).assertDoesNotExist() }
    }

    @Test
    fun offlineGuestCanDismissTheSignedOutNoticeWithoutCallingTheSite() {
        val repository = YummyAnimeRepository(api = profileNavigationApi { error("Offline guest made a request") })
        compose.setContent {
            ProfileNavigationFixture(repository, null, ContentLanguage.Russian, offline = true)
        }
        pane(R.string.ui_available_offline).assertIsDisplayed()
        node(R.string.ui_you_are_not_signed_in).assertIsDisplayed()
        node(R.string.profile_password_login).assertDoesNotExist()
        node(R.string.ui_library).assertDoesNotExist()
        node(R.string.ui_notifications).assertDoesNotExist()
        back()
        pane(R.string.ui_available_offline).assertDoesNotExist()
    }

    @Test
    fun signedInViewerCanOpenCachedNotificationsAndLibraryOfflineWithoutCallingTheSite() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val repository = YummyAnimeRepository(api = profileNavigationApi {
            calls.incrementAndGet()
            throw IOException("Offline fixture")
        })
        compose.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        compose.setContent {
            ProfileNavigationFixture(repository, UserProfile(42, "Юки", ""), ContentLanguage.Russian, offline = true)
        }
        compose.waitForIdle()
        pane(R.string.ui_available_offline).assertIsDisplayed()
        assertPublicShortcutsAbsent()
        node(R.string.ui_library).assertIsDisplayed()
        node(R.string.ui_notifications).assertIsDisplayed()
        node(R.string.community_messages).assertDoesNotExist()
        node(R.string.profile_password_login).assertDoesNotExist()
        captureProfile("phone-profile-offline")
        visit(R.string.ui_notifications, R.string.notification_cache_missing)
        tapProfileAction(R.string.ui_library)
        backFromPage(R.string.ui_library)
        pane(R.string.ui_available_offline).assertIsDisplayed()
        tapProfileAction(R.string.ui_sign_out)
        pane(R.string.sign_out_confirm_title).assertIsDisplayed()
        val question = label(R.string.sign_out_confirm_title)
        compose.onNodeWithText("$question ${label(R.string.sign_out_confirm_message)}").assertIsDisplayed()
        node(R.string.ui_cancel).performClick()
        pane(R.string.sign_out_confirm_title).assertDoesNotExist()
        pane(R.string.ui_available_offline).assertIsDisplayed()
        assertTrue(calls.get() == 0)
    }

    private fun assertCompactProfile() {
        assertPublicShortcutsAbsent()
        val pairs = listOf(
            R.string.ui_library to R.string.community_messages,
            R.string.ui_subscriptions to R.string.people_friends,
            R.string.ui_notifications to R.string.social_site_profile,
        )
        fun bounds(id: Int) = node(id).assertHasClickAction().getUnclippedBoundsInRoot()
        fun textBounds(id: Int) = compose.onNodeWithText(label(id), useUnmergedTree = true).getUnclippedBoundsInRoot()
        val rows = pairs.map { (left, right) -> bounds(left) to bounds(right) }
        for ((left, right) in rows) {
            assertTrue(left.bottom - left.top >= 48.dp && right.bottom - right.top >= 48.dp)
            assertTrue(maxOf(left.top, right.top) < minOf(left.bottom, right.bottom))
            assertTrue(left.right <= right.left)
            assertEquals(rows.first().first.left, left.left)
            assertEquals(rows.first().second.right, right.right)
        }
        assertTrue(rows.zipWithNext().all { (above, below) ->
            maxOf(above.first.bottom, above.second.bottom) <= minOf(below.first.top, below.second.top)
        })
        val labels = pairs.map { (left, right) -> textBounds(left) to textBounds(right) }
        assertTrue(labels.all { it.first.left == labels.first().first.left && it.second.left == labels.first().second.left })
        for ((count, id) in listOf("5" to R.string.ui_notifications, "3" to R.string.community_messages)) {
            val badge = compose.onNodeWithText(count, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val label = textBounds(id)
            val action = bounds(id)
            assertTrue(badge.left >= label.right + 4.dp)
            assertTrue(badge.right <= action.right && badge.top >= action.top && badge.bottom <= action.bottom)
        }
    }

    @Test
    fun guestAndAdditionalLoginGoBackToTheirOwnEntryPoint() {
        openProfile(null)
        tapProfileAction(R.string.profile_password_login)
        awaitText(label(R.string.saved_accounts_login))
        back()
        node(R.string.saved_accounts_login).assertDoesNotExist()
        tapProfileAction(R.string.saved_accounts_title)
        tapProfileAction(R.string.ui_sign_in)
        awaitText(label(R.string.saved_accounts_login))
        back()
        node(R.string.saved_accounts_login).assertDoesNotExist()
        node(R.string.saved_accounts_guest).assertIsDisplayed()
        back()
        node(R.string.saved_accounts_title).assertHasClickAction()
    }

    private fun openProfile(profile: UserProfile?, entry: ProfileArea? = null) {
        val repository = YummyAnimeRepository(api = offlineApi())
        compose.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        compose.setContent { ProfileNavigationFixture(repository, profile, ContentLanguage.Russian, entry = entry) }
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
    }

    private fun label(id: Int) = compose.activity.localizedString(id, ContentLanguage.Russian)
    private fun node(id: Int) = compose.onNodeWithText(label(id))
    private fun pane(id: Int) = compose.onNode(hasDialogTitle(label(id)))

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun tapProfileAction(action: Int) {
        node(action).performScrollTo().assertIsDisplayed().performClick()
    }

    private fun visit(action: Int, expected: Int) {
        tapProfileAction(action)
        awaitText(label(expected))
        back()
        node(expected).assertDoesNotExist()
        node(action).assertIsDisplayed()
    }

    private fun backFromPage(title: Int) {
        val page = compose.assertCatalogPage(label(title))
        pressPageBack()
        page.assertDoesNotExist()
    }

    private fun assertSectionPage(title: Int) {
        compose.onNode(isDialog()).assertDoesNotExist()
        node(title).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.ui_back)).assertDoesNotExist()
    }

    private fun pressPageBack() {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    }

    private fun back() {
        val dialog = compose.runOnIdle { pressDialogBack() }
        compose.runOnIdle { assertFalse(dialog.isShowing) }
    }

    private fun captureProfile(name: String = "phone-profile-signed-in", page: Boolean = false) {
        val image = compose.runOnIdle {
            val view = if (page) compose.activity.window.decorView else checkNotNull(frontDialog().window).decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        assertTrue(image.width in 1..360 && image.height in 1..800)
        assertTrue((0 until image.height step 8).any { image.getPixel(image.width / 2, it) != 0 })
        val directory = File("build/reports/gui-audit").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun offlineApi() = profileNavigationApi { request ->
        if (request.method != "GET") throw IOException("Unexpected mutation: ${request.method}")
        val path = request.url.encodedPath
        when (path) {
            "/collection" -> "[]"
            "/posts" -> """[{"id":7,"title":"$HEADLINE"}]"""
            "/posts/7" -> """{"id":7,"content":"$ARTICLE"}"""
            "/reviews" -> """[{"review_id":8,"anime_id":18,"anime":{"title":"$REVIEW_TITLE"}}]"""
            "/bloggers" -> """{"bloggers":[]}"""
            else -> throw IOException("Missing profile fixture for $path")
        }
    }

    private companion object {
        const val HEADLINE = "Программа фестиваля"
        const val REVIEW_TITLE = "Созвездие Лиры"
        const val ARTICLE = "В субботу состоятся показы новых фильмов."
    }
}
