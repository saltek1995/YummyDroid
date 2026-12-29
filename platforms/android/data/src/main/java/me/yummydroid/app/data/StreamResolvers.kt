package me.yummydroid.app.data

import android.content.Context
import okhttp3.OkHttpClient

// VideoStreamResolverFacade
class VideoStreamResolver(
    context: Context? = null,
    siteDomainResolver: SiteDomainResolver = SiteDomainResolver(),
    client: OkHttpClient = defaultVideoResolveClient(),
) {
    private val runtime = BrowserStreamRuntime(
        host = context?.let(::AndroidPlaybackBrowserHost),
        siteDomainResolver = siteDomainResolver,
        client = client,
        cookieProvider = AndroidPlaybackCookieProvider,
        subtitleTrackMaterializer = SubtitleTrackMaterializer(context?.applicationContext, client),
        nativeTrackSelection = true,
    )

    suspend fun resolve(
        video: VideoVariant,
        preferredQuality: PreferredQuality = PreferredQuality.Auto,
        waitForRuntimeSubtitles: Boolean = true,
        screenHeightPx: Int? = null,
    ): ResolvedVideoStream {
        return runtime.resolve(video, preferredQuality, waitForRuntimeSubtitles, screenHeightPx)
    }
}
