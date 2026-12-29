package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.VideoVariant
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopOfflineVideoTest {
    @get:Rule val folder = TemporaryFolder()

    private val video = VideoVariant(
        id = 19, animeId = 41, player = "Player", dubbing = "Voice", episode = "1",
        url = "https://cdn.example.test/offline/index.m3u8?signature=test",
        index = 1, durationSeconds = null, views = 0,
    )

    private fun localClient(resource: (String) -> ByteArray) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        assertEquals("cdn.example.test", request.url.host)
        val name = request.url.pathSegments.last()
        val bytes = resource(name)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .header("Content-Length", bytes.size.toString()).body(bytes.toResponseBody()).build()
    }.build()

    @Test
    fun originalCompressedSegmentsProduceOneSeekableRecording() = runBlocking {
        // Two one-second solid-colour groups of pictures with a silent AAC track.
        for (stream in listOf("mpegts", "fmp4")) {
            val root = folder.newFolder(stream)
            val client = localClient { name ->
                val asset = if (name == "index.m3u8") "$stream.m3u8" else name
                requireNotNull(javaClass.getResourceAsStream("/offline-video/$asset")).use { it.readBytes() }
            }
            val progress = mutableListOf<Pair<Long, Long>>()
            val recording = transferDesktopMp4(video, root, client) { bytes, total -> progress += bytes to total }
            assertTrue(progress.any { it.first > 0 && it.second == 0L })
            assertEquals(progress.last().first, progress.last().second)
            assertEquals("YummyDroid-41-19.mp4", recording.name)
            val bytes = recording.readBytes()
            assertTrue(hasDesktopMp4Header(bytes, bytes.size.toLong()))
            val boxes = bytes.toString(Charsets.ISO_8859_1)
            assertEquals(listOf("ftyp", "mdat", "moov"), topLevelBoxes(bytes))
            assertTrue(listOf("avc1", "mp4a", "stss", "co64", "stts").all { it in boxes })
            assertFalse("moof" in boxes)
            assertNull(desktopMp4PartialProgress(video, root))
            assertFalse(root.listFiles()!!.any { it.name.contains(".hls.") })
            assertFailsWith<IOException> { transferDesktopMp4(video, root, client) }
        }
    }

    private fun topLevelBoxes(bytes: ByteArray): List<String> = buildList {
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) {
            val start = buffer.position()
            val size = buffer.int
            add(String(bytes, start + 4, 4, Charsets.US_ASCII))
            buffer.int
            val length = if (size == 1) Math.toIntExact(buffer.long) else size
            require(length in (buffer.position() - start)..(bytes.size - start))
            buffer.position(start + length)
        }
    }

    @Test
    fun malformedMediaCannotBecomeACompletedRecording() = runBlocking {
        for (stream in listOf("mpegts", "fmp4")) {
            val root = folder.newFolder(stream)
            val client = localClient { name ->
                if (name == "index.m3u8") {
                    requireNotNull(javaClass.getResourceAsStream("/offline-video/$stream.m3u8")).use { it.readBytes() }
                } else ByteArray(188)
            }
            assertFailsWith<InvalidHlsMedia> { transferDesktopMp4(video, root, client) }
            assertFalse(File(root, desktopMp4FileName(video)).exists())
            assertNull(desktopMp4PartialProgress(video, root))
        }
    }
}
