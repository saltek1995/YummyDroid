package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
    fun fastStartStopsWhenTheDefaultProviderFails() = runBlocking {
        val attempts = mutableListOf<Long>()
        val coordinator = coordinator { source ->
            attempts += source.id
            if (source == siteDefault) error("Unavailable")
        }
        assertFailsWith<IllegalStateException> { coordinator.resolveVideo(siteDefault) }
        assertEquals(listOf(siteDefault.id), attempts)
    }

    @Test
    fun fastStartUsesSavedSourceUntilViewerChoosesAnotherOne() = runBlocking {
        val coordinator = coordinator(alternative.toPlaybackSelection(1L))
        assertEquals(alternative.sourceSelectionKey, coordinator.manualSourceKey(siteDefault))
        assertEquals(alternative, coordinator.resolveVideo(alternative))
        coordinator.rememberManualSource(siteDefault)
        assertEquals(siteDefault, coordinator.resolveVideo(siteDefault))
    }

    @Test
    fun manualSourceDoesNotOverrideDownloadsOrCarryOverToTheNextViewer() = runBlocking {
        val coordinator = coordinator()
        coordinator.rememberManualSource(alternative)
        assertEquals(alternative.sourceSelectionKey, coordinator.manualSourceKey(siteDefault))
        assertEquals(alternative, coordinator.resolveVideo(alternative))
        val local = siteDefault.copy(localPlaybackUrl = "file:///local.mp4")
        assertTrue(coordinator.resolve(local, PreferredQuality.Auto, videos).video.isOfflineAvailable)
        coordinator.clearViewerSelections()
        assertEquals(null, coordinator.manualSourceKey(siteDefault))
        assertEquals(siteDefault, coordinator.resolveVideo(siteDefault))
    }

    private suspend fun PlaybackSourceCoordinator.resolveVideo(video: VideoVariant): VideoVariant =
        resolve(video, PreferredQuality.Auto, videos, fastStart = true).video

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
