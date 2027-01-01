package me.yummydroid.app.ui

import android.content.res.Configuration
import com.google.android.gms.common.ConnectionResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.PlaybackRequestHeaders
import me.yummydroid.app.data.PlaybackSessionDescriptor
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.PlaybackChangeKind
import okhttp3.OkHttpClient

class PlayerCastTest {
    @Test
    fun castIsAvailableOnlyOnSenderDevicesWithPlayServices() {
        assertTrue(
            isCastSenderSupported(
                uiModeType = Configuration.UI_MODE_TYPE_NORMAL,
                playServicesStatus = ConnectionResult.SUCCESS,
            ),
        )
        assertFalse(
            isCastSenderSupported(
                uiModeType = Configuration.UI_MODE_TYPE_TELEVISION,
                playServicesStatus = ConnectionResult.SUCCESS,
            ),
        )
        assertFalse(
            isCastSenderSupported(
                uiModeType = Configuration.UI_MODE_TYPE_NORMAL,
                playServicesStatus = ConnectionResult.SERVICE_MISSING,
            ),
        )
    }

    @Test
    fun receiverEpisodeCommandsUsePlayerNavigationCallbacks() {
        val calls = mutableListOf<String>()
        val binding = PlayerCastControllerBinding(
            title = "Title",
            subtitle = "Subtitle",
            hasPrevious = false,
            hasNext = true,
            onPrevious = { calls += "previous" },
            onNext = { calls += "next" },
            selectionState = castSelectionState(),
            onSelectVoice = {},
            onSelectSource = {},
            onSelectQuality = {},
        )

        assertFalse(dispatchCastEpisodeCommand(CastEpisodeCommand.Previous, binding))
        assertTrue(dispatchCastEpisodeCommand(CastEpisodeCommand.Next, binding))
        assertEquals(listOf("next"), calls)
    }

    @Test
    fun receiverEpisodeCommandParserRejectsUnrelatedMessages() {
        assertEquals(
            CastEpisodeCommand.Previous,
            parseCastEpisodeCommand("""{"type":"episode-navigation","direction":"previous"}"""),
        )
        assertEquals(
            CastEpisodeCommand.Next,
            parseCastEpisodeCommand("""{"type":"episode-navigation","direction":"next"}"""),
        )
        assertNull(parseCastEpisodeCommand("""{"type":"other","direction":"next"}"""))
        assertNull(parseCastEpisodeCommand("""{"type":"episode-navigation","direction":"later"}"""))
        assertNull(parseCastEpisodeCommand("not-json"))
    }

    @Test
    fun receiverSelectionCommandsUseOnlyAvailablePlayerCallbacks() {
        val calls = mutableListOf<String>()
        val binding = PlayerCastControllerBinding(
            title = "Title",
            subtitle = "Subtitle",
            hasPrevious = false,
            hasNext = false,
            onPrevious = {},
            onNext = {},
            selectionState = castSelectionState().copy(
                speed = CastSelectionGroup("Speed", listOf(CastSelectionOption("X15", "1.5x"))),
                episodes = CastSelectionGroup(
                    "Серии", listOf(CastSelectionOption("1", "Серия 1"), CastSelectionOption("2", "Серия 2")), "1",
                ),
            ),
            onSelectEpisode = { calls += "episode:$it" },
            onSelectSpeed = { calls += "speed:$it" },
            onSelectVoice = { calls += "voice:$it" },
            onSelectSource = { calls += "source:$it" },
            onSelectQuality = { calls += "quality:$it" },
        )

        assertTrue(dispatchCastSelectionCommand(CastSelectionCommand(CastSelectionType.Voice, "voice-2"), binding))
        assertTrue(dispatchCastSelectionCommand(CastSelectionCommand(CastSelectionType.Source, "source-2"), binding))
        assertTrue(dispatchCastSelectionCommand(CastSelectionCommand(CastSelectionType.Quality, "height:720"), binding))
        assertFalse(dispatchCastSelectionCommand(CastSelectionCommand(CastSelectionType.Quality, "height:360"), binding))
        assertTrue(dispatchCastSelectionCommand(CastSelectionCommand(CastSelectionType.Voice, "voice-1"), binding))
        assertTrue(dispatchCastSelectionCommand(CastSelectionCommand(CastSelectionType.Speed, "X15"), binding))
        assertFalse(dispatchCastSelectionCommand(CastSelectionCommand(CastSelectionType.Speed, "X9"), binding))
        assertEquals(listOf("voice:voice-2", "source:source-2", "quality:height:720", "speed:X15"), calls)
        assertFalse(dispatchCastSelectionCommand(CastSelectionCommand(CastSelectionType.Episode, "3"), binding))
        assertTrue(dispatchCastSelectionCommand(CastSelectionCommand(CastSelectionType.Episode, "1"), binding))
        val episode = parseCastSelectionCommand("""{"type":"playback-selection","selectionType":"episode","key":"2"}""")
        assertTrue(dispatchCastSelectionCommand(requireNotNull(episode), binding))
        assertEquals(listOf("episode:2"), calls.drop(4))
    }

    @Test
    fun largeEpisodeListFitsCastMessageAndOversizeListPreservesOtherControls() {
        fun encode(count: Int) = encodeCastSelectionState(
            castSelectionState().copy(
                episodes = CastSelectionGroup("Серии", (1..count).map { CastSelectionOption("$it", "Серия $it") }, "1"),
            ),
        )
        val longSeries = encode(1180)
        assertTrue(longSeries.contains("Серия 1180"))
        assertTrue(longSeries.toByteArray().size <= 60 * 1024)
        assertEquals(encodeCastSelectionState(castSelectionState()), encode(5000))
    }

    @Test
    fun receiverSelectionCommandParserRejectsIncompleteMessages() {
        assertEquals(
            CastSelectionCommand(CastSelectionType.Voice, "voice-2"),
            parseCastSelectionCommand(
                """{"type":"playback-selection","selectionType":"voice","key":"voice-2"}""",
            ),
        )
        assertEquals(
            CastSelectionCommand(CastSelectionType.Quality, "height:1080"),
            parseCastSelectionCommand(
                """{"type":"playback-selection","selectionType":"quality","key":"height:1080"}""",
            ),
        )
        assertEquals(
            CastSelectionCommand(CastSelectionType.Speed, "X15"),
            parseCastSelectionCommand("""{"type":"playback-selection","selectionType":"speed","key":"X15"}"""),
        )
        assertNull(parseCastSelectionCommand("""{"type":"playback-selection","selectionType":"unknown","key":"1"}"""))
        assertNull(parseCastSelectionCommand("""{"type":"playback-selection","selectionType":"source"}"""))
        assertNull(parseCastSelectionCommand("""{"type":"other","selectionType":"source","key":"source-2"}"""))
    }

    @Test
    fun receiverSelectionStateIncludesMessageTypeAndCurrentValues() {
        val encoded = encodeCastSelectionState(castSelectionState())

        assertTrue("\"type\":\"selection-state\"" in encoded)
        assertTrue("\"selectedKey\":\"voice-1\"" in encoded)
        assertTrue("\"key\":\"height:720\"" in encoded)
    }

    @Test
    fun castPreservesReceiverIntentAndPositionWithinAnEpisode() {
        val video = castVideo()
        val targets = mapOf(
            PlaybackChangeKind.Quality to video,
            PlaybackChangeKind.Source to video.copy(id = 2L, player = "Other"),
            PlaybackChangeKind.Voice to video.copy(id = 3L, dubbing = "Another studio"),
        )
        for ((kind, target) in targets) for (playing in listOf(false, true)) {
            val change = video.castPlaybackSelection(
                target, PreferredQuality.P720, CastPlaybackReturnState(42_500L, playing), null, !playing,
            )
            assertEquals(kind, change.kind)
            assertEquals(42_500L, change.positionMs)
            assertEquals(playing, change.playWhenReady)
            assertEquals(playing, change.previousPlayWhenReady)
        }
    }

    @Test
    fun episodeStartsOnConfirmationAndCancelledChoiceCannotStartAnotherSelection() {
        val video = castVideo()
        val next = video.copy(id = 2L, episode = "2", index = 2)
        val receiver = CastPlaybackReturnState(7_000L, false)
        val request = video.castPlaybackSelection(next, PreferredQuality.Auto, receiver, null, true)
        assertEquals(PlaybackChangeKind.Episode, request.kind)
        assertEquals(0L, request.positionMs)
        assertTrue(request.playWhenReady)
        assertFalse(request.previousPlayWhenReady)
        val afterCancel = video.castPlaybackSelection(video, PreferredQuality.P720, receiver, null, true)
        assertFalse(afterCancel.playWhenReady)
        val replacement = video.castPlaybackSelection(
            video, PreferredQuality.P480, CastPlaybackReturnState(0L, false), 8_000L, true,
        )
        assertTrue(replacement.playWhenReady)
        assertEquals(8_000L, replacement.positionMs)
    }

    @Test
    fun castAllowsDirectAndLocalMediaAndRejectsBrowserBoundStreams() {
        val url = "https://cdn.example/episode.mp4"
        val defaults = PlaybackRequestHeaders({ "https://site.example" }) { null }.playback(url, url)
        val stream = ResolvedVideoStream(url, "video/mp4", defaults)
        assertTrue(stream.canPlayOnCast())
        assertTrue(stream.copy(headers = emptyMap()).canPlayOnCast())
        assertTrue(stream.copy(url = "file:///local.mp4").canPlayOnCast())
        assertTrue(stream.copy(url = "content://downloads/123").canPlayOnCast())
        assertFalse(stream.copy(provider = PlaybackProvider.Yummy).canPlayOnCast())
        assertFalse(stream.copy(provider = PlaybackProvider.Cvh).canPlayOnCast())
        assertFalse(stream.copy(url = "https://user:pass@cdn.example/video").canPlayOnCast())
        for (name in listOf("cookie", "AUTHORIZATION", "Authorizations", "Accepts-Controls", "X-Access")) {
            assertFalse(stream.copy(headers = defaults + (name to "private")).canPlayOnCast(), name)
        }
        val session = object : PlaybackSessionDescriptor {
            override fun open(client: OkHttpClient) = error("Checking access must not start a provider session")
        }
        assertFalse(stream.copy(sessionDescriptor = session).canPlayOnCast())
    }

    private fun castVideo() = VideoVariant(
        1L, 1L, "Direct", dubbing = "Studio", episode = "1", url = "https://cdn.example/episode.mp4",
        index = 1, durationSeconds = 1200, views = 0L,
    )

    @Test
    fun castDisconnectWaitsForPlaybackTransferBeforeShowingLocalPlayer() {
        assertTrue(
            resolveRemotePlaybackAfterConnectionChange(
                currentRemotePlayback = true,
                playerIsRemotePlayback = true,
                connected = false,
            ),
        )
        assertFalse(
            resolveRemotePlaybackAfterConnectionChange(
                currentRemotePlayback = true,
                playerIsRemotePlayback = false,
                connected = false,
            ),
        )
        assertTrue(
            resolveRemotePlaybackAfterConnectionChange(
                currentRemotePlayback = false,
                playerIsRemotePlayback = true,
                connected = true,
            ),
        )
    }

    @Test
    fun castReturnRestoresPositionAndPlaybackIntentExactlyOnce() {
        val coordinator = CastPlaybackReturnCoordinator()

        coordinator.capture(positionMs = 42_500L, playWhenReady = true)

        assertEquals(
            CastPlaybackReturnState(positionMs = 42_500L, playWhenReady = true),
            coordinator.consume(),
        )
        assertNull(coordinator.consume())
    }

    @Test
    fun localMediaRangeSupportsOpenAndBoundedRequests() {
        assertEquals(LocalCastByteRange(100L, 999L), parseLocalCastByteRange("bytes=100-", 1_000L))
        assertEquals(LocalCastByteRange(100L, 299L), parseLocalCastByteRange("bytes=100-299", 1_000L))
        assertEquals(LocalCastByteRange(900L, 999L), parseLocalCastByteRange("bytes=-100", 1_000L))
    }

    @Test
    fun localMediaRangeRejectsInvalidOrMultipartRequests() {
        assertNull(parseLocalCastByteRange("bytes=100-99", 1_000L))
        assertNull(parseLocalCastByteRange("bytes=0-10,20-30", 1_000L))
        assertNull(parseLocalCastByteRange("items=0-10", 1_000L))
        assertNull(parseLocalCastByteRange("bytes=1000-", 1_000L))
        assertNull(parseLocalCastByteRange("bytes=1-invalid", 1_000L))
        assertNull(parseLocalCastByteRange("bytes=1-9999999999999999999999", 1_000L))
    }

    private fun castSelectionState(): CastSelectionState {
        return CastSelectionState(
            voice = CastSelectionGroup(
                title = "Voice",
                options = listOf(
                    CastSelectionOption("voice-1", "Voice 1"),
                    CastSelectionOption("voice-2", "Voice 2"),
                ),
                selectedKey = "voice-1",
            ),
            source = CastSelectionGroup(
                title = "Source",
                options = listOf(
                    CastSelectionOption("source-1", "Source 1"),
                    CastSelectionOption("source-2", "Source 2"),
                ),
                selectedKey = "source-1",
            ),
            quality = CastSelectionGroup(
                title = "Quality",
                options = listOf(
                    CastSelectionOption("height:480", "480p"),
                    CastSelectionOption("height:720", "720p"),
                ),
                selectedKey = "height:480",
            ),
        )
    }
}
