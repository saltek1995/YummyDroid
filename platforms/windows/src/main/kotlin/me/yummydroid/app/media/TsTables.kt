package me.yummydroid.app.media

/** One HLS program, with a stable set of elementary streams across segments. */
internal class TsTables {
    private val pat = SectionBuffer(0x00, ::readPat)
    private val pmt = SectionBuffer(0x02, ::readPmt)
    private var program = -1
    private var metadata = emptySet<Int>()
    var pmtPid = -1
        private set
    var videoPid = -1
        private set
    var audioPid = -1
        private set

    fun ignored(pid: Int) = pid in metadata || pid == 0x1fff ||
        (pid in 1..0x1f && pid != pmtPid && pid != videoPid && pid != audioPid)

    fun packet(pid: Int, bytes: ByteArray, offset: Int, end: Int, start: Boolean) {
        val section = when (pid) {
            0 -> pat
            pmtPid -> pmt
            else -> throw MalformedTransportStream("Unexpected MPEG-TS stream")
        }
        section.packet(bytes, offset, end, start)
    }

    fun finish() {
        tsCheck(videoPid >= 0 && !pat.pending && !pmt.pending, "Incomplete MPEG-TS program tables")
    }

    private fun readPat(bytes: ByteArray, end: Int) {
        tsCheck((end - 8) % 4 == 0, "Invalid MPEG-TS program list")
        var found = false
        for (index in 8 until end step 4) {
            val number = bytes.tsWord(index)
            if (number == 0) continue // Network information table.
            val pid = bytes.tsWord(index + 2) and 0x1fff
            tsCheck(!found && pid in 0x10..0x1ffe, "Expected one MPEG-TS program")
            tsCheck(program == -1 || (number == program && pid == pmtPid), "MPEG-TS program changed")
            program = number
            pmtPid = pid
            found = true
        }
        tsCheck(found, "Missing MPEG-TS program")
    }

    private fun readPmt(bytes: ByteArray, end: Int) {
        tsCheck(end >= 12 && bytes.tsWord(3) == program, "Invalid MPEG-TS program map")
        var video = -1
        var audio = -1
        val tags = mutableSetOf<Int>()
        var offset = skipDescriptors(bytes, 10, end)
        while (offset < end) {
            tsCheck(offset + 5 <= end, "Truncated MPEG-TS stream entry")
            val pid = bytes.tsWord(offset + 1) and 0x1fff
            tsCheck(pid in 0x10..0x1ffe && pid != pmtPid && pid != video && pid != audio && pid !in tags,
                "Invalid MPEG-TS stream PID")
            when (bytes.tsByte(offset)) {
                0x1b -> {
                    tsCheck(video < 0, "Multiple MPEG-TS video tracks")
                    video = pid
                }
                0x0f -> {
                    tsCheck(audio < 0, "Multiple MPEG-TS audio tracks")
                    audio = pid
                }
                0x15 -> tags.add(pid) // Timed metadata, e.g. ID3.
                else -> throw MalformedTransportStream("Unsupported MPEG-TS codec")
            }
            offset = skipDescriptors(bytes, offset + 3, end)
        }
        tsCheck(video >= 0, "Missing AVC video in MPEG-TS")
        tsCheck(videoPid < 0 || (video == videoPid && audio == audioPid), "MPEG-TS tracks changed")
        videoPid = video
        audioPid = audio
        metadata = tags
    }

    private fun skipDescriptors(bytes: ByteArray, index: Int, end: Int): Int {
        var offset = index + 2
        val limit = offset + (bytes.tsWord(index) and 0xfff)
        tsCheck(limit <= end, "Truncated MPEG-TS descriptors")
        while (offset < limit) {
            tsCheck(offset + 2 <= limit, "Truncated MPEG-TS descriptor")
            tsCheck(bytes.tsByte(offset) != 0x09, "Conditional access in MPEG-TS")
            offset += 2 + bytes.tsByte(offset + 1)
        }
        tsCheck(offset == limit, "Invalid MPEG-TS descriptor length")
        return offset
    }
}

/** Table sections can span packets. A pointer field can also finish a previous section. */
private class SectionBuffer(private val tableId: Int, private val consume: (ByteArray, Int) -> Unit) {
    private val bytes = ByteArray(1024)
    private var used = 0
    private var length = 0
    val pending get() = used != 0

    fun packet(data: ByteArray, offset: Int, end: Int, start: Boolean) {
        var at = offset
        if (start) {
            val next = at + 1 + data.tsByte(at)
            tsCheck(next < end, "Invalid MPEG-TS table pointer")
            at++
            if (pending) at = append(data, at, next)
            tsCheck(!pending && stuffing(data, at, next), "Incomplete MPEG-TS table")
            at = next
        } else {
            tsCheck(pending, "Unexpected MPEG-TS table continuation")
        }
        while (at < end) {
            if (!pending && (!start || data.tsByte(at) == 0xff)) {
                tsCheck(stuffing(data, at, end), "Invalid MPEG-TS table stuffing")
                return
            }
            at = append(data, at, end)
        }
    }

    private fun append(data: ByteArray, offset: Int, end: Int): Int {
        var at = offset
        while (at < end) {
            val take = minOf(end - at, (if (used < 3) 3 else length) - used)
            data.copyInto(bytes, used, at, at + take)
            at += take
            used += take
            if (used == 3) {
                length = 3 + (bytes.tsWord(1) and 0xfff)
                tsCheck(bytes.tsByte(0) == tableId && bytes.tsByte(1) ushr 4 == 0xb && length in 12..bytes.size,
                    "Invalid MPEG-TS table header")
            } else if (used == length) {
                tsCheck(bytes.tsByte(5) and 1 == 1 && bytes.tsWord(6) == 0, "Unsupported MPEG-TS table sections")
                tsCheck(validCrc(), "Damaged MPEG-TS program table")
                consume(bytes, used - 4)
                used = 0
                break
            }
        }
        return at
    }

    private fun stuffing(data: ByteArray, offset: Int, end: Int) =
        (offset until end).all { data.tsByte(it) == 0xff }

    // CRC-32/MPEG-2 includes the transmitted CRC and has a zero residue.
    private fun validCrc(): Boolean {
        var crc = -1
        for (index in 0 until used) {
            crc = crc xor (bytes.tsByte(index) shl 24)
            repeat(8) { crc = (crc shl 1) xor if (crc < 0) 0x04c11db7 else 0 }
        }
        return crc == 0
    }
}
