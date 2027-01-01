package me.yummydroid.app.player

import kotlinx.serialization.json.JsonPrimitive
import me.yummydroid.app.data.yummyEpisodeFrameUrl
import okhttp3.HttpUrl

/** Only the application-owned wrapper talks to the native bridge. */
object YummyFrameProtocol {
    fun intent(play: Boolean) = command(if (play) "playback.play" else "playback.pause")
    fun seek(positionMs: Long) = command("playback.seek", "to", JsonPrimitive(positionMs / 1000.0))
    fun rate(speed: Float) = command("playback.setRate", "rate", JsonPrimitive(speed))

    fun audio(studio: String) = command("source.setAudio", "audio", JsonPrimitive(studio))
    fun quality(height: Int) = command("source.setQuality", "height", JsonPrimitive(height))

    private fun command(type: String, key: String? = null, value: JsonPrimitive? = null): String {
        val data = if (key == null) "" else ", data:{$key:$value}"
        return "window.sendToPlayer && sendToPlayer({type:'$type'$data})"
    }

    fun frameUrl(url: String, siteOrigin: String, wanted: Boolean, position: Long): HttpUrl =
        yummyEpisodeFrameUrl(url, siteOrigin, wanted, position)

    fun frameHtml(frameUrl: HttpUrl): String {
        return """
            <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{margin:0;background:#000}iframe{position:fixed;inset:0;width:100%;height:100%;border:0;pointer-events:none}</style>
            <iframe allow="autoplay; encrypted-media" tabindex="-1"></iframe>
            <script>
            const player = document.querySelector('iframe'), originUrl = 'https://yummyplayer.me';
            let seekId = 0, sent = 0, accepted = 0, nextPoll;
            let pendingStudio, audioTimeout;
            const snapshot = () => player.contentWindow.postMessage({type:'state.get', id:String(++sent)}, originUrl);
            function poll(remaining) {
              snapshot();
              nextPoll = setTimeout(() => poll(Math.max(0, remaining - 1)), remaining > 0 ? 125 : 500);
            }
            window.sendToPlayer = message => {
              if (message.type === 'source.setAudio') {
                pendingStudio = message.data.audio;
                accepted = sent;
                clearTimeout(audioTimeout);
                audioTimeout = setTimeout(() => {
                  YummyEvents.postMessage(JSON.stringify({type:'audio-timeout', studio:pendingStudio}));
                  pendingStudio = undefined;
                }, 5000);
              }
              player.contentWindow.postMessage(message, originUrl);
              if (message.type !== 'playback.seek') return;
              seekId++;
              accepted = sent;
              clearTimeout(nextPoll);
              nextPoll = setTimeout(() => poll(3), 75);
            };
            window.addEventListener('message', event => {
              if (event.source !== player.contentWindow || event.origin !== originUrl || !event.data) return;
              const {type, data} = event.data;
              if (type === 'ready') {
                clearTimeout(nextPoll);
                poll(0);
              }
              if (type === 'dub' && data && pendingStudio && !data.subtitles && String(data.studio) === pendingStudio) {
                clearTimeout(audioTimeout);
                accepted = sent;
                YummyEvents.postMessage(JSON.stringify({type, studio:pendingStudio}));
                pendingStudio = undefined;
                snapshot();
              } else if (type === 'ad' && data) {
                accepted = sent;
                YummyEvents.postMessage(JSON.stringify({type, phase:data.phase}));
              } else if (type === 'state' && data) {
                const id = Number(event.data.id);
                if (!Number.isSafeInteger(id) || id <= accepted || id > sent) return;
                accepted = id;
                const {ready, paused, buffering, time, duration, buffered, quality} = data;
                YummyEvents.postMessage(JSON.stringify({type, seekId, ready, paused, buffering, time, duration,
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
