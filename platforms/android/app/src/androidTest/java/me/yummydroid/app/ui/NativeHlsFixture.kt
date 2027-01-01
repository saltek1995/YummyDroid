package me.yummydroid.app.ui

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/** A local master with independently demuxed renditions. Each clip starts at the same timestamp. */
internal fun nativeHlsFixture(root: File, externalAudio: Boolean = false): String {
    val clips = if (externalAudio) 10 else 1
    val master = buildString {
        appendLine("#EXTM3U")
        if (externalAudio) {
            val audio = mediaPlaylist(root, "dub-660", clips)
            appendLine("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"voice\",NAME=\"Studio\",DEFAULT=YES,AUTOSELECT=YES,URI=\"$audio\"")
        }
        val group = if (externalAudio) ",AUDIO=\"voice\"" else ""
        for ((height, width) in listOf(720 to 1280, 480 to 854, 360 to 640)) {
            appendLine("#EXT-X-STREAM-INF:BANDWIDTH=${height * 1000},RESOLUTION=${width}x$height$group")
            appendLine(mediaPlaylist(root, "track-$height", clips))
        }
    }
    val playlist = File(root, "master.m3u8")
    playlist.writeText(master)
    return Uri.fromFile(playlist).toString()
}

private fun mediaPlaylist(root: File, track: String, clips: Int): String {
    val segment = "$track.ts"
    val assets = InstrumentationRegistry.getInstrumentation().context.assets
    assets.open("media/native-quality/$track.mpegts").use { input ->
        File(root, segment).outputStream().use(input::copyTo)
    }
    val playlist = File(root, "$track.m3u8")
    playlist.writeText(buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-TARGETDURATION:6")
        appendLine("#EXT-X-MEDIA-SEQUENCE:0")
        repeat(clips) { index ->
            if (index > 0) appendLine("#EXT-X-DISCONTINUITY")
            appendLine("#EXTINF:6,")
            appendLine(segment)
        }
        appendLine("#EXT-X-ENDLIST")
    })
    return playlist.name
}
