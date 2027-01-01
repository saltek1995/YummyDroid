package me.yummydroid.app.media

import java.nio.ByteBuffer
import java.util.HexFormat
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TransportStreamTest {
    @get:Rule val folder = TemporaryFolder()

    // One program on PID 4096. Each section includes its pointer field and MPEG-2 CRC.
    private val pat = hex("0000b00d0001c100000001f0002ab104b2")
    private val videoMap = hex("0002b0120001c10000e100f0001be100f00015bd4d56")
    private val avMap = hex("0002b01c0001c10000e100f0001be100f0000fe101f00015e102f000c441aed9")
    private val video = hex(
        "000000016764000cacd941419f9f011000000300100000030300f1429960" +
            "0000000168ebe3cb22c0000001658884",
    )
    private val frame = hex("fff14c8001bffc211004608c1c")

    @Test
    fun keepsAudioAndReorderedPicturesOnOneTimelineAcrossTimestampWrap() {
        val wrap = 1L shl 33
        val aac = hex("000001c00022808005") + stamp(2, 1800) + frame + frame
        val sink = read(
            packet(0, pat), packet(4096, avMap),
            packet(256, picture(wrap - 2700, 900)),
            packet(257, aac),
            packet(258, "ID3".encodeToByteArray()),
            packet(0, pat, 1), packet(4096, avMap, 1),
            packet(256, picture(900, 8100), 1),
            packet(256, picture(4500, 4500), 2),
        )
        assertEquals(listOf(wrap - 2700, wrap + 900, wrap + 4500), sink.videoDts)
        assertEquals(listOf(wrap + 900, wrap + 8100, wrap + 4500), sink.videoPts)
        val firstAudio = ((wrap + 1800) * 48000 + 45000) / 90000
        assertEquals(listOf(firstAudio, firstAudio + 1024), sink.audioPts)
    }

    @Test
    fun assemblesSplitTablesAndVideoHeaderWithoutDuplicatingRetransmittedBytes() {
        val pes = picture(9000, 9000)
        val tail = packet(256, pes.copyOfRange(7, pes.size), 0, start = false)
        val padding = packet(0x1fff, byteArrayOf(0))
        val sink = read(
            packet(0, pat.copyOf(4), 15),
            packet(0, byteArrayOf(13) + pat.copyOfRange(4, pat.size) + pat.copyOfRange(1, pat.size)),
            packet(4096, videoMap.copyOf(3)),
            packet(4096, videoMap.copyOfRange(3, videoMap.size), 1, start = false),
            *Array(251) { padding }, // Put the split PES header across the 256-packet read boundary.
            packet(256, pes.copyOf(7), 15),
            packet(256, byteArrayOf(), 15, start = false),
            tail, tail,
        )
        assertEquals(listOf(9000L), sink.videoDts)
        assertEquals(emptyList(), sink.audioPts)
    }

    @Test
    fun acceptsCoordinatedCounterRestartsOnlyAtRecordedSegmentBoundaries() {
        val first = arrayOf(packet(0, pat, 4), packet(4096, videoMap, 4), packet(256, picture(0, 0), 5))
        val boundary = first.size * 188L
        val tables = arrayOf(packet(17, byteArrayOf(0)), packet(0, pat), packet(4096, videoMap))
        val second = packet(256, picture(3000, 3000))
        val sink = read(*first, *tables, second, segmentStarts = setOf(0L, boundary))
        assertEquals(listOf(0L, 3000L), sink.videoDts)

        for (starts in listOf(emptySet(), setOf(boundary - 188), setOf(boundary + 1))) {
            assertFailsWith<MalformedTransportStream> { read(*first, *tables, second, segmentStarts = starts) }
        }
        for (invalid in listOf(
            emptyArray(), // missing track after a table reset
            arrayOf(packet(256, picture(3000, 3000), 6)), // only tables reset
            arrayOf(packet(256, picture(3000, 3000), start = false)), // continuation
            arrayOf(packet(256, picture(0, 0))), // clock reset
            arrayOf(second, packet(256, picture(6000, 6000), 2)), // skipped within segment
        )) {
            assertFailsWith<MalformedTransportStream> { read(*first, *tables, *invalid, segmentStarts = setOf(boundary)) }
        }
    }

    @Test
    fun supportsNaturalTableCounterWrapWithAndWithoutMediaRestart() {
        for (next in listOf(0, 6)) {
            val sink = read(
                packet(0, pat, 15), packet(4096, videoMap, 15), packet(256, picture(0, 0), 5),
                packet(0, pat), packet(4096, videoMap), packet(256, picture(3000, 3000), next),
                segmentStarts = setOf(3 * 188L),
            )
            assertEquals(listOf(0L, 3000L), sink.videoDts)
        }
    }

    @Test
    fun repeatedZeroCountersDoNotForceAnOtherwiseContinuousSegmentToRestart() {
        val tables = arrayOf(packet(0, pat), packet(4096, videoMap))
        val first = packet(256, picture(0, 0), 5)
        val next = packet(256, picture(3000, 3000), 6)
        val boundary = setOf(3 * 188L)
        val sink = read(*tables, first, *tables, next, segmentStarts = boundary)
        assertEquals(listOf(0L, 3000L), sink.videoDts)
        assertFailsWith<MalformedTransportStream> {
            read(*tables, first, *tables, tables.first(), next, segmentStarts = boundary)
        }
    }

    @Test
    fun explicitlyMappedPidsTakePrecedenceOverReservedSystemPids() {
        val tables = TsTables()
        // Network information followed by one program on PID 17 with AVC, AAC and ID3.
        val programs = hex("0000b0110001c100000000e0100001e011046f638d")
        val streams = hex("0002b01c0001c10000e012f0001be012f0000fe013f00015e100f00037be4f24")
        assertTrue(tables.ignored(17))
        tables.packet(tablePacket(0, programs))
        assertFalse(tables.ignored(17))
        tables.packet(tablePacket(17, streams))
        tables.finish()
        assertEquals(18, tables.videoPid)
        assertEquals(19, tables.audioPid)
        for (pid in listOf(0, 17, 18, 19, 257)) assertFalse(tables.ignored(pid))
        for (pid in listOf(1, 16, 20, 31, 256, 0x1fff)) assertTrue(tables.ignored(pid))
        assertFailsWith<MalformedTransportStream> { tables.packet(tablePacket(0, pat)) }
    }

    @Test
    fun rejectsNetworksWithoutAProgramAndPidCollisionsEvenWithValidCrc() {
        for (programs in listOf(
            "0000b0110001c100000001f0000002f00120827a4d", // Multiple programs.
            "0000b00d0001c100000000e0107729e856", // Network information only.
        )) {
            assertFailsWith<MalformedTransportStream> { TsTables().packet(tablePacket(0, hex(programs))) }
        }
        for (map in listOf(
            "0002b0170001c10000e012f0001be012f0000fe012f00020e415ca", // Reused AVC PID.
            "0002b0120001c10000e012f0001be011f0003d19072f", // Program map PID.
        )) {
            val tables = TsTables()
            tables.packet(tablePacket(0, hex("0000b0110001c100000000e0100001e011046f638d")))
            assertFailsWith<MalformedTransportStream> { tables.packet(tablePacket(17, hex(map))) }
        }
    }

    @Test
    fun assemblesEverySplitOfTheHeaderAndBodyAndChecksContinuationStuffing() {
        for (split in 2 until pat.size) {
            val tables = TsTables()
            tables.packet(tablePacket(0, pat.copyOf(split)))
            val tail = pat.copyOfRange(split, pat.size)
            tables.packet(tablePacket(0, tail + byteArrayOf(-1, -1), start = false))
            assertEquals(4096, tables.pmtPid)
        }
        val tables = TsTables()
        tables.packet(tablePacket(0, pat.copyOf(2)))
        assertFailsWith<MalformedTransportStream> {
            tables.packet(tablePacket(0, pat.copyOfRange(2, pat.size) + byteArrayOf(-1, 0), start = false))
        }
    }

    private fun tablePacket(pid: Int, data: ByteArray, start: Boolean = true) =
        TsPacket(packet(pid, data, start = start)).apply { validate(seen = false) }

    @Test
    fun acceptsOnlyPureTrailingStuffingThatAdvancesTheTrackCounterToFifteen() {
        val first = arrayOf(packet(0, pat), packet(4096, videoMap), packet(256, picture(0, 0), 13))
        val pad14 = packet(256, byteArrayOf(), start = false).apply { this[3] = 0x3e }
        val pad15 = pad14.clone().apply { this[3] = 0x3f }
        val next = packet(256, picture(3000, 3000))
        val sink = read(
            *first, pad14, pad15, packet(0, pat, 1), packet(4096, videoMap, 1), next,
            segmentStarts = setOf(5 * 188L),
        )
        assertEquals(listOf(0L, 3000L), sink.videoDts)
        for (invalid in listOf(
            arrayOf(pad14), arrayOf(pad15), arrayOf(pad14, pad15, next),
            arrayOf(pad14.clone().apply { this[1] = 0x41 }, pad15), // unit start
            arrayOf(pad14.clone().apply { this[5] = 0x10 }, pad15), // flags
            arrayOf(pad14.clone().apply { this[lastIndex] = 0 }, pad15), // data
        )) {
            assertFailsWith<MalformedTransportStream> { read(*first, *invalid) }
        }
    }

    @Test
    fun rejectsDamagedScrambledAndIncompletePackets() {
        val first = packet(256, picture(0, 0))
        val second = packet(256, picture(3000, 3000), 1)
        for (invalid in listOf(
            second.copyOf(187),
            second.clone().apply { this[0] = 0 },
            second.clone().apply { this[1] = 0xc1.toByte() }, // transport error
            second.clone().apply { this[3] = 0xb1.toByte() }, // scrambled
            second.clone().apply { this[3] = 0x32 }, // skipped packet
            second.clone().apply { this[3] = 0x30 }, // counter reused with different data
            second.clone().apply { this[4] = 183.toByte() },
            second.clone().apply { this[5] = 0x80.toByte() }, // discontinuity
        )) {
            assertFailsWith<MalformedTransportStream> { read(packet(0, pat), packet(4096, videoMap), first, invalid) }
        }
    }

    @Test
    fun rejectsAProgramMapOnAnUnannouncedPidEvenWhenTheExpectedMapFollows() {
        assertFailsWith<MalformedTransportStream> {
            read(packet(0, pat), packet(4097, videoMap), packet(4096, videoMap), packet(256, picture(0, 0)))
        }
    }

    @Test
    fun rejectsUnsupportedChangedAndDamagedProgramMaps() {
        val maps = listOf(
            hex("0002b0120001c10000e100f00024e100f0002f006ee7"), // HEVC
            hex("0002b0170001c10000e100f0001be100f0001be101f0008c623414"), // second AVC
            hex("0002b01c0001c10000e100f0001be100f0000fe101f0000fe102f000946068c9"), // second AAC
            videoMap.clone().apply { this[lastIndex] = 0 }, // CRC
        )
        val picture = packet(256, picture(0, 0))
        for (map in maps) {
            assertFailsWith<MalformedTransportStream> { read(packet(0, pat), packet(4096, map), picture) }
        }
        assertFailsWith<MalformedTransportStream> { read(packet(0, pat), packet(4096, avMap), picture) }
        assertFailsWith<MalformedTransportStream> {
            read(packet(0, pat), packet(4096, avMap), picture, packet(4096, videoMap, 1))
        }
    }

    @Test
    fun rejectsDamagedPesHeadersAndMissingDeclaredBytes() {
        for (pes in listOf(
            picture(0, 0).apply { this[2] = 0 },
            picture(0, 0).apply { this[5] = size.toByte() },
            picture(0, 0).apply { this[6] = 0xa0.toByte() },
            picture(0, 0).apply { this[8] = 5 },
            picture(0, 0).apply { this[13] = 0 },
        )) {
            assertFailsWith<MalformedTransportStream> { read(packet(0, pat), packet(4096, videoMap), packet(256, pes)) }
        }
    }

    private fun hex(value: String) = HexFormat.of().parseHex(value)

    private fun picture(dts: Long, pts: Long) =
        hex("000001e0000080c00a") + stamp(3, pts) + stamp(1, dts) + video

    private fun stamp(prefix: Int, time: Long) = byteArrayOf(
        ((prefix shl 4) or ((time ushr 29).toInt() and 14) or 1).toByte(),
        (time ushr 22).toByte(), ((time ushr 14) or 1).toByte(),
        (time ushr 7).toByte(), ((time shl 1) or 1).toByte(),
    )

    private fun packet(pid: Int, data: ByteArray, counter: Int = 0, start: Boolean = true): ByteArray {
        require(data.size < 183)
        val bytes = ByteArray(188) { -1 }
        bytes[0] = 0x47
        bytes[1] = ((pid ushr 8) or if (start) 0x40 else 0).toByte()
        bytes[2] = pid.toByte()
        bytes[3] = ((if (data.isEmpty()) 0x20 else 0x30) or counter).toByte()
        bytes[4] = (183 - data.size).toByte()
        bytes[5] = 0
        data.copyInto(bytes, bytes.size - data.size)
        return bytes
    }

    private fun read(vararg packets: ByteArray, segmentStarts: Set<Long> = emptySet()): RecordingSink = runBlocking {
        val file = folder.newFile()
        file.outputStream().use { output -> packets.forEach { output.write(it) } }
        val sink = RecordingSink()
        file.inputStream().use { readTransportStream(it.channel, sink, segmentStarts) }
        sink
    }

    private class RecordingSink : Mp4SampleSink {
        val videoDts = mutableListOf<Long>()
        val videoPts = mutableListOf<Long>()
        val audioPts = mutableListOf<Long>()

        override fun configure(format: TrackFormat) = Unit

        override fun sample(kind: TrackKind, data: ByteBuffer, dts: Long, pts: Long, duration: Int, sync: Boolean) {
            if (kind == TrackKind.VIDEO) {
                videoDts += dts
                videoPts += pts
            } else {
                audioPts += pts
            }
        }
    }
}
