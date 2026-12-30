package me.yummydroid.app

import me.yummydroid.app.data.DEFAULT_SEEK_SECONDS
import android.content.Context
import android.os.Bundle
import android.view.Menu
import androidx.annotation.OptIn
import androidx.media3.cast.DefaultCastOptionsProvider
import androidx.media3.cast.MediaRouteButtonFactory
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.MediaIntentReceiver
import com.google.android.gms.cast.framework.media.NotificationOptions
import com.google.android.gms.cast.framework.media.widget.ExpandedControllerActivity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.yummydroid.app.data.VideoSkipSegment
import me.yummydroid.app.data.VideoVariant
import org.json.JSONObject

private const val YUMMY_CAST_PAYLOAD_KEY = "yummydroid"
private const val YUMMY_CAST_PAYLOAD_VERSION = 1

private val YummyCastJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

// CAF already carries the media URL. The sender retains the episode list and device-only files.
@Serializable
internal data class CastEpisode(
    val id: Long,
    val animeId: Long,
    val player: String,
    val dubbing: String,
    val episode: String,
    val skipSegments: List<VideoSkipSegment>,
)

@Serializable
internal data class YummyCastPlaybackPayload(
    val version: Int = YUMMY_CAST_PAYLOAD_VERSION,
    val animeTitle: String,
    val video: CastEpisode,
    val skipOpeningsAndEndings: Boolean = true,
    val autoplayNextEpisode: Boolean = true,
    val hasPreviousEpisode: Boolean = false,
    val hasNextEpisode: Boolean = false,
    val seekSeconds: Int = DEFAULT_SEEK_SECONDS,
)

internal fun createYummyCastPlaybackPayload(
    animeTitle: String,
    currentVideo: VideoVariant,
    skipOpeningsAndEndings: Boolean = true,
    autoplayNextEpisode: Boolean = true,
    hasPreviousEpisode: Boolean = false,
    hasNextEpisode: Boolean = false,
    seekSeconds: Int = DEFAULT_SEEK_SECONDS,
) = YummyCastPlaybackPayload(
    animeTitle = animeTitle,
    video = with(currentVideo) { CastEpisode(id, animeId, player, dubbing, episode, skipSegments) },
    skipOpeningsAndEndings = skipOpeningsAndEndings,
    autoplayNextEpisode = autoplayNextEpisode,
    hasPreviousEpisode = hasPreviousEpisode,
    hasNextEpisode = hasNextEpisode,
    seekSeconds = seekSeconds,
)

internal fun JSONObject.withYummyCastPayload(payload: YummyCastPlaybackPayload): JSONObject {
    val result = JSONObject(toString())
    result.put(
        YUMMY_CAST_PAYLOAD_KEY,
        JSONObject(encodeYummyCastPlaybackPayload(payload)),
    )
    return result
}

internal fun encodeYummyCastPlaybackPayload(payload: YummyCastPlaybackPayload): String {
    return YummyCastJson.encodeToString(payload)
}

@OptIn(UnstableApi::class)
class YummyCastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        val configuredReceiverId = BuildConfig.CAST_RECEIVER_APP_ID.trim()
        val notificationOptions = NotificationOptions.Builder()
            .setActions(
                listOf(
                    MediaIntentReceiver.ACTION_SKIP_NEXT,
                    MediaIntentReceiver.ACTION_TOGGLE_PLAYBACK,
                    MediaIntentReceiver.ACTION_STOP_CASTING,
                ),
                intArrayOf(1, 2),
            )
            .setTargetActivityClassName(YummyCastExpandedControlsActivity::class.java.name)
            .build()
        val mediaOptions = CastMediaOptions.Builder()
            .setNotificationOptions(notificationOptions)
            .setExpandedControllerActivityClassName(YummyCastExpandedControlsActivity::class.java.name)
            .build()
        return CastOptions.Builder()
            .setReceiverApplicationId(
                configuredReceiverId.ifBlank {
                    DefaultCastOptionsProvider.APP_ID_DEFAULT_RECEIVER_WITH_DRM
                },
            )
            .setResumeSavedSession(true)
            .setEnableReconnectionService(true)
            .setStopReceiverApplicationWhenEndingSession(true)
            .setRemoteToLocalEnabled(true)
            .setCastMediaOptions(mediaOptions)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider> = emptyList()
}

@OptIn(UnstableApi::class)
class YummyCastExpandedControlsActivity : ExpandedControllerActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.setDisplayHomeAsUpEnabled(false)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) window.hideAppSystemBars()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)
        menuInflater.inflate(R.menu.cast_expanded_controller, menu)
        MediaRouteButtonFactory.setUpMediaRouteButton(this, menu, R.id.cast_media_route)
        return true
    }
}
