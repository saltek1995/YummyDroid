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

    fun ignored(pid: Int) = when (pid) {
        pmtPid, videoPid, audioPid -> false
        in 1..0x1f, 0x1fff -> true
        else -> pid in metadata
    }

    fun packet(packet: TsPacket) {
        val section = when (packet.pid) {
            0 -> pat
            pmtPid -> pmt
            else -> throw MalformedTransportStream("Unexpected MPEG-TS stream")
        }
        section.packet(packet.bytes, packet.offset, packet.end, packet.unitStart)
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
            selectProgram(number, pid)
            found = true
        }
        tsCheck(found, "Missing MPEG-TS program")
    }

    private fun selectProgram(number: Int, pid: Int) {
        if (program == -1) {
            program = number
            pmtPid = pid
        } else {
            tsCheck(number == program && pid == pmtPid, "MPEG-TS program changed")
        }
    }

    private fun readPmt(bytes: ByteArray, end: Int) {
        tsCheck(end >= 12 && bytes.tsWord(3) == program, "Invalid MPEG-TS program map")
        val streams = readStreams(bytes, end)
        if (videoPid >= 0) {
            tsCheck(streams.video == videoPid && streams.audio == audioPid, "MPEG-TS tracks changed")
        }
        videoPid = streams.video
        audioPid = streams.audio
        metadata = streams.tags
    }

    private fun readStreams(bytes: ByteArray, end: Int): ProgramStreams {
        val streams = ProgramStreams(pmtPid)
        var offset = skipDescriptors(bytes, 10, end)
        while (offset < end) {
            tsCheck(offset + 5 <= end, "Truncated MPEG-TS stream entry")
            val pid = bytes.tsWord(offset + 1) and 0x1fff
            streams.add(pid, bytes.tsByte(offset))
            offset = skipDescriptors(bytes, offset + 3, end)
        }
        tsCheck(streams.video >= 0, "Missing AVC video in MPEG-TS")
        return streams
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

private class ProgramStreams(private val pmtPid: Int) {
    var video = -1
        private set
    var audio = -1
        private set
    val tags = mutableSetOf<Int>()

    private fun available(pid: Int) = when (pid) {
        pmtPid, video, audio -> false
        else -> pid in 0x10..0x1ffe && pid !in tags
    }

    fun add(pid: Int, type: Int) {
        tsCheck(available(pid), "Invalid MPEG-TS stream PID")
        when (type) {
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
    }
}

/** Table sections can span packets. A pointer field can also finish a previous section. */
private class SectionBuffer(private val tableId: Int, private val consume: (ByteArray, Int) -> Unit) {
    private val bytes = ByteArray(1024)
    private var used = 0
    private var length = 0
    val pending get() = used != 0

    fun packet(data: ByteArray, offset: Int, end: Int, start: Boolean) {
        if (!start) {
            tsCheck(pending, "Unexpected MPEG-TS table continuation")
            val at = append(data, offset, end)
            tsCheck(stuffing(data, at, end), "Invalid MPEG-TS table stuffing")
            return
        }
        var at = firstSection(data, offset, end)
        while (at < end && data.tsByte(at) != 0xff) {
            at = append(data, at, end)
        }
        tsCheck(stuffing(data, at, end), "Invalid MPEG-TS table stuffing")
    }

    private fun firstSection(data: ByteArray, offset: Int, end: Int): Int {
        val next = offset + 1 + data.tsByte(offset)
        tsCheck(next < end, "Invalid MPEG-TS table pointer")
        val at = if (pending) append(data, offset + 1, next) else offset + 1
        tsCheck(!pending && stuffing(data, at, next), "Incomplete MPEG-TS table")
        return next
    }

    private fun append(data: ByteArray, offset: Int, end: Int): Int {
        var at = offset
        if (used < 3) {
            at = copyUntil(data, at, end, 3)
            if (used < 3) return at
            length = sectionLength()
        }
        at = copyUntil(data, at, end, length)
        if (used == length) finishSection()
        return at
    }

    private fun copyUntil(data: ByteArray, offset: Int, end: Int, target: Int): Int {
        val take = minOf(end - offset, target - used)
        data.copyInto(bytes, used, offset, offset + take)
        used += take
        return offset + take
    }

    private fun sectionLength(): Int {
        val size = 3 + (bytes.tsWord(1) and 0xfff)
        tsCheck(bytes.tsByte(0) == tableId && bytes.tsByte(1) ushr 4 == 0xb && size in 12..bytes.size,
            "Invalid MPEG-TS table header")
        return size
    }

    private fun finishSection() {
        tsCheck(bytes.tsByte(5) and 1 == 1 && bytes.tsWord(6) == 0, "Unsupported MPEG-TS table sections")
        tsCheck(validCrc(), "Damaged MPEG-TS program table")
        consume(bytes, used - 4)
        used = 0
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
