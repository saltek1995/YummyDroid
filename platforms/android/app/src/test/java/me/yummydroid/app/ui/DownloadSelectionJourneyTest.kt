package me.yummydroid.app.ui

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.downloadPlanTestVideo
import me.yummydroid.app.hostAnime
import me.yummydroid.app.hostAnimeDetails
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@Config(qualifiers = "w400dp-h800dp-mdpi")
class DownloadSelectionJourneyTest : RobolectricComposeFixture() {
    @Test
    fun retryReplacesTheStorageErrorWithLoadingAndAnEmptyResultCanBeDismissed() {
        val entries = mutableStateOf<LoadState<List<OfflineAnimeEntry>>>(LoadState.Loading)
        var retries = 0
        val open = mutableStateOf(true)
        setEnglishContent {
            if (open.value) OfflineDownloadsDialog(
                entriesState = entries.value,
                onDeleteVideo = { _, _, _ -> error("No episode is available") },
                onDeleteAnime = { error("No title is available") },
                onRetry = {
                    retries++
                    entries.value = LoadState.Loading
                },
                onDismiss = { open.value = false },
            )
        }
        awaitDisplayedText("Loading")
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.runOnIdle { entries.value = LoadState.Error("Cannot read saved files") }
        awaitDisplayedText("Cannot read saved files")
        compose.onNodeWithText("Loading").assertDoesNotExist()
        compose.onNodeWithText("Retry").performClick()
        awaitDisplayedText("Loading")
        assertEquals(1, retries)
        compose.onNodeWithText("Cannot read saved files").assertDoesNotExist()
        compose.runOnIdle { entries.value = LoadState.Ready(emptyList()) }
        awaitDisplayedText("No downloaded episodes yet")
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete anime").assertDoesNotExist()
        compose.runOnIdle { pressDialogBack() }
        compose.onNodeWithText("No downloaded episodes yet").assertDoesNotExist()
    }

    @Test
    fun onlyLocalFilesOfferExportAndBackCancelsDeletingTheWholeTitle() {
        val picker = CancelledExportPicker()
        val video = downloadPlanTestVideo(5, "CVH", "Studio", "3", 720).copy(
            localFiles = listOf(
                OfflineVideoFile("file:///offline/3.mp4", bytes = 3000, qualityTitle = "720p", voiceTitle = "Studio"),
                OfflineVideoFile("content://saved/3", bytes = 1500, qualityTitle = "480p", voiceTitle = "Studio"),
            ),
        )
        val entry = OfflineAnimeEntry(hostAnime(100), hostAnimeDetails(100), listOf(video), updatedAtMs = 0)
        val deleted = mutableListOf<Long>()
        setEnglishContent(LocalActivityResultRegistryOwner provides picker) {
            OfflineDownloadsDialog(
                entriesState = LoadState.Ready(listOf(entry)),
                onDeleteVideo = { _, _, _ -> error("Expected a title deletion") },
                onDeleteAnime = { deleted += it },
                onRetry = { error("The saved files are loaded") },
                onDismiss = { error("Back must close the confirmation first") },
            )
        }
        awaitDisplayedText("Episode 3 • Studio • 480p")
        compose.onNodeWithContentDescription("Export to MP4", substring = true).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("Anime 100 - Episode 3 • Studio • 720p.mp4"), picker.names) }
        compose.onNodeWithContentDescription("Delete anime").performClick()
        awaitDisplayedText("Delete")
        compose.runOnIdle { pressDialogBack() }
        compose.onNodeWithText("Delete").assertDoesNotExist()
        compose.onNodeWithText("Anime 100").assertIsDisplayed()
        compose.runOnIdle { assertTrue(deleted.isEmpty()) }
        compose.onNodeWithContentDescription("Delete anime").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.runOnIdle { assertEquals(listOf(100L), deleted) }
    }

    private class CancelledExportPicker : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        val names = mutableListOf<String>()

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            val intent = contract.createIntent(RuntimeEnvironment.getApplication(), input)
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
            assertEquals("video/mp4", intent.type)
            names += checkNotNull(intent.getStringExtra(Intent.EXTRA_TITLE))
            assertTrue(dispatchResult(requestCode, Activity.RESULT_CANCELED, null))
        }
    }
}
