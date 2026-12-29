package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.ProfileNotificationCategory
import me.yummydroid.app.SubscriptionNotificationStore
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.siteNotification
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class ProfileInboxActionsTest {
    @get:Rule val compose = createComposeRule()

    private val profile = mutableLongStateOf(5201L)
    private val notices = mutableStateOf(listOf(siteNotification(7, title = "Episode notice")))
    private val paging = mutableStateOf(PagingUiState(canLoadMore = false))
    private var markedAll = 0
    private val deleted = mutableListOf<Pair<Long, Long>>()

    private fun showInbox(
        hidden: Set<ProfileNotificationCategory> = emptySet(),
        onMarkRead: (Long) -> Unit = { error("Marked a single notification") },
    ) {
        SubscriptionNotificationStore(RuntimeEnvironment.getApplication(), profile.longValue)
            .setDisabledCategories(hidden)
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    ProfileNotificationsDialog(
                        profileId = profile.longValue,
                        notificationsState = LoadState.Ready(notices.value),
                        paging = paging.value,
                        onOpenNotification = { error("Opened notification") },
                        onMarkRead = { onMarkRead(it.id) },
                        onMarkAllRead = { markedAll++ },
                        onDelete = { deleted += profile.longValue to it.id },
                        onRefresh = {}, onDismiss = {},
                    )
                }
            }
        }
    }

    @Test
    fun filteredMarkAllRequiresConfirmationAndCanBeCancelled() {
        notices.value += siteNotification(8, title = "Hidden news").copy(type = "news")
        showInbox(setOf(ProfileNotificationCategory.News))
        compose.onNodeWithText("Hidden news").assertDoesNotExist()
        val mark = compose.onNodeWithText("Mark all read")
        mark.performClick()
        compose.onNodeWithText("every notification in this account", substring = true).assertIsDisplayed()
        compose.onNodeWithText("hidden notifications", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(0, markedAll) }
        mark.performClick()
        compose.onNode(
            hasText("Mark all read") and hasClickAction() and hasAnyAncestor(hasAnyDescendant(hasText("Cancel"))),
        ).performClick()
        compose.runOnIdle { assertEquals(1, markedAll) }
    }

    @Test
    fun markAllAlsoWarnsAboutUnloadedPagesButNeedsNoExtraTapForACompleteInbox() {
        paging.value = PagingUiState(nextOffset = 80)
        showInbox()
        compose.onNodeWithText("Mark all read").performClick()
        compose.onNodeWithText("loaded yet", substring = true).assertIsDisplayed()
        compose.onNodeWithText("hidden notifications", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertEquals(0, markedAll)
            paging.value = PagingUiState(canLoadMore = false)
        }
        compose.onNodeWithText("Mark all read").performClick()
        compose.runOnIdle { assertEquals(1, markedAll) }
    }

    @Test
    fun singleReadActionMarksOnlyItsNotificationWithoutOpeningIt() {
        notices.value += siteNotification(8, title = "Already read", viewed = true)
        val marked = mutableListOf<Long>()
        showInbox { id ->
            marked += id
            notices.value = notices.value.map { if (it.id == id) it.copy(viewed = true) else it }
        }
        val read = compose.onNodeWithContentDescription("Mark read")
        read.assertIsDisplayed().performClick()
        read.assertDoesNotExist()
        compose.onNodeWithText("Mark all read").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(7L), marked)
            assertEquals(0, markedAll)
            assertEquals(emptyList(), deleted)
        }
    }

    @Test
    fun singleDeleteConfirmsTheTargetAndCannotFollowTheSameIdToAnotherAccount() {
        showInbox()
        compose.onNodeWithContentDescription("Delete").performClick()
        compose.onNodeWithText("You cannot undo this.\n\nEpisode notice", substring = true).assertIsDisplayed()
        compose.runOnIdle { profile.longValue = 5202L }
        compose.onNodeWithText("Delete permanently").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList(), deleted) }
        compose.onNodeWithContentDescription("Delete").performClick()
        compose.onNodeWithText("Delete permanently").performClick()
        compose.runOnIdle { assertEquals(listOf(5202L to 7L), deleted) }
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun hiddenResultsOfferCategoriesAndPagingOnShortScreensButAnEmptyInboxDoesNot() {
        paging.value = PagingUiState(nextOffset = 80)
        showInbox(setOf(ProfileNotificationCategory.Episodes))
        compose.onNodeWithText("Load more notifications").assertIsDisplayed()
        compose.onNodeWithText("Change categories").assertIsDisplayed().performClick()
        compose.onNodeWithText("New episodes").assertIsOff()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            notices.value = emptyList()
            paging.value = PagingUiState(canLoadMore = false)
        }
        compose.onNodeWithText("No notifications").assertIsDisplayed()
        compose.onNodeWithText("Change categories").assertDoesNotExist()
        compose.onNodeWithText("Load more notifications").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun loadingMoreCannotHelpWhileAllCategoriesAreHidden() {
        paging.value = PagingUiState(nextOffset = 80)
        showInbox(ProfileNotificationCategory.entries.toSet())
        compose.onNodeWithText("Change categories").assertIsDisplayed()
        compose.onNodeWithText("Load more notifications").assertDoesNotExist()
        compose.onNodeWithText("Mark all read").assertDoesNotExist()
    }
}
