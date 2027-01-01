package me.yummydroid.app.ui

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.descendants
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import me.yummydroid.app.AppRoute
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.*
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class NativeQualityJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var quality: String
    private lateinit var more: String

    @Test
    fun menuAndButtonShowTheDecodedTrackWhenTheSavedQualityIsUnavailable() =
        verifyQuality(PreferredQuality.P1080, "720p")

    @Test
    fun autoIsStillSelectedAfterTheDecoderReportsAVideoSize() =
        verifyQuality(PreferredQuality.Auto, "Auto")

    @Test
    fun shortPlaybackSavesOnPauseAndOpensTheMenuAtTheActualDeviceWidth() =
        verifyQuality(PreferredQuality.Auto, "Auto", InterfaceMode.Automatic)

    private fun verifyQuality(
        preference: PreferredQuality, expected: String, mode: InterfaceMode = InterfaceMode.Television,
    ) {
        val root = File(instrumentation.targetContext.cacheDir, "quality-${UUID.randomUUID()}").apply { check(mkdir()) }
        var mounted by mutableStateOf(true)
        try {
            val url = nativeHlsFixture(root)
            val video = VideoVariant(
                id = 42, animeId = 1, player = "Fixture", dubbing = "Studio", episode = "1", index = 1,
                url = url, durationSeconds = 6, views = 0,
            )
            val settings = AppSettings(interfaceMode = mode, defaultQuality = preference)
            val state = YummyDroidUiState(
                route = AppRoute.Player(video, "Episode", 0, settings.defaultQuality, playWhenReady = false),
                settings = settings, selectedVideoGroup = video.groupKey, videos = LoadState.Ready(listOf(video)),
                playerStream = LoadState.Ready(ResolvedVideoStream(url, "application/x-mpegURL", emptyMap())),
            )
            var savedAtMs = -1L
            val actions = noOpActions(
                selection = { error("Opening the menu must not reselect the track") },
                progress = { item, position, duration ->
                    if (item.id == video.id && duration > 0) savedAtMs = position
                },
            )
            compose.setContent {
                CompositionLocalProvider(LocalPlayerCastEnabled provides false, LocalUiLanguage provides settings.uiLanguage) {
                    YummyDroidTheme {
                        quality = uiText(R.string.player_quality)
                        more = uiText(R.string.player_more)
                        if (mounted) YummyDroidApp(state, false, false, 0, actions)
                    }
                }
            }
            seekAndPause(preference)
            // The seek reports 3000 ms. Only pausing this six-second clip can report the later frame.
            compose.runOnIdle { check(savedAtMs >= 3_250L) { "Pause did not save playback, last position $savedAtMs" } }
            verifyQualityMenu(expected)
        } finally {
            compose.runOnIdle { mounted = false }
            compose.waitForIdle()
            root.deleteRecursively()
        }
    }

    private fun activePlayer() = (compose.activity.window.decorView as ViewGroup)
        .descendants.filterIsInstance<YummyPlayerView>().firstOrNull()?.player

    private fun seekAndPause(preference: PreferredQuality) {
        compose.waitUntil(20_000) {
            compose.runOnUiThread {
                val player = activePlayer()
                player?.playbackState == Player.STATE_READY && player.videoSize.height > 0 &&
                    (preference == PreferredQuality.Auto || player.videoSize.height == 720)
            }
        }
        val player = compose.runOnUiThread { checkNotNull(activePlayer()) }
        compose.runOnUiThread {
            player.seekTo(3_000)
            player.play()
        }
        compose.waitUntil(10_000) {
            compose.runOnUiThread { player.isPlaying && player.currentPosition >= 3_250 }
        }
        compose.runOnUiThread {
            player.pause()
            if (preference != PreferredQuality.Auto) check(player.videoSize.height == 720)
        }
    }

    private fun verifyQualityMenu(expected: String) {
        val overflow = compose.onAllNodesWithContentDescription(quality).fetchSemanticsNodes().isEmpty()
        if (overflow) compose.onNodeWithContentDescription(more).performClick()
        val opener = compose.onNodeWithContentDescription(quality).assertIsDisplayed()
        if (overflow) opener.assertTextContains(expected, substring = true)
        else opener.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected))
        opener.performClick()
        compose.onNode(hasText(expected) and isSelected()).assertIsDisplayed()
        compose.assertPlayerMenuAbove(if (overflow) more else quality)
        for (label in listOf("Auto", "720p", "480p", "360p") - expected) {
            compose.onNodeWithText(label).assertIsNotSelected()
        }
        compose.onNodeWithText("1080p").assertDoesNotExist()
    }
}
