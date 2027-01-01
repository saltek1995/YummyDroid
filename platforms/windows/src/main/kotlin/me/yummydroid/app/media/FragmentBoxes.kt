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
        add(readFragmentBox())
    }
}

private fun ByteBuffer.readFragmentBox(): FragmentBox {
    val length = fragmentUInt()
    val type = fragmentType()
    val payload = if (length == 1L) Math.subtractExact(long, 16L) else length - 8L
    require(payload in 0..remaining().toLong()) { "Invalid $type length" }
    val data = slice(position(), payload.toInt())
    if (type == "sgpd" || type == "sbgp") {
        require(data.getInt(4) != 0x73656967) { "Encrypted sample group" } // seig
    }
    position(position() + payload.toInt())
    return FragmentBox(type, data)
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
    require(scale > 0)
    require(tracks.size in 1..2 && tracks.size == defaults.size)
    val result = mutableMapOf<Int, FragmentTrack>()
    for (track in tracks) {
        val parts = track.data.fragmentBoxes()
        val id = parts.required("tkhd").afterTimes(84)
        require(id != 0 && id !in result)
        result[id] = parts.readTrack(id, scale, defaults)
    }
    result.values.validateKinds(expectedKind)
    return result
}

private fun Collection<FragmentTrack>.validateKinds(expectedKind: TrackKind?) {
    val kinds = map { it.format.kind }.toSet()
    require(kinds.size == size && when (expectedKind) {
        null -> TrackKind.VIDEO in kinds
        else -> kinds.singleOrNull() == expectedKind
    }) { "Unexpected fragmented MP4 tracks" }
}

private fun List<FragmentBox>.readTrack(id: Int, movieScale: Int, defaults: List<FragmentBox>): FragmentTrack {
    val media = required("mdia").fragmentBoxes()
    val timescale = media.required("mdhd").afterTimes(24)
    require(timescale > 0)
    val format = media.sampleEntry(timescale)
    val shift = editShift(movieScale, timescale)
    val trex = defaults.single { it.data.getInt(4) == id }.data
    require(trex.remaining() == 24 && trex.int == 0 && trex.int == id && trex.int == 1)
    return FragmentTrack(format, shift, trex.int, trex.int, trex.int)
}

private class MovieEdit(val duration: Long, val start: Long)

private fun ByteBuffer.readEdit(version: Int): MovieEdit {
    val duration = if (version == 0) fragmentUInt() else long
    val start = if (version == 0) int.toLong() else long
    require(int == 0x00010000 && duration >= 0) { "Unsupported MP4 edit rate" }
    return MovieEdit(duration, start)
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
    val delay = if (count == 2) edits.readDelay(version, movieScale, timescale) else 0L
    return delay - edits.readMediaStart(version)
}

private fun ByteBuffer.readMediaStart(version: Int): Long {
    val media = readEdit(version)
    require(media.start >= 0 && media.duration == 0L) { "Unsupported MP4 edit" }
    require(!hasRemaining()) { "Unsupported MP4 edit" }
    return media.start
}

private fun ByteBuffer.readDelay(version: Int, movieScale: Int, timescale: Int): Long {
    val empty = readEdit(version)
    require(empty.start == -1L)
    val scaled = Math.multiplyExact(empty.duration, timescale.toLong())
    return Math.addExact(scaled, movieScale / 2L) / movieScale
}

private fun ByteBuffer.validateDataReference() {
    val dref = fragmentBoxes().required("dref")
    require(dref.int == 0 && dref.int == 1)
    val url = dref.fragmentBoxes().single()
    require(url.type == "url " && url.data.int == 1) { "External media reference" }
}

private fun List<FragmentBox>.sampleDescription(): ByteBuffer {
    if (any { it.type == "dinf" }) required("dinf").validateDataReference()
    val table = required("stbl").fragmentBoxes()
    for (box in table) {
        when (box.type) {
            "stsz", "stz2" -> require(box.data.getInt(8) == 0)
            "stts", "stsc", "stco", "co64" -> require(box.data.getInt(4) == 0)
        }
    }
    return table.required("stsd")
}

private fun List<FragmentBox>.sampleEntry(timescale: Int): TrackFormat {
    val hdlr = required("hdlr")
    require(hdlr.remaining() >= 24 && hdlr.int == 0)
    val handler = hdlr.position(8).fragmentType()
    val stsd = required("minf").fragmentBoxes().sampleDescription()
    require(stsd.int == 0 && stsd.int == 1 && stsd.remaining() <= 256 * 1024)
    require(stsd.getInt(stsd.position()) == stsd.remaining())
    val entry = ByteArray(stsd.remaining()).also { stsd.duplicate().get(it) }
    val sample = stsd.fragmentBoxes().single()
    return sample.trackFormat(handler, timescale, entry)
}

private fun FragmentBox.trackFormat(handler: String, timescale: Int, entry: ByteArray): TrackFormat {
    require(data.position(6).u16() == 1)
    return when (type) {
        "avc1" -> {
            check(handler == "vide") { "Unsupported MP4 sample entry" }
            data.videoFormat(timescale, entry)
        }
        "mp4a" -> {
            check(handler == "soun") { "Unsupported MP4 sample entry" }
            require(data.u16() == 0) { "Unsupported audio sample entry version" }
            data.position(28).fragmentBoxes().required("esds").validateAac()
            TrackFormat(TrackKind.AUDIO, timescale, entry)
        }
        else -> error("Unsupported MP4 sample entry")
    }
}

private fun ByteBuffer.videoFormat(timescale: Int, entry: ByteArray): TrackFormat {
    val width = position(24).u16()
    val height = u16()
    require(width in 1..16384 && height in 1..16384)
    position(78).fragmentBoxes().required("avcC").validateAvc()
    return TrackFormat(TrackKind.VIDEO, timescale, entry, width, height)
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
