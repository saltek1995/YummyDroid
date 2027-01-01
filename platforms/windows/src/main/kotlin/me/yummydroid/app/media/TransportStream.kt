package me.yummydroid.app.media

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Arrays
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val TS_PACKET_SIZE = 188
private const val CLOCK_WRAP = 1L shl 33

internal class MalformedTransportStream(message: String) : IOException(message)

internal fun tsCheck(valid: Boolean, message: String) {
    if (!valid) throw MalformedTransportStream(message)
}

internal fun ByteArray.tsByte(index: Int) = this[index].toInt() and 0xff
internal fun ByteArray.tsWord(index: Int) = (tsByte(index) shl 8) or tsByte(index + 1)

/** [segmentStarts] are byte offsets recorded while downloading the concatenated VOD segments. */
internal suspend fun readTransportStream(input: FileChannel, sink: Mp4SampleSink, segmentStarts: Set<Long> = emptySet()) {
    val context = currentCoroutineContext()
    context.ensureActive()
    val size = input.size()
    tsCheck(size > 0 && size % TS_PACKET_SIZE == 0L, "Incomplete MPEG-TS packet")
    tsCheck(segmentStarts.all { it in 0 until size && it % TS_PACKET_SIZE == 0L }, "Invalid MPEG-TS segment offset")
    val stream = TransportStream(AvcAacSamples(sink))
    val block = ByteBuffer.allocate(256 * TS_PACKET_SIZE)
    val packet = TsPacket(block.array())
    var position = 0L
    for (segmentEnd in segmentStarts.sorted() + size) {
        if (segmentEnd == 0L) continue
        while (position < segmentEnd) {
            context.ensureActive()
            block.clear().limit(minOf(segmentEnd - position, block.capacity().toLong()).toInt())
            while (block.hasRemaining()) {
                val read = input.read(block, position)
                tsCheck(read > 0, "Truncated MPEG-TS input")
                position += read
            }
            for (start in 0 until block.limit() step TS_PACKET_SIZE) {
                packet.start = start
                stream.packet(packet)
            }
        }
        stream.endSegment()
    }
    context.ensureActive()
    stream.finish()
}

/** A reusable view into the input block. Consumers finish each packet before advancing [start]. */
internal class TsPacket(val bytes: ByteArray) {
    var start = 0
    val end get() = start + TS_PACKET_SIZE
    private val flags get() = bytes.tsWord(start + 1)
    private val control get() = bytes.tsByte(start + 3)
    val pid get() = flags and 0x1fff
    val unitStart get() = flags and 0x4000 != 0
    val counter get() = control and 15
    val payload get() = control and 0x10 != 0
    val padding get() = payload && offset == end
    var offset = 0
        private set

    fun validate(seen: Boolean) {
        val adaptation = control and 0x20 != 0
        tsCheck(bytes.tsByte(start) == 0x47 && flags and 0x8000 == 0, "Damaged MPEG-TS packet")
        tsCheck(control and 0xc0 == 0, "Scrambled MPEG-TS packet")
        tsCheck(payload || (adaptation && !unitStart), "Invalid MPEG-TS packet flags")
        offset = start + 4
        if (adaptation) {
            val length = bytes.tsByte(offset++)
            tsCheck(if (payload) offset + length <= end else offset + length == end, "Invalid MPEG-TS adaptation length")
            if (length > 0) validateAdaptation(bytes, offset, offset + length, seen)
            offset += length
        }
    }

    // Some muxers bump the payload counter to 15 with empty packets at the end of each track.
    fun validatePadding(tables: TsTables) {
        tsCheck(!unitStart && (pid == tables.videoPid || pid == tables.audioPid) && bytes.tsByte(start + 5) == 0 &&
            (start + 6 until end).all { bytes.tsByte(it) == 0xff }, "Invalid MPEG-TS padding")
    }
}

private class TransportStream(private val samples: AvcAacSamples) {
    private val tables = TsTables()
    private val continuity = arrayOfNulls<Continuity>(8192)
    private val clock = TransportClock()
    private val video = PesBuffer(true, clock, samples::video)
    private val audio = PesBuffer(false, clock) { data, _, pts -> samples.audio(data, pts) }
    private var canRestart = false
    private var restarted = false

    fun endSegment() {
        tables.finish()
        for (pid in intArrayOf(0, tables.pmtPid, tables.videoPid, tables.audioPid)) {
            if (pid < 0) continue
            val sequence = continuity[pid]
            tsCheck(!restarted || sequence?.started == true, "Incomplete MPEG-TS segment restart")
            sequence?.endSegment()
        }
        canRestart = true
        restarted = false
    }

    fun packet(packet: TsPacket) {
        val pid = packet.pid
        packet.validate(continuity[pid] != null)
        if (packet.padding) packet.validatePadding(tables)
        if (tables.ignored(pid)) return
        val sequence = continuity[pid] ?: Continuity().also { continuity[pid] = it }
        if (!sequence.started && canRestart) checkRestart(packet, sequence)
        if (!sequence.accept(packet)) return
        when (pid) {
            tables.videoPid -> video.packet(packet)
            tables.audioPid -> audio.packet(packet)
            else -> tables.packet(packet)
        }
    }

    // Independent segments reset all counters together, starting with PAT, PMT and new PES.
    // A natural wrap to zero is ambiguous until a counter actually breaks continuity.
    private fun checkRestart(packet: TsPacket, sequence: Continuity) {
        canRestart = packet.unitStart && packet.counter == 0 && when (packet.pid) {
            0 -> true
            tables.pmtPid -> continuity[0]?.started == true
            else -> continuity[tables.pmtPid]?.started == true
        }
        tsCheck(canRestart || !restarted, "Inconsistent MPEG-TS segment restart")
        if (canRestart && sequence.restartAtZero(packet)) restarted = true
    }

    fun finish() {
        video.finish()
        if (tables.audioPid >= 0) audio.finish()
        samples.finish()
    }
}

private fun validateAdaptation(bytes: ByteArray, offset: Int, end: Int, seen: Boolean) {
    val flags = bytes.tsByte(offset)
    tsCheck(!seen || flags and 0x80 == 0, "Discontinuous MPEG-TS stream")
    var at = offset + 1
    if (flags and 0x10 != 0) at += 6 // PCR
    if (flags and 0x08 != 0) at += 6 // OPCR
    if (flags and 0x04 != 0) at++ // Splice countdown
    if (flags and 0x02 != 0) {
        tsCheck(at < end, "Missing MPEG-TS private data length")
        at += 1 + bytes.tsByte(at)
    }
    if (flags and 0x01 != 0) {
        tsCheck(at < end, "Missing MPEG-TS adaptation extension length")
        at += 1 + bytes.tsByte(at)
    }
    tsCheck(at <= end, "Truncated MPEG-TS adaptation field")
}

private class Continuity {
    private val previous = ByteArray(TS_PACKET_SIZE)
    private var counter = -1
    private var canRepeat = false
    private var padding = false
    var started = false
        private set

    fun endSegment() {
        tsCheck(!padding || counter == 15, "Incomplete MPEG-TS padding")
        padding = false
        started = false
    }

    fun restartAtZero(packet: TsPacket): Boolean {
        if (counter == -1 || counter == 15) return false // First packet or natural wrap.
        if (counter == 0 && duplicate(packet)) return false // Let accept discard the retransmission.
        counter = -1
        canRepeat = false
        return true
    }

    private fun duplicate(packet: TsPacket) = canRepeat &&
        Arrays.equals(previous, 0, previous.size, packet.bytes, packet.start, packet.end)

    private fun startPacket(packet: TsPacket) {
        tsCheck(!padding || packet.padding, "Unexpected packet after MPEG-TS padding")
        tsCheck(!packet.padding || (started && packet.counter != 0), "Unexpected MPEG-TS padding")
        started = true
        padding = packet.padding
    }

    // Adaptation-only packets keep the previous count. One identical retransmission
    // is legal and must not append the same bytes to the elementary stream twice.
    fun accept(packet: TsPacket): Boolean {
        startPacket(packet)
        if (counter >= 0) {
            if (packet.payload && packet.counter == counter && duplicate(packet)) {
                canRepeat = false
                return false
            }
            val expected = if (packet.payload) (counter + 1) and 15 else counter
            tsCheck(packet.counter == expected, "MPEG-TS packet loss")
        }
        counter = packet.counter
        canRepeat = packet.payload
        if (packet.payload) packet.bytes.copyInto(previous, 0, packet.start, packet.end)
        return packet.payload && !padding
    }
}

// Pick the closest 33-bit epoch to the preceding decode timestamp across *both*
// tracks. PTS can move backwards for B frames and can wrap before its own DTS.
private fun nearestTimestamp(raw: Long, reference: Long): Long {
    val half = CLOCK_WRAP / 2
    return reference + ((raw - reference + half) and (CLOCK_WRAP - 1)) - half
}

private class TransportClock {
    private var reference: Long? = null

    fun decode(raw: Long): Long {
        val value = reference?.let { nearestTimestamp(raw, it) } ?: raw
        reference = value
        return value
    }
}

/** PES headers may themselves cross packet boundaries. Keep at most one PES per track. */
private class PesBuffer(
    private val video: Boolean,
    private val clock: TransportClock,
    private val consume: (ByteArray, Long, Long) -> Unit,
) : ByteArrayOutputStream() {
    private val limit = if (video) 32 * 1024 * 1024 else 65535 + 6
    private var previousDts: Long? = null

    fun packet(packet: TsPacket) {
        if (packet.unitStart && count > 0) finish()
        tsCheck(packet.unitStart || count > 0, "Unexpected MPEG-TS PES continuation")
        val size = packet.end - packet.offset
        tsCheck(count + size <= limit, "Oversized MPEG-TS PES")
        write(packet.bytes, packet.offset, size)
        if (count >= 6) {
            val length = buf.tsWord(4)
            tsCheck(if (length == 0) video else count <= length + 6, "Invalid MPEG-TS PES length")
        }
    }

    private fun validateHeader() {
        tsCheck(count >= 9 && buf.tsWord(0) == 0 && buf.tsByte(2) == 1, "Missing MPEG-TS PES header")
        val stream = buf.tsByte(3)
        tsCheck(if (video) stream in 0xe0..0xef else stream in 0xc0..0xdf, "Unexpected MPEG-TS PES stream")
        val length = buf.tsWord(4)
        tsCheck(length == 0 || count == length + 6, "Truncated MPEG-TS PES")
        tsCheck(buf.tsByte(6) and 0xf0 == 0x80, "Unsupported or scrambled MPEG-TS PES")
    }

    fun finish() {
        validateHeader()
        val timing = buf.tsByte(7) ushr 6
        val offset = 9 + buf.tsByte(8)
        tsCheck(timing >= 2 && offset >= (if (timing == 3) 19 else 14) && offset < count,
            "Missing MPEG-TS timestamps or payload")
        val rawPts = timestamp(9, timing)
        val dts = clock.decode(if (timing == 3) timestamp(14, 1) else rawPts)
        val pts = nearestTimestamp(rawPts, dts)
        tsCheck(video || pts == dts, "Unexpected MPEG-TS audio composition offset")
        tsCheck(previousDts?.let { dts > it } != false, "Non-increasing MPEG-TS decode timestamps")
        previousDts = dts
        consume(buf.copyOfRange(offset, count), dts, pts)
        reset()
    }

    private fun timestamp(index: Int, prefix: Int): Long {
        val first = buf.tsByte(index)
        val middle = buf.tsWord(index + 1)
        val last = buf.tsWord(index + 3)
        tsCheck(first ushr 4 == prefix && first and middle and last and 1 == 1, "Invalid MPEG-TS timestamp markers")
        return ((first.toLong() and 14) shl 29) or ((middle.toLong() ushr 1) shl 15) or (last.toLong() ushr 1)
    }
}
