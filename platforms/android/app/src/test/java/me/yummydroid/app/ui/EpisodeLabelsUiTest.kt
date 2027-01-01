package me.yummydroid.app.ui

import me.yummydroid.app.data.EpisodeKind
import me.yummydroid.app.data.EpisodeMetadata
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.EpisodeLabels
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.hostAnimeDetails
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Test
import org.robolectric.Shadows.shadowOf

class EpisodeLabelsUiTest : RobolectricComposeFixture() {
    @Test
    fun labelsRequireOptInOnlineModeMatchingTitleAndAnExplicitMalId() {
        val anime = mutableStateOf(details)
        val enabled = mutableStateOf(false)
        val offline = mutableStateOf(false)
        val episode = mutableStateOf("003")
        val calls = mutableListOf<Long>()
        var cancelled = false
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalEpisodeAnime provides anime.value,
                LocalEpisodeKindsEnabled provides enabled.value,
            ) {
                val video = VideoVariant(
                    id = 2, animeId = 1, player = "Player", dubbing = "Voice",
                    episode = episode.value, url = "", index = 1, durationSeconds = 120, views = 0,
                )
                val labels = rememberEpisodeLabels(listOf(video), offline.value) { id ->
                    calls += id
                    if (id == 72L) {
                        try { awaitCancellation() } finally { cancelled = true }
                    }
                    EpisodeLabels(fillers = setOf(3))
                }
                CompositionLocalProvider(LocalEpisodeLabels provides labels) {
                    YummyDroidTheme { EpisodeCard(video, 0, onClick = {}) }
                }
            }
        }
        val main = shadowOf(Looper.getMainLooper())
        fun update(change: () -> Unit) {
            compose.runOnIdle(change)
            // The effect can start after a frame. Keep Android callbacks and Compose
            // frames moving together through the 300 ms delay and the next render.
            repeat(10) {
                compose.mainClock.advanceTimeBy(50)
                main.idleFor(Duration.ofMillis(50))
                compose.waitForIdle()
            }
        }

        update {}
        update { enabled.value = true; offline.value = true }
        update { offline.value = false; anime.value = details.copy(myAnimeListId = null) }
        update { anime.value = details.copy(id = 2) }
        update { anime.value = details; episode.value = "3.5" }
        assertTrue(calls.isEmpty())
        update { episode.value = "003" }
        assertEquals(listOf(71L), calls)
        compose.onNodeWithText("003", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Filler", useUnmergedTree = true).assertIsDisplayed()
        update { anime.value = details.copy(myAnimeListId = 72L) }
        compose.onNodeWithText("Filler", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(listOf(71L, 72L), calls)
        update { enabled.value = false }
        assertTrue(cancelled)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun explicitKindsWinAndOnlyExactWholeNumbersCanTakeRemoteLabels() {
        val labels = EpisodeLabels(fillers = setOf(3, 5), recaps = setOf(4, 5))
        assertEquals(EpisodeMetadata(EpisodeKind.Filler, "003"), episodeMetadata(" 003 ", labels))
        assertEquals(EpisodeMetadata(EpisodeKind.Recap, "4"), episodeMetadata("4", labels))
        assertEquals(EpisodeMetadata(EpisodeKind.Recap, "5"), episodeMetadata("5", labels))
        assertEquals(EpisodeMetadata(EpisodeKind.Ova, "3"), episodeMetadata("OVA 3", labels))
        for (number in listOf("0", "1", "3.0", "3,5", "3-4", "+3", "-3", "#3", "3 preview")) {
            assertNull(episodeMetadata(number, labels), number)
        }
    }

    private val details = hostAnimeDetails(1).copy(
        title = "Title", year = null, episodeAired = 4, episodeCount = 4, myAnimeListId = 71,
    )
}
