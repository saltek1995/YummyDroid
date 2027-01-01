package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import me.yummydroid.app.ContentContext
import me.yummydroid.app.ExportFolder
import me.yummydroid.app.LibraryGridPosition
import me.yummydroid.app.LibraryPage
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.hostAnime
import org.junit.Test
import org.robolectric.annotation.Config

@Config(qualifiers = "w360dp-h720dp-mdpi")
class SharedUiStateEdgesTest : RobolectricComposeFixture() {
    @Test
    fun narrowReviewKeepsEveryScoreReachableAndRetainsTheLastChoiceAcrossResize() {
        val width = mutableStateOf(168.dp)
        val score = mutableStateOf<Int?>(null)
        setEnglishContent {
            Box(Modifier.wrapContentWidth().width(width.value)) {
                ReviewScorePicker("Rating", score.value, enabled = true) { score.value = it }
            }
        }
        fun rows() = (0..10).groupBy { value ->
            compose.onNodeWithText(value.toString()).assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot().top
        }.values.map { it.size }

        assertEquals(listOf(3, 3, 3, 2), rows())
        compose.onNodeWithText("10").performClick().assertIsSelected()
        compose.runOnIdle { width.value = 224.dp }
        assertEquals(listOf(4, 4, 3), rows())
        compose.onNodeWithText("10/10").assertIsDisplayed()
        compose.onNodeWithText("10").assertIsSelected()
        compose.onNodeWithText("0").performClick().assertIsSelected()
        compose.onNodeWithText("10").assertIsNotSelected()
    }

    @Test
    fun aSavedFolderWithoutADisplayNameStillOpensThePickerAtItsOriginalLocation() {
        val folder = object : ExportFolder<String> {
            override var tree: String? = "saved-tree"
            override val name get() = if (tree == "saved-tree") "" else tree.orEmpty()
            override fun hasAccess(uri: String) = true
            override suspend fun select(uri: String?) { tree = uri }
        }
        val opened = mutableListOf<String?>()
        setEnglishContent {
            Column {
                ClientAutoExportSettings(folder, { true }) { result ->
                    { initial ->
                        opened += initial
                        result("Movies")
                    }
                }
            }
        }
        val label = compose.onNodeWithText("MP4 folder", useUnmergedTree = true)
        val initial = label.assertIsDisplayed().getUnclippedBoundsInRoot()
        compose.onNodeWithText("MP4 folder").assertHeightIsAtLeast(48.dp).performClick()
        awaitDisplayedText("Movies")
        assertEquals("saved-tree", opened.single())
        assertEquals("Movies", folder.tree)
        assertEquals(initial.left, label.getUnclippedBoundsInRoot().left)
    }

    @Test
    fun localAvatarKeepsTheSameAuthorTargetAndDoesNotExposeTheSpoiler() {
        val comment = mutableStateOf(AnimeComment(9, 8, "Sora", "", "Ending", 0, 0, 0, 0, spoiler = true))
        val opened = mutableListOf<Long>()
        setEnglishContent(LocalImageNetworkAllowed provides false) {
            val row = comment.value
            CommentPreview(row, footer = false, onAuthor = { opened += row.userId })
        }
        val author = compose.onNodeWithText("Sora")
        val initial = author.assertIsDisplayed().getUnclippedBoundsInRoot()
        compose.runOnIdle {
            val avatar = "android.resource://android/${android.R.drawable.sym_def_app_icon}"
            comment.value = comment.value.copy(avatarUrl = avatar)
        }
        assertEquals(initial, author.assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot())
        author.performClick()
        compose.onNodeWithText("Ending").assertDoesNotExist()
        assertEquals(listOf(8L), opened)
    }

    @Test
    fun returningToABannerOnlyViewportFocusesTheFirstPosterWhenTheSavedTitleDisappears() {
        val posters = List(3) { FocusRequester() }
        val returning = mutableStateOf(false)
        setEnglishContent {
            val grid = rememberLazyGridState()
            LazyVerticalGrid(GridCells.Fixed(1), Modifier.wrapContentHeight().height(64.dp), state = grid) {
                item { BasicText("Continue", Modifier.height(96.dp)) }
                items(posters.size) { index ->
                    BasicText("Title $index", Modifier.height(64.dp).focusRequester(posters[index]).focusable())
                }
            }
            if (returning.value) LaunchedEffect(grid) {
                grid.restoreBrowseCard(preferred = 5, leadingItems = 1, indices = posters.indices) { index ->
                    grid.scrollToItem(index + 1)
                    restoreBrowseFocusAfterLayout { posters[index].requestFocusSafely() }
                }
            }
        }
        compose.onNodeWithText("Continue").assertIsDisplayed()
        compose.onNodeWithText("Title 0").assertIsNotDisplayed()
        compose.runOnIdle { returning.value = true }
        compose.onNodeWithText("Title 0").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText("Continue").assertIsNotDisplayed()
    }

    @Test
    fun streamingPickerDoesNotStepIntoALocalOnlyRecordingOrJumpOverIt() {
        val first = VideoVariant(
            id = 1, animeId = 42, player = "CVH", playerId = 9, dubbing = "Voice",
            episode = "1", index = 1, url = "https://example.test/1", durationSeconds = 120, views = 0,
        )
        val local = first.copy(
            id = 2, episode = "2", index = 2, url = "file:///two.mp4", localPlaybackUrl = "file:///two.mp4",
        )
        val third = first.copy(id = 3, episode = "3", index = 3, url = "https://example.test/3")
        val merged = third.copy(localPlaybackUrl = "file:///three.mp4")
        val videos = listOf(first, local, merged)

        assertEquals(listOf(first, third), playerEpisodeQueue(first, videos).episodes)
        assertNull(findAdjacentPlayerVideo(first, videos, first.groupKey, forward = true))
        assertEquals(listOf(local, merged), playerEpisodeQueue(local, videos).episodes)
    }

    @Test
    fun onlineLibraryKeepsItsCursorUntilTheLastPendingMembershipChangeClears() {
        val page = LibraryPage(LoadState.Ready(listOf(hostAnime(5))), PagingUiState(nextOffset = 36))
        val visit = LibraryVisit(
            ContentContext(42, 3), LibrarySelection(), LibraryGridViewport(LibraryGridPosition()),
            LibraryTabPages(), emptyList(), page,
        )
        val first = OfflineAccountAction.Favorite(5, true)
        val second = OfflineAccountAction.Favorite(7, false)
        val rating = OfflineAccountAction.Rating(5, 8)
        assertEquals(LibraryVisit.EditChange.None, visit.editsChanged(listOf(first, second)))
        assertEquals(LibraryVisit.EditChange.None, visit.editsChanged(listOf(second, rating)))
        assertSame(page, visit.page)
        assertEquals(page.paging, visit.paging())
        assertEquals(LibraryVisit.EditChange.Refresh, visit.editsChanged(listOf(rating)))
        assertEquals(LibraryVisit.EditChange.None, visit.editsChanged(emptyList()))
    }
}
