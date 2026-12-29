package me.yummydroid.app.media

import java.nio.ByteBuffer

internal class FragmentTrack(
    val format: TrackFormat,
    val shift: Long,
    val duration: Int,
    val size: Int,
    val flags: Int,
) {
    var nextDts: Long? = null
}

internal fun ByteBuffer.fragmentUInt() = int.toLong() and 0xffff_ffffL
private fun ByteBuffer.u16() = short.toInt() and 0xffff
private fun ByteBuffer.u8() = get().toInt() and 0xff

internal fun ByteBuffer.fragmentType(): String =
    String(ByteArray(4).also { get(it) }, Charsets.ISO_8859_1).also {
        require(it !in protectedTypes) { "Protected MP4 data" }
    }

private val protectedTypes = setOf("pssh", "sinf", "tenc", "senc", "saiz", "saio", "encv", "enca", "uuid")

internal class FragmentBox(val type: String, val data: ByteBuffer)

/** Slice directly into the bounded moov or moof buffer, never into sample data. */
internal fun ByteBuffer.fragmentBoxes(): List<FragmentBox> = buildList {
    while (hasRemaining()) {
        require(size < 4096 && remaining() >= 8) { "Invalid MP4 box list" }
        val length = fragmentUInt()
        val type = fragmentType()
        val payload = if (length == 1L) Math.subtractExact(long, 16L) else length - 8L
        require(payload in 0..remaining().toLong()) { "Invalid $type length" }
        val data = slice(position(), payload.toInt())
        if (type == "sgpd" || type == "sbgp") {
            require(data.getInt(4) != 0x73656967) { "Encrypted sample group" } // seig
        }
        add(FragmentBox(type, data))
        position(position() + payload.toInt())
    }
}

internal fun List<FragmentBox>.required(type: String): ByteBuffer =
    singleOrNull { it.type == type }?.data ?: error("Expected one $type in fragmented MP4")

// The first field following creation and modification times is the track ID
// in tkhd and the timescale in mvhd/mdhd. Version 1 has 64-bit time fields.
private fun ByteBuffer.afterTimes(minSize: Int): Int {
    val version = u8()
    require(version in 0..1 && limit() >= minSize + version * 12) { "Invalid MP4 header" }
    return getInt(12 + version * 8)
}

internal fun fragmentTracks(movie: ByteBuffer, expectedKind: TrackKind?): Map<Int, FragmentTrack> {
    val boxes = movie.fragmentBoxes()
    val scale = boxes.required("mvhd").afterTimes(100)
    val tracks = boxes.filter { it.type == "trak" }
    val defaults = boxes.required("mvex").fragmentBoxes().filter { it.type == "trex" }
    require(scale > 0 && tracks.size in 1..2 && tracks.size == defaults.size)
    val result = mutableMapOf<Int, FragmentTrack>()
    for (track in tracks) {
        val parts = track.data.fragmentBoxes()
        val id = parts.required("tkhd").afterTimes(84)
        require(id != 0 && id !in result)
        val media = parts.required("mdia").fragmentBoxes()
        val timescale = media.required("mdhd").afterTimes(24)
        require(timescale > 0)
        val format = media.sampleEntry(timescale)
        val shift = parts.editShift(scale, timescale)
        val trex = defaults.single { it.data.getInt(4) == id }.data
        require(trex.remaining() == 24 && trex.int == 0 && trex.int == id && trex.int == 1)
        result[id] = FragmentTrack(format, shift, trex.int, trex.int, trex.int)
    }
    val kinds = result.values.map { it.format.kind }.toSet()
    require(kinds.size == result.size && when (expectedKind) {
        null -> TrackKind.VIDEO in kinds
        else -> kinds.singleOrNull() == expectedKind
    }) { "Unexpected fragmented MP4 tracks" }
    return result
}

// An HLS initialization segment can delay a track with an empty edit, then
// start media at a nonzero timestamp. Both offsets act on the same timeline.
private fun List<FragmentBox>.editShift(movieScale: Int, timescale: Int): Long {
    if (none { it.type == "edts" }) return 0
    val edits = required("edts").fragmentBoxes().required("elst")
    val version = edits.int
    require(version == 0 || version == 0x01000000)
    val count = edits.int
    require(count in 1..2)
    var shift = 0L
    repeat(count) { index ->
        val duration = if (version == 0) edits.fragmentUInt() else edits.long
        val start = if (version == 0) edits.int.toLong() else edits.long
        require(edits.int == 0x00010000 && duration >= 0) { "Unsupported MP4 edit rate" }
        if (index == count - 1) {
            require(start >= 0 && duration == 0L && !edits.hasRemaining()) { "Unsupported MP4 edit" }
            shift -= start
        } else {
            require(start == -1L)
            val scaled = Math.multiplyExact(duration, timescale.toLong())
            shift = Math.addExact(scaled, movieScale / 2L) / movieScale
        }
    }
    return shift
}

private fun List<FragmentBox>.sampleEntry(timescale: Int): TrackFormat {
    val hdlr = required("hdlr")
    require(hdlr.remaining() >= 24 && hdlr.int == 0)
    val handler = hdlr.position(8).fragmentType()
    val minf = required("minf").fragmentBoxes()
    if (minf.any { it.type == "dinf" }) {
        val dref = minf.required("dinf").fragmentBoxes().required("dref")
        require(dref.int == 0 && dref.int == 1)
        val url = dref.fragmentBoxes().single()
        require(url.type == "url " && url.data.int == 1) { "External media reference" }
    }
    val table = minf.required("stbl").fragmentBoxes()
    for (box in table) {
        when (box.type) {
            "stsz", "stz2" -> require(box.data.getInt(8) == 0)
            "stts", "stsc", "stco", "co64" -> require(box.data.getInt(4) == 0)
        }
    }
    val stsd = table.required("stsd")
    require(stsd.int == 0 && stsd.int == 1 && stsd.remaining() <= 256 * 1024)
    require(stsd.getInt(stsd.position()) == stsd.remaining())
    val entry = ByteArray(stsd.remaining()).also { stsd.duplicate().get(it) }
    val sample = stsd.fragmentBoxes().single()
    val data = sample.data
    require(data.position(6).u16() == 1)
    return when {
        handler == "vide" && sample.type == "avc1" -> {
            val width = data.position(24).u16()
            val height = data.u16()
            require(width in 1..16384 && height in 1..16384)
            data.position(78).fragmentBoxes().required("avcC").validateAvc()
            TrackFormat(TrackKind.VIDEO, timescale, entry, width, height)
        }
        handler == "soun" && sample.type == "mp4a" -> {
            require(data.u16() == 0) { "Unsupported audio sample entry version" }
            data.position(28).fragmentBoxes().required("esds").validateAac()
            TrackFormat(TrackKind.AUDIO, timescale, entry)
        }
        else -> error("Unsupported MP4 sample entry")
    }
}

private fun ByteBuffer.validateAvc() {
    require(u8() == 1 && position(4).u8() and 3 != 2)
    fun parameterSets(count: Int, type: Int) {
        require(count > 0)
        repeat(count) {
            val size = u16()
            require(size in 1..remaining() && get(position()).toInt() and 31 == type)
            position(position() + size)
        }
    }
    parameterSets(u8() and 31, 7)
    parameterSets(u8(), 8)
}

private fun ByteBuffer.descriptor(tag: Int): ByteBuffer {
    require(u8() == tag)
    var size = 0
    repeat(4) {
        val octet = u8()
        size = (size shl 7) or (octet and 127)
        if (octet < 128) {
            require(size <= remaining())
            return slice(position(), size)
        }
    }
    error("Invalid MP4 descriptor length")
}

private fun ByteBuffer.validateAac() {
    require(int == 0)
    val es = descriptor(3)
    require(es.position(2).u8() and 0xe0 == 0) // ES_ID, flags
    val decoder = es.descriptor(4)
    require(decoder.u8() == 0x40 && decoder.u8() ushr 2 == 5)
    val config = decoder.position(13).descriptor(5)
    require(config.remaining() >= 2 && config.u8() ushr 3 in setOf(1, 2, 3, 4, 5, 29)) { "Expected AAC" }
}
