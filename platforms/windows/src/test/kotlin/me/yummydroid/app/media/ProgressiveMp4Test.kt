package me.yummydroid.app.media

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption.WRITE
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.media.TrackKind.AUDIO
import me.yummydroid.app.media.TrackKind.VIDEO

class ProgressiveMp4Test {
    private val video = TrackFormat(VIDEO, 1000, entry("avc1", 86, "avcC"), 320, 180)
    private val audio = TrackFormat(AUDIO, 48000, entry("mp4a", 36, "esds"))

    @Test
    fun interleavedTracksPreservePrerollDecodeOrderAndPresentationOrder() {
        val file = writeMovie {
            configure(audio)
            configure(video)
            configure(video.copy(entry = video.entry.copyOf()))
            val pts = listOf(0L, 120L, 40L, 80L, 160L)
            for (i in 0..10) {
                sample(AUDIO, packet(100 + i), (i - 1) * 960L, (i - 1) * 960L, 960, true)
                if (i % 2 == 0 && i < 10) {
                    val frame = i / 2
                    sample(VIDEO, packet(frame), frame * 40L - 80L, pts[frame], 0, frame % 4 == 0)
                }
            }
            finish(200)
        }
        val movie = file.box("moov")
        val header = movie.box("mvhd")
        assertEquals(90000, header.getInt(12))
        assertEquals(19800, header.getInt(16))
        val picture = movie.box("trak")
        val sound = movie.box("trak", 1)
        assertEquals(19800, picture.box("tkhd").getInt(20))
        assertEquals(19800, sound.box("tkhd").getInt(20))
        assertEquals(200, picture.box("mdia").box("mdhd").getInt(16))
        assertEquals(10560, sound.box("mdia").box("mdhd").getInt(16))
        picture.box("edts").box("elst").assertInts(2, 1800, -1, 65536, 18000, 80, 65536)
        assertNull(sound.findBox("edts"))
        val table = picture.table()
        table.box("stts").assertInts(1, 5, 40)
        table.box("ctts").assertInts(4, 1, 80, 1, 160, 2, 40, 1, 80)
        table.box("stss").assertInts(2, 1, 5)
        table.box("stsc").assertInts(1, 1, 1, 1)
        table.box("stsz").assertInts(0, 5, 1, 1, 1, 1, 1)
        sound.table().box("stts").assertInts(1, 11, 960)
        assertNull(sound.table().findBox("stss"))
        assertNull(sound.table().findBox("ctts"))
        val entry = table.box("stsd").position(8).slice()
        assertContentEquals(video.entry, ByteArray(entry.remaining()).also { entry.get(it) })
        assertEquals(16, file.box("mdat").remaining())
        assertEquals(1, file.getInt(file.getInt(0))) // extended-size mdat
        for ((track, first, count) in listOf(Triple(picture, 0, 5), Triple(sound, 100, 11))) {
            val offsets = track.table().box("co64")
            assertEquals(count, offsets.getInt(4))
            repeat(count) { i -> assertEquals((first + i).toByte(), file.get(offsets.getLong(8 + i * 8).toInt())) }
        }
    }

    @Test
    fun negativeCompositionOffsetsBecomeUnsignedWithoutMovingThePicture() {
        val movie = writeMovie {
            configure(video)
            listOf(0L, 80L, 40L).forEachIndexed { index, pts ->
                sample(VIDEO, packet(index), index * 40L, pts, 40, index == 0)
            }
            finish(120)
        }.box("moov")
        val track = movie.box("trak")
        assertNull(movie.findBox("trak", 1))
        assertEquals(10800, movie.box("mvhd").getInt(16))
        track.box("edts").box("elst").assertInts(1, 10800, 40, 65536)
        track.table().box("ctts").assertInts(3, 1, 40, 1, 80, 1, 0)
    }

    @Test
    fun highTimescaleTrackUsesWideDurationAndRunLengthEncodedTiming() {
        val track = writeMovie {
            configure(video.copy(timescale = 1_000_000_000))
            repeat(6) { i ->
                val dts = i * 1_000_000_000L
                sample(VIDEO, packet(i), dts, dts, 1_000_000_000, true)
            }
            finish(6000)
        }.box("moov").box("trak")
        val header = track.box("mdia").box("mdhd")
        assertEquals(1 shl 24, header.getInt(0))
        assertEquals(6_000_000_000L, header.getLong(24))
        track.table().box("stts").assertInts(1, 6, 1_000_000_000)
        assertNull(track.findBox("edts"))
    }

    @Test
    fun indexesBothTracksOfALongMovieAcrossBlockBoundaries() {
        val frame = packet(1)
        val hours = 4
        val frames = hours * 3600 * 24
        val audioPackets = hours * 3600 * 48000 / 1024
        val movie = writeMovie {
            configure(video.copy(timescale = 24_000))
            configure(audio)
            repeat(frames) { i -> sample(VIDEO, frame, i * 1000L, i * 1000L, 1000, i % 48 == 0) }
            repeat(audioPackets) { i -> sample(AUDIO, frame, i * 1024L, i * 1024L, 1024, true) }
            finish(hours * 3_600_000L)
        }.box("moov")
        val track = movie.box("trak").table()
        val sound = movie.box("trak", 1).table()
        assertEquals(frames, track.box("co64").getInt(4))
        assertEquals(frames / 48, track.box("stss").getInt(4))
        assertEquals(audioPackets, sound.box("co64").getInt(4))
        assertEquals(track.box("co64").getLong(8) + frames, sound.box("co64").getLong(8))
        assertEquals(1, frame.remaining())
    }

    @Test
    fun largeSampleBetweenBufferedWritesPreservesOrderAndCallerPositions() {
        val frame = ByteBuffer.allocate(300_000).apply {
            put(17, 7)
            put(299_999, 13)
            position(17)
        }
        val payload = writeMovie {
            configure(video)
            sample(VIDEO, packet(21), 0, 0, 40, true)
            sample(VIDEO, frame, 40, 40, 40, false)
            sample(VIDEO, packet(22), 80, 80, 40, false)
            finish(120)
        }.box("mdat")
        assertEquals(17, frame.position())
        assertEquals(frame.remaining() + 2, payload.remaining())
        assertEquals(21, payload.get(0).toInt())
        assertEquals(7, payload.get(1).toInt())
        assertEquals(13, payload.get(frame.remaining()).toInt())
        assertEquals(22, payload.get(frame.remaining() + 1).toInt())
    }

    @Test
    fun rejectsMalformedTracksAndDecodeTimelines() = withStagingChannel {
        reject { configure(video.copy(entry = entry("encv", 86, "avcC"))) }
        reject { configure(video.copy(entry = ByteArray(1_048_577))) }
        reject { configure(video.copy(timescale = 0)) }
        reject { sample(VIDEO, packet(0), 0, 0, 40, false) }
        reject { sample(VIDEO, packet(0), 0, 0, 0, true); finish(40) }
        for (next in listOf(-40L, 0L, 41L, 90000L)) reject {
            sample(VIDEO, packet(0), 0, 0, 40, true)
            sample(VIDEO, packet(1), next, next, 40, false)
        }
    }

    @Test
    fun rejectsIncompleteVideoAndMissingTruncatedOrShiftedAudio() = withStagingChannel {
        reject { finish(1000) }
        reject { oneSecond(); finish(2000) }
        reject { configure(audio); oneSecond(); finish(1000) }
        reject {
            oneSecond()
            configure(audio)
            sample(AUDIO, packet(1), 0, 0, 960, true)
            finish(1000)
        }
        reject {
            oneSecond()
            configure(audio)
            sample(AUDIO, packet(1), 24000, 24000, 48000, true)
            finish(1000)
        }
    }

    private fun ProgressiveMp4.oneSecond() {
        repeat(25) { i -> sample(VIDEO, packet(i), i * 40L, i * 40L, 40, i == 0) }
    }

    private fun withStagingChannel(checks: FileChannel.() -> Unit) {
        val path = Files.createTempFile("reject", ".mp4")
        try {
            FileChannel.open(path, WRITE).use(checks)
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private fun FileChannel.reject(block: ProgressiveMp4.() -> Unit) {
        // A fresh muxer needs an empty channel. Reuse the open file for the next invalid input.
        truncate(0)
        val movie = ProgressiveMp4(this).apply { configure(video) }
        assertFailsWith<IllegalArgumentException> { movie.block() }
    }

    private fun writeMovie(block: ProgressiveMp4.() -> Unit): ByteBuffer {
        val path = Files.createTempFile("progressive", ".mp4")
        try {
            FileChannel.open(path, WRITE).use { channel -> ProgressiveMp4(channel).block() }
            return ByteBuffer.wrap(Files.readAllBytes(path))
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private fun packet(value: Int): ByteBuffer =
        ByteBuffer.wrap(byteArrayOf(0, value.toByte(), 0), 1, 1)

    private fun entry(type: String, prefix: Int, config: String): ByteArray =
        ByteBuffer.allocate(prefix + 8).apply {
            putInt(capacity())
            put(type.toByteArray())
            putShort(14, 1)
            position(prefix)
            putInt(8)
            put(config.toByteArray())
        }.array()

    private fun ByteBuffer.table() = box("mdia").box("minf").box("stbl")

    private fun ByteBuffer.assertInts(vararg values: Int) {
        assertEquals(0, getInt(0))
        assertEquals(4 + values.size * 4, limit())
        values.forEachIndexed { index, value -> assertEquals(value, getInt(4 + index * 4)) }
    }

    private fun ByteBuffer.box(type: String, index: Int = 0) = checkNotNull(findBox(type, index)) { type }

    private fun ByteBuffer.findBox(type: String, index: Int = 0): ByteBuffer? {
        var matches = 0
        var pos = 0
        while (pos < limit()) {
            val wide = getInt(pos) == 1
            val size = if (wide) getLong(pos + 8).toInt() else getInt(pos)
            val header = if (wide) 16 else 8
            assertTrue(size in header..limit() - pos)
            if (getInt(pos + 4) == ByteBuffer.wrap(type.toByteArray()).int && matches++ == index) {
                return slice(pos + header, size - header)
            }
            pos += size
        }
        return null
    }
}
