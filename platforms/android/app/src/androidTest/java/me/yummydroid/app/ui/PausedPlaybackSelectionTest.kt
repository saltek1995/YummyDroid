package me.yummydroid.app.ui

import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.descendants
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PlayerSpeed
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceTitle
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** Real shared controls and Android Media3 playback. Only stream resolution is a fixture. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class PausedPlaybackSelectionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var source: String
    private lateinit var voice: String
    private lateinit var speed: String
    private lateinit var more: String
    private lateinit var playPause: String

    @Test
    fun sourceAndVoiceSelectionsReloadTheSameEpisodeAtThePausedPosition() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val media = File(instrumentation.targetContext.cacheDir, "paused-selection-fixture.mp4")
        instrumentation.context.assets.open("media/realtime-buffer/av-180s.mp4").use { input ->
            media.outputStream().use(input::copyTo)
        }
        val fixture = Fixture(Uri.fromFile(media).toString())
        var visible by mutableStateOf(true)
        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalAppNavigationController provides remember { AppNavigationController() },
                    LocalPlayerCastEnabled provides false,
                ) {
                    YummyDroidTheme {
                        source = uiText(R.string.player_source)
                        voice = uiText(R.string.player_voice)
                        speed = uiText(R.string.player_speed)
                        more = uiText(R.string.player_more)
                        playPause = uiText(R.string.player_play_pause)
                        if (visible) PlayerScreen(fixture.state, fixture.actions)
                    }
                }
            }

            awaitReady(fixture, fixture.primary, playing = false)
            // Seek away from the original start so using a stale resume position will fail.
            compose.runOnIdle { checkNotNull(player()).seekTo(PAUSED_MS) }
            awaitPausedPosition()
            pick(speed, PlayerSpeed.X125.title)
            compose.runOnIdle {
                assertEquals(PlayerSpeed.X125, fixture.state.settings.playerSpeed)
                assertEquals(PlayerSpeed.X125.value, checkNotNull(player()).playbackParameters.speed, 0f)
            }
            assertExternalSourceKeepsSession(fixture)

            pick(source, fixture.mirror.player)
            resolveAndCheck(fixture, fixture.primary, fixture.mirror, playing = false)
            pick(voice, fixture.otherVoice.matchingVoiceTitle)
            resolveAndCheck(fixture, fixture.mirror, fixture.otherVoice, playing = false)

            // Switching back while playing must also preserve the intent from before resolution.
            compose.onNodeWithContentDescription(playPause).performClick()
            awaitReady(fixture, fixture.otherVoice, playing = true)
            pick(voice, fixture.mirror.matchingVoiceTitle)
            resolveAndCheck(fixture, fixture.otherVoice, fixture.mirror, playing = true)
        } finally {
            compose.runOnIdle { visible = false }
            compose.waitForIdle()
            media.delete()
        }
    }

    private fun pick(menu: String, option: String) {
        val tool = compose.onNodeWithContentDescription(menu)
        if (compose.onAllNodesWithContentDescription(menu).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithContentDescription(more).assertIsDisplayed().performClick()
            tool.assert(hasAnyAncestor(isPopup())).performScrollTo()
        }
        tool.assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNode(hasText(option) and hasAnyAncestor(isPopup())).performClick()
        compose.onNode(playerMenuPopup).assertDoesNotExist()
    }

    private fun assertExternalSourceKeepsSession(fixture: Fixture) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val filter = IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("https") }
        // Consume the intent before Android starts another app. No provider traffic in this test.
        val monitor = instrumentation.addMonitor(filter, null, true)
        try {
            val original = compose.runOnIdle { checkNotNull(player()) }
            pick(source, fixture.external.player)
            compose.runOnIdle {
                assertEquals(1, monitor.hits)
                assertSame(original, player())
                assertEquals(fixture.primary, fixture.state.video)
                assertTrue(fixture.state.streamState is LoadState.Ready)
                assertFalse(original.playWhenReady)
                assertNear(PAUSED_MS, original.currentPosition)
                assertEquals(fixture.primary, fixture.savedProgress?.first)
                assertNear(PAUSED_MS, checkNotNull(fixture.savedProgress).second)
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun resolveAndCheck(fixture: Fixture, previous: VideoVariant, target: VideoVariant, playing: Boolean) {
        val position = compose.runOnIdle {
            val pending = fixture.state
            assertEquals(LoadState.Loading, pending.streamState)
            assertEquals(target, pending.video)
            assertEquals(target to playing, fixture.controlIntent)
            val retained = checkNotNull(player())
            assertEquals("video:${previous.id}", retained.currentMediaItem?.mediaId)
            assertFalse(retained.playWhenReady)
            assertNear(retained.currentPosition, pending.startPositionMs)
            if (!playing) assertNear(PAUSED_MS, pending.startPositionMs)
            fixture.resolve()
            pending.startPositionMs
        }
        awaitReady(fixture, target, playing)
        compose.runOnIdle {
            assertEquals(target.groupKey, fixture.state.selectedGroup)
            val active = checkNotNull(player())
            assertNear(position, active.currentPosition)
            assertEquals(PlayerSpeed.X125.value, active.playbackParameters.speed, 0f)
        }
        if (!playing) awaitPausedPosition()
    }

    private fun player(): Player? = (compose.activity.window.decorView as ViewGroup)
        .descendants.filterIsInstance<YummyPlayerView>().firstOrNull()?.player

    private fun awaitReady(fixture: Fixture, video: VideoVariant, playing: Boolean) {
        compose.waitUntil(20_000) {
            compose.runOnUiThread {
                check(fixture.failure == null) { fixture.failure.orEmpty() }
                val current = player()
                current?.currentMediaItem?.mediaId == "video:${video.id}" &&
                    current.playbackState == Player.STATE_READY && current.playWhenReady == playing &&
                    current.isPlaying == playing
            }
        }
    }

    private fun awaitPausedPosition() {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("00:30").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle {
            val active = checkNotNull(player())
            assertFalse(active.playWhenReady)
            assertNear(PAUSED_MS, active.currentPosition)
        }
    }

    private fun assertNear(expected: Long, actual: Long) {
        assertTrue("Expected a position near $expected ms, got $actual ms", abs(actual - expected) <= 1_000L)
    }

    private class Fixture(private val fileUrl: String) {
        val primary = video(1, "CVH", "First dub")
        val mirror = video(2, "Alloha", "First dub")
        val otherVoice = video(3, "Alloha", "Second dub")
        val external = video(4, "YouTube", "First dub").copy(url = "https://youtube.com/embed/abcdefghijk")
        private val stream = ResolvedVideoStream(fileUrl, "video/mp4", emptyMap())
        private var generation = stream.playbackGeneration
        var state by mutableStateOf(
            PlayerScreenState(
                animeTitle = "Paused selection fixture", video = primary, interactive = true,
                settings = AppSettings(autoplayNextEpisode = false, skipOpeningsAndEndings = false),
                startPositionMs = 0L, preferredQuality = PreferredQuality.Auto,
                allVideos = listOf(primary, mirror, otherVoice, external), selectedGroup = primary.groupKey,
                streamState = LoadState.Ready(stream), playbackMetadataLoading = false,
                resumeChoicePositionMs = null, playWhenReady = false, isInPictureInPicture = false,
                forcedOfflineMode = false, allowSubscriptions = false, canUsePictureInPicture = false,
            ),
        )
        var failure: String? = null
        var savedProgress: Pair<VideoVariant, Long>? = null
        var controlIntent: Pair<VideoVariant, Boolean>? = null

        val actions = PlayerScreenActions(
            onSelectGroup = { state = state.copy(selectedGroup = it) },
            onSelection = { change ->
                val video = change.video
                assertEquals(state.preferredQuality, change.quality)
                if (change.kind == me.yummydroid.app.player.PlaybackChangeKind.Source) {
                    assertEquals(state.video.dubbing, video.dubbing)
                } else assertEquals(state.video.player, video.player)
                request(video, change.positionMs)
                controlIntent = video to change.playWhenReady
                state = state.copy(playWhenReady = change.playWhenReady)
            },
            onPlayerControlIntentChanged = { video, play ->
                controlIntent = video to play
                if (state.video == video) state = state.copy(playWhenReady = play)
            },
            onChooseResumePosition = {}, onToggleVideoSubscription = {}, onRetry = {},
            onPlaybackFailed = { _, position, error -> failure = "$error@$position" },
            onPlaybackStarted = {}, onPlaybackEnded = {},
            onPlaybackProgress = { current, position, _ -> savedProgress = current to position },
            onEnterPictureInPicture = {}, onSettingsChange = { state = state.copy(settings = it) },
            onBack = {}, onRegisterModalInputActionHandler = {},
        )

        private fun request(video: VideoVariant, position: Long) {
            controlIntent = null
            state = state.copy(video = video, startPositionMs = position, streamState = LoadState.Loading)
        }

        fun resolve() {
            // The chosen group is committed once the requested stream has resolved.
            state = state.copy(selectedGroup = state.video.groupKey,
                streamState = LoadState.Ready(stream.copy(playbackGeneration = ++generation)))
        }

        private fun video(id: Long, player: String, dubbing: String) = VideoVariant(
            id = id, animeId = 1L, player = player, dubbing = dubbing, episode = "1",
            url = fileUrl, index = 1, durationSeconds = 180, views = 0L,
        )
    }

    private companion object {
        const val PAUSED_MS = 30_000L
    }
}
