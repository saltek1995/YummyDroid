package me.yummydroid.app.media

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.media.FragmentedMp4Fixture.audio
import me.yummydroid.app.media.FragmentedMp4Fixture.box
import me.yummydroid.app.media.FragmentedMp4Fixture.ints
import me.yummydroid.app.media.FragmentedMp4Fixture.movie
import me.yummydroid.app.media.FragmentedMp4Fixture.video
import me.yummydroid.app.media.FragmentedMp4Fixture.videoEntry
import org.junit.Test

class FragmentedMp4Test {
    @Test
    fun keepsDecodeOrderSignedCompositionOffsetsAndImplicitRunPosition() {
        val start = 1L shl 32
        val output = read(movie() + video(start))
        val format = output.formats.single()
        assertEquals(320, format.width)
        assertEquals(180, format.height)
        assertEquals(1000, format.timescale)
        assertContentEquals(videoEntry(), format.entry)
        assertEquals(
            listOf(
                Sample(TrackKind.VIDEO, start, start + 40, 40, true, 1),
                Sample(TrackKind.VIDEO, start + 40, start + 20, 40, false, 2),
                Sample(TrackKind.VIDEO, start + 80, start + 80, 50, false, 3),
            ),
            output.samples,
        )
    }

    @Test
    fun appliesBothEditOffsetsAndTrackFragmentDefaultsAcrossSeparateMoofs() {
        val output = read(movie(audio = true) + video() + audio() + video(130))
        assertEquals(listOf(1000, 48000), output.formats.map { it.timescale })
        // 60 movie ticks of silence at 1000 Hz, minus 800 media ticks at 48000 Hz.
        assertEquals(Sample(TrackKind.AUDIO, 2080, 2080, 1024, true, 4), output.samples[3])
        assertEquals(Sample(TrackKind.VIDEO, 130, 170, 40, true, 1), output.samples[4])
    }

    @Test
    fun rejectsMissingTracksDiscontinuitiesAndSamplesOutsideTheMediaBox() {
        for (invalid in listOf(
            movie(audio = true) + video(),
            movie(audio = true, video = false) + audio(),
            movie() + video() + video(129),
            movie() + video(dataOffsetError = -1),
            movie() + video(dataOffsetError = 1),
            movie() + video().dropLast(1).toByteArray(),
            video() + movie(),
        )) {
            assertFailsWith<IllegalArgumentException> { read(invalid) }
        }
    }

    @Test
    fun rejectsProtectedTracksAndSampleEncryptionMetadata() {
        assertFailsWith<IllegalArgumentException> { read(movie(type = "encv") + video()) }
        assertFailsWith<IllegalArgumentException> { read(movie() + video(extra = box("senc", ints(0, 0)))) }
    }

    @Test
    fun stopsBeforeReadingTheNextSampleWhenCancelled() {
        val job = Job()
        val output = Capture { job.cancel() }
        assertFailsWith<CancellationException> { read(movie() + video(), output, job) }
        assertEquals(1, output.samples.size)
    }

    private data class Sample(
        val kind: TrackKind,
        val dts: Long,
        val pts: Long,
        val duration: Int,
        val sync: Boolean,
        val lastByte: Int,
    )

    private class Capture(val onSample: () -> Unit = {}) : Mp4SampleSink {
        val formats = mutableListOf<TrackFormat>()
        val samples = mutableListOf<Sample>()
        override fun configure(format: TrackFormat) {
            formats += format
        }

        override fun sample(kind: TrackKind, data: ByteBuffer, dts: Long, pts: Long, duration: Int, sync: Boolean) {
            samples += Sample(kind, dts, pts, duration, sync, data.get(data.limit() - 1).toInt())
            onSample()
        }
    }

    private fun read(bytes: ByteArray, output: Capture = Capture(), job: Job = Job()): Capture {
        val path = Files.createTempFile("fragments", ".mp4")
        try {
            Files.write(path, bytes)
            FileChannel.open(path).use { channel ->
                channel.position(1)
                runBlocking(job) { readFragmentedMp4(channel, output) }
                assertEquals(1L, channel.position())
            }
            return output
        } finally {
            Files.deleteIfExists(path)
        }
    }
}

internal object FragmentedMp4Fixture {
    fun ints(vararg values: Int): ByteArray =
        ByteBuffer.allocate(4 * values.size).apply { values.forEach { putInt(it) } }.array()

    fun box(type: String, data: ByteArray) = ints(data.size + 8) + type.toByteArray() + data

    fun videoEntry(type: String = "avc1", width: Int = 320, height: Int = 180): ByteArray {
        val entry = ByteBuffer.allocate(78).putShort(6, 1).putShort(24, width.toShort()).putShort(26, height.toShort())
        val config = byteArrayOf(1, 66, 0, 30, -1, -31, 0, 4, 103, 66, 0, 30, 1, 0, 2, 104, -50)
        return box(type, entry.array() + box("avcC", config))
    }

    private fun audioEntry(): ByteArray {
        val entry = ByteBuffer.allocate(28).putShort(6, 1).putShort(16, 2).putShort(18, 16)
        val es = byteArrayOf(3, 22, 0, 2, 0, 4, 17, 64, 21) + ByteArray(11) + byteArrayOf(5, 2, 17, -112)
        return box("mp4a", entry.array() + box("esds", ints(0) + es))
    }

    fun movie(
        audio: Boolean = false, type: String = "avc1", video: Boolean = true, width: Int = 320, height: Int = 180,
    ): ByteArray {
        fun track(id: Int, scale: Int, handler: String, entry: ByteArray, edits: ByteArray = byteArrayOf()): ByteArray {
            val tkhd = box("tkhd", ints(3, 0, 0, id) + ByteArray(68))
            val mdhd = box("mdhd", ints(0, 0, 0, scale, 0, 0))
            val hdlr = box("hdlr", ints(0, 0) + handler.toByteArray() + ByteArray(12))
            val stsd = box("stsd", ints(0, 1) + entry)
            return box("trak", tkhd + edits + box("mdia", mdhd + hdlr + box("minf", box("stbl", stsd))))
        }
        val header = box("mvhd", ints(0, 0, 0, 1000) + ByteArray(84))
        var tracks = if (video) track(1, 1000, "vide", videoEntry(type, width, height)) else byteArrayOf()
        var defaults = if (video) box("trex", ints(0, 1, 1, 40, 6, 0x01010000)) else byteArrayOf()
        if (audio) {
            val edits = box("edts", box("elst", ints(0, 2, 60, -1, 65536, 0, 800, 65536)))
            tracks += track(2, 48000, "soun", audioEntry(), edits)
            defaults += box("trex", ints(0, 2, 1, 0, 0, 0))
        }
        return box("moov", header + tracks + box("mvex", defaults))
    }

    fun video(time: Long = 0, dataOffsetError: Int = 0, extra: ByteArray = byteArrayOf()): ByteArray {
        val tfhd = box("tfhd", ints(0x020000, 1))
        val tfdt = box("tfdt", ints(0x01000000) + ByteBuffer.allocate(8).putLong(time).array())
        val next = box("trun", ints(0x700, 1, 50, 6, 0x01010000))
        fun moof(offset: Int): ByteArray {
            val first = box("trun", ints(0x01000805, 2, offset, 0x02000000, 40, -20))
            return box("moof", box("mfhd", ints(0, 1)) + box("traf", tfhd + tfdt + first + next + extra))
        }
        val data = byteArrayOf(0, 0, 0, 2, 101, 1, 0, 0, 0, 2, 65, 2, 0, 0, 0, 2, 65, 3)
        return moof(moof(0).size + 16 + dataOffsetError) + ints(1) + "mdat".toByteArray() + ints(0, 34) + data
    }

    fun audio(): ByteArray {
        val tfhd = box("tfhd", ints(0x020038, 2, 1024, 2, 0x02000000))
        val tfdt = box("tfdt", ints(0, 0))
        fun moof(offset: Int): ByteArray {
            val run = box("trun", ints(1, 1, offset))
            return box("moof", box("mfhd", ints(0, 2)) + box("traf", tfhd + tfdt + run))
        }
        return moof(moof(0).size + 8) + box("mdat", byteArrayOf(0, 4))
    }
}
