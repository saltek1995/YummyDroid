package me.yummydroid.app.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import kotlin.test.assertEquals
import me.yummydroid.app.NotificationInboxSnapshot
import me.yummydroid.app.ProfileNotificationCategory
import me.yummydroid.app.data.CachedProfileNotifications
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.siteNotification
import org.junit.Test
import org.robolectric.annotation.Config

@Config(qualifiers = "w360dp-h800dp-mdpi")
class InboxInteractionTest : RobolectricComposeFixture() {
    @Test
    fun individualSelectionResetsOnDismissButKeepsThePendingDeleteUntilAcknowledged() {
        val inbox = mutableStateOf(
            NotificationInboxSnapshot(listOf(siteNotification(7, "Keep"), siteNotification(9, "Remove"))),
        )
        val requests = mutableListOf<Set<Long>>()
        lateinit var complete: (Set<Long>) -> Unit
        setEnglishContent {
            NotificationInboxScreen(
                profileId = 42L, state = inbox.value, hidden = emptySet(), onCategoriesChanged = null,
                onOpenNotification = { error("Opened a selection") }, onMarkRead = { error("Marked read") },
                onMarkAllRead = { error("Marked all read") }, onDelete = { error("Single delete") },
                onDeleteSelected = { ids, done ->
                    requests += ids
                    complete = done
                },
                onRefresh = {}, onLoadMore = {}, onDismiss = { error("Dismissed the inbox") },
            )
        }
        val select = compose.onNodeWithContentDescription("Select notifications")
        val keep = compose.onNodeWithText("Keep")
        val remove = compose.onNodeWithText("Remove")
        val selection = compose.onNode(hasDialogTitle("Selected 1"))
        compose.onNodeWithContentDescription("Notification categories").assertDoesNotExist()
        select.performClick()
        keep.performClick()
        selection.performSemanticsAction(SemanticsActions.Dismiss)
        select.performClick()
        keep.assertIsOff()
        compose.onNodeWithText("Delete selected (0)").assertIsNotEnabled()
        keep.performClick()
        remove.performClick()
        keep.assertIsOn().performClick()
        keep.assertIsOff()
        remove.assertIsOn()
        compose.onNodeWithText("Delete selected (1)").performClick()
        compose.onNodeWithText("Delete").performClick()
        selection.performSemanticsAction(SemanticsActions.Dismiss)
        remove.assertIsDisplayed()
        select.performClick()
        compose.onNodeWithText("Select all shown").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(setOf(9L)), requests)
            inbox.value = inbox.value.deleted(requests.single())
            complete(emptySet())
        }
        select.assertIsDisplayed()
        remove.assertDoesNotExist()
        keep.assertIsDisplayed()
        select.performClick()
        keep.assertIsOff()
        compose.onNodeWithText("Delete selected (0)").assertIsNotEnabled()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun returnFindsTheOpenedNotificationAfterNewerRowsPushItOffscreen() {
        val opened = siteNotification(7, "Opened episode")
        val inbox = mutableStateOf(NotificationInboxSnapshot(listOf(opened)))
        val detail = mutableStateOf<SiteNotification?>(null)
        val returnId = mutableStateOf<Long?>(null)
        var returned = 0
        setEnglishContent {
            val notice = detail.value
            if (notice != null) {
                NotificationDetail(notice) {
                    returnId.value = notice.id
                    detail.value = null
                }
            } else {
                val input = LocalInputModeManager.current
                LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
                NotificationList(
                    state = inbox.value,
                    onOpenNotification = { detail.value = it },
                    onMarkRead = {}, onMarkAllRead = {}, onDelete = {}, filteredEmpty = false, onLoadMore = {},
                    returnId = returnId.value,
                    onReturned = {
                        returned++
                        returnId.value = null
                    },
                )
            }
        }
        val target = compose.onNodeWithText("Opened episode")
        target.performClick()
        val reader = compose.onNode(hasDialogTitle("Notifications"))
        reader.assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, returned)
            inbox.value = NotificationInboxSnapshot((30L downTo 8L).map { siteNotification(it) } + opened)
        }
        reader.performSemanticsAction(SemanticsActions.Dismiss)
        reader.assertDoesNotExist()
        target.assertIsDisplayed().assertIsFocused()
        compose.runOnIdle { assertEquals(1, returned) }
    }

    @Test
    fun offlineInboxDistinguishesFilteredRowsFromAnEmptyCopyAndSkipsGuestReads() {
        val viewer = mutableLongStateOf(42L)
        val reads = mutableListOf<Long>()
        setEnglishContent {
            OfflineNotificationInbox(
                profileId = viewer.longValue,
                disabled = setOf(ProfileNotificationCategory.Episodes),
                read = { id ->
                    reads += id
                    val rows = if (id == 42L) listOf(siteNotification(8, "Hidden episode")) else emptyList()
                    CachedProfileNotifications(id, 1_700_000_000_000L, rows)
                },
                onDismiss = {},
            )
        }
        val filtered = compose.onNodeWithText("No notifications in the selected categories")
        val empty = compose.onNodeWithText("No notifications")
        filtered.assertIsDisplayed()
        empty.assertDoesNotExist()
        compose.onNodeWithText("Hidden episode").assertDoesNotExist()
        compose.runOnIdle { viewer.longValue = 43L }
        empty.assertIsDisplayed()
        filtered.assertDoesNotExist()
        compose.onNodeWithText("Read-only", substring = true).assertIsDisplayed()
        compose.runOnIdle { viewer.longValue = 0L }
        compose.onNodeWithText("No saved notifications.", substring = true).assertIsDisplayed()
        empty.assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(42L, 43L), reads) }
    }
}
