package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.PlaybackSelection
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedPlayback
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant

class PlaybackSourcePreferenceTest {
    private val siteDefault = cvhSourceVideo()
    private val alternative = kodikSourceVideo()
    private val videos = listOf(siteDefault, alternative)

    @Test
    fun fastStartFallsBackWhenTheDefaultProviderFails() = runBlocking {
        val attempts = mutableListOf<Long>()
        val coordinator = coordinator { source ->
            attempts += source.id
            if (source == siteDefault) error("Unavailable")
        }
        assertEquals(alternative, coordinator.resolveVideo())
        assertEquals(listOf(siteDefault.id, alternative.id), attempts)
    }

    @Test
    fun fastStartUsesSavedSourceUntilViewerChoosesAnotherOne() = runBlocking {
        val coordinator = coordinator(alternative.toPlaybackSelection(1L))
        assertEquals(alternative, coordinator.resolveVideo())
        coordinator.rememberManualSource(siteDefault)
        assertEquals(siteDefault, coordinator.resolveVideo())
    }

    @Test
    fun manualSourceDoesNotOverrideDownloadsOrCarryOverToTheNextViewer() = runBlocking {
        val coordinator = coordinator()
        coordinator.rememberManualSource(alternative)
        assertEquals(alternative, coordinator.resolveVideo())
        val local = siteDefault.copy(localPlaybackUrl = "file:///local.mp4")
        assertTrue(coordinator.resolve(local, videos, PreferredQuality.Auto).video.isOfflineAvailable)
        coordinator.clearViewerSelections()
        assertEquals(siteDefault, coordinator.resolveVideo())
    }

    private suspend fun PlaybackSourceCoordinator.resolveVideo(): VideoVariant =
        resolve(siteDefault, videos, PreferredQuality.Auto, fastStart = true).video

    private fun coordinator(
        selection: PlaybackSelection? = null,
        attempt: (VideoVariant) -> Unit = {},
    ) = PlaybackSourceCoordinator(
        resolveLocalStream = { ResolvedVideoStream(it.localPlaybackUrl, null, emptyMap()) },
        resolveBestPlayback = { candidates, _, _, _ ->
            val source = candidates.first()
            attempt(source)
            ResolvedPlayback(source, ResolvedVideoStream("https://media.test/play", null, emptyMap()))
        },
        couldNotSelectSourceMessage = { "Failed" },
        readPlaybackSelection = { selection },
    )
}
