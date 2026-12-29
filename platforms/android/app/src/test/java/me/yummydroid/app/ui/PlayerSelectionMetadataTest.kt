package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.sourceSelectionKey

class PlayerSelectionMetadataTest {
    @Test
    fun pendingSourceAndVoiceAreSelectedWhileThePreviousMediaIsRetained() {
        val working = VideoVariant(1, 10, "CVH", dubbing = "AniLibria", episode = "1",
            url = "https://working.test/video", index = 1, durationSeconds = 120, views = 0,
            localPlaybackUrl = "file:///working.mp4")
        val selected = listOf(
            working.copy(id = 2, player = "Kodik", dubbing = "AnimeVost", localPlaybackUrl = ""),
            working.copy(id = 3, player = "Alloha", dubbing = "AniDub", localPlaybackUrl = ""),
            working,
        )
        val stream = ResolvedVideoStream(working.localPlaybackUrl, null, emptyMap())
        val retained = RetainedReadyPlayback(stream, working, 53_000L, PreferredQuality.Auto)
        for (pending in selected.dropLast(1)) {
            for (state in listOf(LoadState.Loading, LoadState.Error("Source unavailable"))) {
                val screen = buildPlayerScreenPresentation(
                    video = pending, allVideos = selected, selectedGroup = pending.groupKey,
                    streamState = state, retainedReadyPlayback = retained, startPositionMs = 53_000L,
                    preferredQuality = PreferredQuality.Auto, resumeChoicePositionMs = null,
                    forcedOfflineMode = false, sourceSubtitleLabel = "Subtitles",
                )
                assertEquals(working, screen.playbackVideo)
                assertEquals(pending, screen.selectedVideo)
                assertEquals(pending.matchingVoiceKey, screen.selectedVoiceKey)
                assertEquals(pending.sourceSelectionKey, screen.selectedSourceKey)
            }
        }
    }
}
