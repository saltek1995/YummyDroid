package me.yummydroid.app.media

import java.nio.ByteBuffer
import java.util.HexFormat
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Test

class AvcAacSamplesTest {
    // Parameter sets from local synthetic 320x180 High and 854x478 Baseline encodes.
    private val sps = "6764000cacd941419f9f011000000300100000030300f1429960"
    private val pps = "68ebe3cb22c0"
    private val key = "00000001${sps}000001${pps}000001658884"
    private val adts = "fff14c80015ffcaabbcc"
    private val sink = Capture()
    private val samples = AvcAacSamples(sink)

    @Test
    fun convertsAnnexBAndRetainsReorderedPresentationTimesWithoutAudio() {
        samples.video(hex("0000000109f0000001060580" + key + "0000"), 126000, 133500)
        samples.video(hex("000001419a226c"), 129750, 144750)
        samples.video(hex("00000001019e4179"), 133500, 137250)
        samples.video(hex(key), 137250, 141000)
        samples.finish()

        val format = sink.formats.single()
        assertEquals(TrackKind.VIDEO, format.kind)
        assertEquals(90_000, format.timescale)
        assertEquals(320, format.width)
        assertEquals(180, format.height)
        val entry = ByteBuffer.wrap(format.entry)
        assertEquals(entry.capacity(), entry.int)
        assertEquals("avc1", String(format.entry, 4, 4))
        assertEquals(320, entry.getShort(32).toInt())
        assertEquals(180, entry.getShort(34).toInt())
        assertEquals(entry.capacity() - 86, entry.getInt(86))
        assertEquals("avcC", String(format.entry, 90, 4))
        assertContentEquals(
            hex("0164000cffe1001a${sps}010006${pps}fdf8f800"),
            format.entry.copyOfRange(94, format.entry.size),
        )
        assertContentEquals(hex("0000000306058000000003658884"), sink.frames.first().bytes)
        assertContentEquals(hex("00000004419a226c"), sink.frames[1].bytes)
        assertEquals(listOf(true, false, false, true), sink.frames.map { it.sync })
        assertEquals(listOf(126000L, 129750L, 133500L, 137250L), sink.frames.map { it.dts })
        assertEquals(listOf(133500L, 144750L, 137250L, 141000L), sink.frames.map { it.pts })
    }

    @Test
    fun baselineCroppingUsesBothAxes() {
        val sequence = "6742c01ed900d83de6ac0440000003004000000c03c58b92"
        samples.video(hex("000001${sequence}00000168cb83cb20000001658884"), 0, 0)
        samples.finish()
        assertEquals(854, sink.formats.single().width)
        assertEquals(478, sink.formats.single().height)
    }

    @Test
    fun keepsMultipleSlicesOfOneIdrPictureAndRejectsMixedOrEmptyNals() {
        // first_mb_in_slice = 1, slice_type = I, pic_parameter_set_id = 0
        samples.video(hex(key + "000001654e0000"), 0, 0)
        assertContentEquals(hex("0000000365888400000002654e"), sink.frames.single().bytes)
        for (invalid in listOf(
            "ff$key", key + "000001414e", key + "00000109f0", key + "000001$sps",
            key + "000001428884", // Unsupported slice data partition A.
            key + "0000010000010605", key + "0000010600",
        )) {
            assertFailsWith<MalformedTransportStream>(invalid) { samples.video(hex(invalid), 1, 1) }
        }
        assertEquals(1, sink.frames.size)
    }

    @Test
    fun limitsNalCountIncludingParameterSetsAndDiscardedFiller() {
        val filler = "0000010c80"
        val atLimit = key + filler.repeat(4096 - 3)
        samples.video(hex(atLimit), 0, 0)
        assertContentEquals(hex("00000003658884"), sink.frames.single().bytes)
        assertFailsWith<MalformedTransportStream> { samples.video(hex(atLimit + filler), 1, 1) }
        assertEquals(1, sink.frames.size)
    }

    @Test
    fun unpacksAdtsIncludingCrcAndPreservesAudioLead() {
        samples.audio(hex(adts + "fff04c80019ffc0102112233"), 131580)
        samples.video(hex(key), 126000, 133500)
        samples.finish()
        val format = sink.formats.single { it.kind == TrackKind.AUDIO }
        assertEquals(48000, format.timescale)
        val entry = ByteBuffer.wrap(format.entry)
        assertEquals(entry.capacity(), entry.int)
        assertEquals("mp4a", String(format.entry, 4, 4))
        assertEquals(2, entry.getShort(24).toInt())
        assertEquals(48000, entry.getInt(32) ushr 16)
        assertEquals(entry.capacity() - 36, entry.getInt(36))
        assertEquals("esds", String(format.entry, 40, 4))
        assertEquals(0x1190, entry.getShort(70).toInt())
        val audio = sink.frames.filter { it.kind == TrackKind.AUDIO }
        assertContentEquals(hex("aabbcc"), audio.first().bytes)
        assertContentEquals(hex("112233"), audio.last().bytes)
        assertEquals(listOf(70176L, 71200L), audio.map { it.pts })
        assertTrue(audio.all { it.dts == it.pts && it.duration == 1024 && it.sync })
        assertEquals(133500L, sink.frames.last().pts)
    }

    @Test
    fun roundsUnwrapped44100HzPresentationTimesWithoutAccumulatingDrift() {
        val frame = hex("fff15080015ffcaabbcc")
        val start = 9_000_000_001L
        repeat(30) { i -> samples.audio(frame, start + (i * 1024L * 90000 + 22050) / 44100) }
        assertEquals(44100, sink.formats.single().timescale)
        assertEquals(List(30) { 4_410_000_000L + it * 1024 }, sink.frames.map { it.pts })
        assertFailsWith<MalformedTransportStream> { samples.audio(frame, start + 90000) }
    }

    @Test
    fun crcProtectedAdtsMustContainDataAfterTheEntireHeader() {
        for (invalid in listOf("fff04c80013ffc0102", "fff04c80015ffc0102")) {
            assertFailsWith<MalformedTransportStream> { samples.audio(hex(invalid), 0) }
        }
        assertTrue(sink.formats.isEmpty())
        samples.audio(hex("fff04c80015ffc0102ff"), 0)
        assertContentEquals(byteArrayOf(-1), sink.frames.single().bytes)
    }

    @Test
    fun rejectsMissingIncompleteAndChangingAvc() {
        assertFailsWith<MalformedTransportStream> { samples.finish() }
        for (broken in listOf(
            "000001658884", "000001${sps}000001658884", "000001${sps}000001${pps}",
            key.replace(sps, "6764000c"), key.replace(sps, "6764000c000000000080"),
            key.replace("658884", "419a22"), key + "000001", key + "000001658884",
            key.replace("658884", "e58884"), key.replace("658884", "6588"),
            key.replace(pps, "68ff"), key.replace("658884", "058884"), key.replace("658884", "659a22"),
        )) {
            assertFailsWith<MalformedTransportStream>(broken) { AvcAacSamples(Capture()).video(hex(broken), 0, 0) }
        }
        samples.video(hex(key), 0, 0)
        assertFailsWith<MalformedTransportStream> { samples.video(hex(key.replace("64000c", "64000d")), 1, 1) }
        assertFailsWith<MalformedTransportStream> { samples.video(hex(key.replace(pps, "68ebe3cb20")), 1, 1) }
    }

    @Test
    fun rejectsInvalidAdtsOrChangedConfiguration() {
        for (broken in listOf(
            adts.dropLast(2), adts + "ff", adts.replace("fff1", "fff3"),
            adts.replace("4c", "7c"), adts.replace("4c", "8c"), adts.replace("fc", "fd"),
            adts.replace("80", "00"), adts.replace("015f", "00ff"),
        )) {
            assertFailsWith<MalformedTransportStream>(broken) { AvcAacSamples(Capture()).audio(hex(broken), 0) }
        }
        samples.audio(hex(adts), 0)
        assertFailsWith<MalformedTransportStream> { samples.audio(hex(adts.replace("4c", "50")), 1920) }
        assertFailsWith<MalformedTransportStream> { samples.finish() }
    }

    private fun hex(value: String) = HexFormat.of().parseHex(value)

    private data class Frame(
        val kind: TrackKind,
        val bytes: ByteArray,
        val dts: Long,
        val pts: Long,
        val duration: Int,
        val sync: Boolean,
    )

    private class Capture : Mp4SampleSink {
        val formats = mutableListOf<TrackFormat>()
        val frames = mutableListOf<Frame>()

        override fun configure(format: TrackFormat) {
            formats.add(format)
        }

        override fun sample(kind: TrackKind, data: ByteBuffer, dts: Long, pts: Long, duration: Int, sync: Boolean) {
            val bytes = ByteArray(data.remaining())
            data.get(bytes)
            frames.add(Frame(kind, bytes, dts, pts, duration, sync))
        }
    }
}
