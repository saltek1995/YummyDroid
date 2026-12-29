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
                stream.packet(block.array(), start)
            }
        }
        stream.endSegment()
    }
    context.ensureActive()
    stream.finish()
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

    fun packet(bytes: ByteArray, start: Int) {
        val flags = bytes.tsWord(start + 1)
        val pid = flags and 0x1fff
        val unitStart = flags and 0x4000 != 0
        val control = bytes.tsByte(start + 3)
        val payload = control and 0x10 != 0
        val adaptation = control and 0x20 != 0
        tsCheck(bytes.tsByte(start) == 0x47 && flags and 0x8000 == 0, "Damaged MPEG-TS packet")
        tsCheck(control and 0xc0 == 0, "Scrambled MPEG-TS packet")
        tsCheck(payload || (adaptation && !unitStart), "Invalid MPEG-TS packet flags")
        val end = start + TS_PACKET_SIZE
        var offset = start + 4
        if (adaptation) {
            val length = bytes.tsByte(offset++)
            tsCheck(if (payload) offset + length <= end else offset + length == end, "Invalid MPEG-TS adaptation length")
            if (length > 0) validateAdaptation(bytes, offset, offset + length, continuity[pid] != null)
            offset += length
        }
        // Some muxers bump the payload counter to 15 with empty packets at the end of each track.
        val padding = payload && offset == end
        if (padding) {
            tsCheck(!unitStart && (pid == tables.videoPid || pid == tables.audioPid) && bytes.tsByte(start + 5) == 0 &&
                (start + 6 until end).all { bytes.tsByte(it) == 0xff }, "Invalid MPEG-TS padding")
        }
        if (tables.ignored(pid)) return
        val sequence = continuity[pid] ?: Continuity().also { continuity[pid] = it }
        val next = control and 15
        if (!sequence.started && canRestart) {
            // Independent segments reset all counters together, starting with PAT, PMT and new PES.
            // A natural wrap to zero is ambiguous until a counter actually breaks continuity.
            canRestart = unitStart && next == 0 && when (pid) {
                0 -> true
                tables.pmtPid -> continuity[0]?.started == true
                else -> continuity[tables.pmtPid]?.started == true
            }
            tsCheck(canRestart || !restarted, "Inconsistent MPEG-TS segment restart")
            if (canRestart && sequence.restartAtZero(bytes, start)) restarted = true
        }
        if (!sequence.accept(bytes, start, next, payload, padding)) return
        when (pid) {
            tables.videoPid -> video.packet(bytes, offset, end, unitStart)
            tables.audioPid -> audio.packet(bytes, offset, end, unitStart)
            else -> tables.packet(pid, bytes, offset, end, unitStart)
        }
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

    fun restartAtZero(bytes: ByteArray, start: Int): Boolean {
        if (counter == -1 || counter == 15 || (counter == 0 && duplicate(bytes, start))) return false
        counter = -1
        canRepeat = false
        return true
    }

    private fun duplicate(bytes: ByteArray, start: Int) = canRepeat &&
        Arrays.equals(previous, 0, previous.size, bytes, start, start + TS_PACKET_SIZE)

    // Adaptation-only packets keep the previous count. One identical retransmission
    // is legal and must not append the same bytes to the elementary stream twice.
    fun accept(bytes: ByteArray, start: Int, next: Int, payload: Boolean, empty: Boolean): Boolean {
        tsCheck(!padding || empty, "Unexpected packet after MPEG-TS padding")
        tsCheck(!empty || (started && next != 0), "Unexpected MPEG-TS padding")
        started = true
        padding = empty
        if (counter >= 0) {
            if (payload && next == counter && duplicate(bytes, start)) {
                canRepeat = false
                return false
            }
            val expected = if (payload) (counter + 1) and 15 else counter
            tsCheck(next == expected, "MPEG-TS packet loss")
        }
        counter = next
        canRepeat = payload
        if (payload) bytes.copyInto(previous, 0, start, start + TS_PACKET_SIZE)
        return payload && !empty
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

    fun packet(bytes: ByteArray, offset: Int, end: Int, start: Boolean) {
        if (start && count > 0) finish()
        tsCheck(start || count > 0, "Unexpected MPEG-TS PES continuation")
        tsCheck(count + end - offset <= limit, "Oversized MPEG-TS PES")
        write(bytes, offset, end - offset)
        if (count >= 6) {
            val length = buf.tsWord(4)
            tsCheck(if (length == 0) video else count <= length + 6, "Invalid MPEG-TS PES length")
        }
    }

    fun finish() {
        tsCheck(count >= 9 && buf.tsWord(0) == 0 && buf.tsByte(2) == 1, "Missing MPEG-TS PES header")
        val stream = buf.tsByte(3)
        tsCheck(if (video) stream in 0xe0..0xef else stream in 0xc0..0xdf, "Unexpected MPEG-TS PES stream")
        val length = buf.tsWord(4)
        tsCheck(length == 0 || count == length + 6, "Truncated MPEG-TS PES")
        tsCheck(buf.tsByte(6) and 0xf0 == 0x80, "Unsupported or scrambled MPEG-TS PES")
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
