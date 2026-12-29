package me.yummydroid.app.player

import kotlinx.serialization.json.JsonPrimitive
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.selectForPreferredQuality
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Only the application-owned wrapper talks to the native bridge. */
object YummyFrameProtocol {
    fun intent(play: Boolean) = command(if (play) "playback.play" else "playback.pause")
    fun seek(positionMs: Long) = command("playback.seek", "to", JsonPrimitive(positionMs / 1000.0))
    fun rate(speed: Float) = command("playback.setRate", "rate", JsonPrimitive(speed))

    fun quality(preference: PreferredQuality, heights: List<Int>, screenHeightPx: Int?): String {
        val selected = heights.selectForPreferredQuality(preference, height = { it }, screenHeightPx = screenHeightPx)
        return command("source.setQuality", "height", selected?.let { JsonPrimitive(it) } ?: JsonPrimitive("auto"))
    }

    private fun command(type: String, key: String? = null, value: JsonPrimitive? = null): String {
        val data = if (key == null) "" else ", data:{$key:$value}"
        return "window.sendToPlayer && sendToPlayer({type:'$type'$data})"
    }

    fun frameUrl(url: String, siteOrigin: String, wanted: Boolean, position: Long): HttpUrl {
        val source = url.toHttpUrl()
        require(source.isHttps && source.host == "yummyplayer.me" && source.port == 443)
        require(source.username.isEmpty() && source.password.isEmpty())
        return source.newBuilder().query(null).fragment(null).apply {
            for (name in listOf("default_audio", "default_subs", "opening", "openings", "ending", "endings")) {
                source.queryParameter(name)?.let { addQueryParameter(name, it) }
            }
            addQueryParameter("parent_origin", siteOrigin)
            addQueryParameter("chrome", "hidden")
            // chrome only controls the bottom bar. Disable overlays before the first frame.
            addQueryParameter(
                "hide",
                "controlBar,centerPlayButton,loadingOverlay,mobileSeekOverlay,emptyState," +
                    "audioSelector,episodeSelector,autoNextToggle",
            )
            val disabled = "autoNextEpisode,autoSkip,segmentSkip,hotkeys,pip,previewScreen"
            addQueryParameter("disable", if (wanted) disabled else "$disabled,autoplay")
            if (wanted) addQueryParameter("enable", "autoplay")
            addQueryParameter("start_from", (position / 1000.0).toString())
        }.build()
    }

    fun frameHtml(frameUrl: HttpUrl): String {
        return """
            <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{margin:0;background:#000}iframe{position:fixed;inset:0;width:100%;height:100%;border:0;pointer-events:none}</style>
            <iframe allow="autoplay; encrypted-media" tabindex="-1"></iframe>
            <script>
            const player = document.querySelector('iframe'), originUrl = 'https://yummyplayer.me';
            window.sendToPlayer = message => player.contentWindow.postMessage(message, originUrl);
            let generation = 0;
            const snapshot = () => sendToPlayer({type:'state.get', id:String(generation)});
            window.addEventListener('message', event => {
              if (event.source !== player.contentWindow || event.origin !== originUrl || !event.data) return;
              const {type, data} = event.data;
              if (type === 'ready') {
                clearInterval(window.snapshotTimer);
                snapshot();
                window.snapshotTimer = setInterval(snapshot, 500);
              }
              if (type === 'ad' && data) {
                generation++;
                YummyEvents.postMessage(JSON.stringify({type, phase:data.phase}));
              } else if (type === 'state' && data && event.data.id === String(generation)) {
                const {ready, paused, buffering, time, duration, buffered, quality} = data;
                YummyEvents.postMessage(JSON.stringify({type, ready, paused, buffering, time, duration,
                  buffered, segments: data.segments, audio: data.audio && data.audio.label, height: quality && quality.height,
                  heights: quality && quality.available}));
              } else if (['ready','error','ended'].includes(type)) {
                YummyEvents.postMessage(JSON.stringify({type}));
              }
            });
            player.src = ${JsonPrimitive(frameUrl.toString())};
            </script>
        """.trimIndent()
    }
}
