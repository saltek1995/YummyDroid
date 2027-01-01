package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.media3.exoplayer.ExoPlayer
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlin.test.Test
import kotlin.test.assertEquals
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceKey
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerSubtitleBindingTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun subtitleToolsCanOpenAndRetryWithoutAPlayerViewController() {
        var retries = 0
        val loading = mutableStateOf(true)
        val offline = mutableStateOf(false)
        compose.setContent {
            val context = LocalContext.current
            val player = remember { ExoPlayer.Builder(context).build() }
            val cast = remember { PlayerCastSession.localOnly(player) }
            DisposableEffect(player) {
                onDispose { cast.release(); player.release() }
            }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    val controller = binding(player, cast, loading.value,
                        if (loading.value) null else ({ retries++ }))
                    val menu = checkNotNull(rememberSubtitleTools(controller, view = null, offline = offline.value))
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                        Button(onClick = menu.open, modifier = Modifier.popupAnchor(menu.anchor)) { Text("Tracks") }
                    }
                }
            }
        }
        compose.onNodeWithText("Tracks").performClick()
        compose.onNodeWithText("Loading subtitles…").assertExists()
        compose.onNodeWithText("Search OpenSubtitles").assertExists()
        compose.runOnIdle { offline.value = true }
        compose.onNodeWithText("Search OpenSubtitles").assertDoesNotExist()
        compose.onNodeWithText("Open subtitle file").assertExists()
        compose.runOnIdle { offline.value = false }
        compose.runOnIdle { loading.value = false }
        compose.onNodeWithText("Could not load subtitles. Retry").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
        compose.onNodeWithText("Could not load subtitles. Retry").assertDoesNotExist()
    }

    private fun binding(
        player: Player,
        cast: PlayerCastSession,
        subtitlesLoading: Boolean = false,
        retrySubtitles: (() -> Unit)? = null,
    ): PlayerControllerBinding {
        val episodes = (1..3).map { number ->
            VideoVariant(number.toLong(), 1, "Local", dubbing = "Studio", episode = number.toString(),
                url = "file:///episode-$number.mp4", index = number, durationSeconds = 100, views = 0)
        }
        val current = episodes[1]
        val state = PlayerControllerState(
            player = player, playbackPlayer = player, castSession = cast, isRemotePlayback = false,
            stream = ResolvedVideoStream(current.url, null, emptyMap()), animeTitle = "Night Train",
            currentVideo = current, isLocalPlayback = true, groups = episodes.groupBy { it.matchingVoiceKey },
            voiceOptions = emptyList(), selectedKey = null, sourceOptions = emptyList(), selectedSourceKey = null,
            previousVideo = episodes.first(), nextVideo = episodes.last(), allowSubscription = true,
            subscriptionActive = false,
            qualityOptions = listOf(SourceQuality(height = 1080), SourceQuality(height = 720)).sourceQualityOptions(),
            selectedQualityKey = "height:1080",
            subtitleOptions = emptyList(), subtitlesLoading = subtitlesLoading,
            selectedSubtitleKey = SUBTITLE_OFF_KEY,
            canUsePictureInPicture = false, settings = AppSettings(), texts = defaultPlayerControlTexts,
        )
        return PlayerControllerBinding(
            state = state, onToggleSubscription = {}, onSelectedQualityKeyChange = {},
            retrySubtitles = retrySubtitles,
            onSelectedSubtitleKeyChange = {}, onCastSelection = { _, _ -> },
            onEnterPictureInPicture = {}, onSettingsChange = {},
            onBack = {}, onRequestPlay = player::play, onPausePlayback = player::pause,
            onPlayerControlSeek = {},
        )
    }

}
