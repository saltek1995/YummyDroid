package me.yummydroid.app.media

import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.util.EnumMap
import kotlin.math.abs

private const val MOVIE_SCALE = 90_000
private const val MAX_TIMESTAMP = Long.MAX_VALUE / MOVIE_SCALE / 4
private const val MAX_SAMPLES = 3 * 1024 * 1024
private const val MAX_SKEW = MOVIE_SCALE / 4L

/**
 * Writes media directly to the caller's staging file, retaining just one index
 * record per sample. Only publish the file after [finish] and a successful close.
 */
internal class ProgressiveMp4(
    private val output: FileChannel,
    private val checkActive: () -> Unit = {},
) : Mp4SampleSink {
    private val pending = ByteBuffer.allocate(256 * 1024)
    private var nextOffset: Long
    private val tracks = EnumMap<TrackKind, IndexedTrack>(TrackKind::class.java)
    private val mdatStart: Long
    private var count = 0
    private var finished = false

    init {
        require(output.size() == 0L && output.position() == 0L)
        val header = Mp4Boxes(output)
        header.box("ftyp") {
            writeBytes("isom")
            writeInt(512)
            writeBytes("isomiso2avc1mp41")
        }
        mdatStart = output.position()
        header.writeInt(1)
        header.writeBytes("mdat")
        header.writeLong(0)
        header.flush()
        nextOffset = output.position()
    }

    override fun configure(format: TrackFormat) {
        check(!finished)
        format.validateEntry()
        val old = tracks[format.kind]?.format
        if (old == null) {
            tracks[format.kind] = IndexedTrack(format.copy(entry = format.entry.copyOf()), checkActive)
        } else {
            require(old.timescale == format.timescale && old.width == format.width &&
                old.height == format.height && old.entry.contentEquals(format.entry)) { "Track format changed" }
        }
    }

    override fun sample(kind: TrackKind, data: ByteBuffer, dts: Long, pts: Long, duration: Int, sync: Boolean) {
        check(!finished)
        if (count >= MAX_SAMPLES) throw IOException("Недостаточно места в индексе видео.")
        require(data.hasRemaining())
        val track = requireNotNull(tracks[kind])
        val length = data.remaining()
        track.append(nextOffset, SampleLength(length, sync), SampleTime(dts), SampleTime(pts), duration)
        nextOffset += length
        count++
        if (pending.remaining() < length) flushSamples()
        if (length > pending.capacity()) {
            writeBytes(data.duplicate())
        } else {
            pending.put(pending.position(), data, data.position(), length)
            pending.position(pending.position() + length)
        }
    }

    private fun writeBytes(bytes: ByteBuffer) {
        checkActive()
        while (bytes.hasRemaining()) check(output.write(bytes) > 0)
    }

    private fun flushSamples() {
        writeBytes(pending.flip())
        pending.clear()
    }

    fun finish(expectedDurationMs: Long?, expectedHeight: Int? = null) {
        check(!finished)
        finished = true
        val video = requireNotNull(tracks[TrackKind.VIDEO])
        require(expectedHeight == null || video.format.height == expectedHeight) { "Unexpected video resolution" }
        for (track in tracks.values) track.measure()
        // A finite DASH SegmentList can enumerate every fragment without declaring the total duration.
        if (expectedDurationMs != null) {
            require(expectedDurationMs in 1..MAX_TIMESTAMP)
            val expected = expectedDurationMs * (MOVIE_SCALE / 1000)
            val tolerance = (video.movieTime(video.samples.duration(video.samples.size - 1).toLong()) * 2)
                .coerceIn(MOVIE_SCALE / 10L, MAX_SKEW)
            require(abs(video.span - expected) <= tolerance) { "Incomplete video timeline" }
        }
        tracks[TrackKind.AUDIO]?.let { audio ->
            require(abs(audio.start - video.start) <= MAX_SKEW &&
                abs(audio.end - video.end) <= MAX_SKEW) { "Audio and video timelines disagree" }
        }
        val origin = tracks.values.minOf { it.start }
        flushSamples()
        val end = output.position()
        check(end == nextOffset)
        Mp4Boxes(output).movie(tracks.values, origin)
        val size = ByteBuffer.allocate(8).putLong(end - mdatStart).flip()
        output.patch(mdatStart + 8, size)
    }
}

private fun TrackFormat.validateEntry() {
    val video = kind == TrackKind.VIDEO
    require(timescale > 0)
    if (video) require(width in 1..65535 && height in 1..65535)
    require(entry.size in (if (video) 94 else 44)..1_048_576)
    val bytes = ByteBuffer.wrap(entry)
    require(bytes.int == entry.size && bytes.getShort(14).toInt() == 1)
    require(String(entry, 4, 4, Charsets.US_ASCII) == if (video) "avc1" else "mp4a")
}

// Length is positive, leaving its sign available for the sync flag.
@JvmInline
private value class SampleLength(val encoded: Int) {
    constructor(length: Int, sync: Boolean) : this(if (sync) length else -length)
    val bytes get() = abs(encoded)
    val sync get() = encoded > 0
}

// Keep timestamp arithmetic within the range that can be rescaled to movie time.
@JvmInline
private value class SampleTime(val ticks: Long) {
    init {
        require(ticks in -MAX_TIMESTAMP..MAX_TIMESTAMP)
    }

    fun compositionFrom(dts: SampleTime, video: Boolean): Int {
        val offset = ticks - dts.ticks
        require(offset in -Int.MAX_VALUE.toLong()..Int.MAX_VALUE && (video || offset == 0L))
        return offset.toInt()
    }
}

// A 4 h film at 24 fps with 48 kHz AAC already has 1,020,600 entries.
// Paging avoids per-sample objects and resizing the entire index. The two
// tracks share a limit of 60 MiB of records, plus at most one spare page.
private class SampleIndex(private val checkActive: () -> Unit) {
    private val pages = ArrayList<ByteBuffer>()
    var size = 0
        private set

    private fun page(index: Int): ByteBuffer {
        if (index % PAGE == 0) checkActive()
        return pages[index / PAGE]
    }

    private fun at(index: Int) = (index % PAGE) * STRIDE

    fun append(offset: Long, length: SampleLength, duration: Int, composition: Int) {
        if (size % PAGE == 0) pages.add(ByteBuffer.allocate(PAGE * STRIDE))
        pages.last().putLong(offset).putInt(length.encoded).putInt(duration).putInt(composition)
        size++
    }

    fun offset(i: Int) = page(i).getLong(at(i))
    fun length(i: Int) = SampleLength(page(i).getInt(at(i) + 8))
    fun duration(i: Int) = page(i).getInt(at(i) + 12)
    fun composition(i: Int) = page(i).getInt(at(i) + 16)
    fun setDuration(i: Int, duration: Int) { page(i).putInt(at(i) + 12, duration) }

    private companion object {
        const val PAGE = 4096
        const val STRIDE = 20
    }
}

private class IndexedTrack(val format: TrackFormat, checkActive: () -> Unit) {
    val video = format.kind == TrackKind.VIDEO
    val samples = SampleIndex(checkActive)
    private var firstDts = 0L
    private var lastDts = 0L
    var decodeDuration = 0L
    var bias = 0
    var mediaTime = 0L
    var start = 0L
    var end = 0L
    val span get() = end - start

    fun append(offset: Long, length: SampleLength, dts: SampleTime, pts: SampleTime, duration: Int) {
        require(duration > 0 || (video && duration == 0))
        val composition = pts.compositionFrom(dts, video)
        if (samples.size == 0) {
            require(!video || length.sync) { "Video must start at a sync sample" }
            firstDts = dts.ticks
        } else {
            completePreviousSample(dts.ticks - lastDts)
        }
        lastDts = dts.ticks
        samples.append(offset, length, duration, composition)
    }

    private fun completePreviousSample(delta: Long) {
        require(delta in 1..Int.MAX_VALUE.toLong())
        // A TS video access unit has no explicit duration. AAC PES anchors
        // may round to either adjacent tick when converted from 90 kHz.
        val previous = samples.size - 1
        val declared = samples.duration(previous)
        if (declared == 0) require(delta <= format.timescale)
        else require(abs(declared - delta) <= if (video) 0L else 1L) { "Discontinuous DTS" }
        samples.setDuration(previous, delta.toInt())
    }

    fun movieTime(ticks: Long): Long =
        Math.floorDiv(ticks * MOVIE_SCALE + format.timescale / 2, format.timescale.toLong())

    fun measure() {
        require(samples.size > 0)
        if (samples.duration(samples.size - 1) == 0) {
            require(samples.size >= 2)
            samples.setDuration(samples.size - 1, samples.duration(samples.size - 2))
        }
        var first = Long.MAX_VALUE
        var last = Long.MIN_VALUE
        for (i in 0 until samples.size) {
            val composition = samples.composition(i)
            val duration = samples.duration(i)
            val pts = decodeDuration + composition
            first = minOf(first, pts)
            last = maxOf(last, pts + duration)
            decodeDuration += duration
            // Use unsigned ctts for older readers. The matching media edit
            // removes this offset without changing any presentation times.
            bias = maxOf(bias, -composition)
        }
        mediaTime = first + bias
        start = movieTime(firstDts + first)
        end = movieTime(firstDts + last)
        require(span > 0 && abs(movieTime(decodeDuration) - span) <= MAX_SKEW)
    }
}

private fun FileChannel.patch(at: Long, bytes: ByteBuffer) {
    while (bytes.hasRemaining()) check(write(bytes, at + bytes.position()) > 0)
}

/** Stream all tables, backpatching sizes so even the movie index needs no large temporary buffer. */
private class Mp4Boxes(private val output: FileChannel) :
    DataOutputStream(Channels.newOutputStream(output).buffered()) {
    private val base = output.position()

    fun box(type: String, body: Mp4Boxes.() -> Unit) {
        val start = size()
        writeInt(0)
        writeBytes(type)
        body()
        flush()
        output.patch(base + start, ByteBuffer.allocate(4).putInt(size() - start).flip())
    }

    private fun full(type: String, flags: Int = 0, body: Mp4Boxes.() -> Unit) = box(type) {
        writeInt(flags)
        body()
    }

    private fun matrix() {
        for (i in 0..8) writeInt(when (i) {
            0, 4 -> 1 shl 16
            8 -> 1 shl 30
            else -> 0
        })
    }

    private fun timing(type: String, duration: Long, scaleOrId: Int, body: Mp4Boxes.() -> Unit) {
        val wide = duration >= 0xffff_ffffL
        val track = type == "tkhd"
        full(type, (if (wide) 1 shl 24 else 0) or (if (track) 3 else 0)) {
            writeLong(0) // creation and modification times
            if (wide) writeLong(0)
            writeInt(scaleOrId)
            if (track) writeInt(0)
            if (wide) writeLong(duration) else writeInt(duration.toInt())
            body()
        }
    }

    fun movie(tracks: Collection<IndexedTrack>, origin: Long) = box("moov") {
        timing("mvhd", tracks.maxOf { it.end } - origin, MOVIE_SCALE) {
            writeInt(1 shl 16)
            writeInt(1 shl 24)
            writeLong(0)
            matrix()
            repeat(6) { writeInt(0) }
            writeInt(tracks.size + 1)
        }
        tracks.forEachIndexed { index, track -> trackBox(track, index + 1, origin) }
    }

    private fun trackBox(track: IndexedTrack, id: Int, origin: Long) = box("trak") {
        val format = track.format
        timing("tkhd", track.end - origin, id) {
            writeLong(0)
            writeInt(0)
            writeInt(if (track.video) 0 else 1 shl 24)
            matrix()
            writeInt(format.width shl 16)
            writeInt(format.height shl 16)
        }
        editList(track, track.start - origin)
        box("mdia") {
            timing("mdhd", track.decodeDuration, format.timescale) { writeInt(0x55c4 shl 16) } // und
            full("hdlr") {
                writeInt(0)
                writeBytes(if (track.video) "vide" else "soun")
                repeat(3) { writeInt(0) }
                writeBytes(if (track.video) "VideoHandler" else "SoundHandler")
                writeByte(0)
            }
            box("minf") {
                if (track.video) full("vmhd", 1) { writeLong(0) } else full("smhd") { writeInt(0) }
                box("dinf") {
                    full("dref") {
                        writeInt(1)
                        full("url ", 1) {}
                    }
                }
                sampleTable(track)
            }
        }
    }

    private fun editList(track: IndexedTrack, delay: Long) {
        if (delay > 0 || track.mediaTime > 0) box("edts") {
            val wide = track.span >= 0xffff_ffffL || track.mediaTime > Int.MAX_VALUE
            full("elst", if (wide) 1 shl 24 else 0) {
                writeInt(if (delay > 0) 2 else 1)
                if (delay > 0) edit(delay, -1, wide)
                edit(track.span, track.mediaTime, wide)
            }
        }
    }

    private fun edit(duration: Long, time: Long, wide: Boolean) {
        if (wide) {
            writeLong(duration)
            writeLong(time)
        } else {
            writeInt(duration.toInt())
            writeInt(time.toInt())
        }
        writeInt(1 shl 16)
    }

    private fun sampleTable(track: IndexedTrack) = box("stbl") {
        val samples = track.samples
        full("stsd") {
            writeInt(1)
            write(track.format.entry)
        }
        val indices = 0 until samples.size
        full("stts") { runs(samples.size) { samples.duration(it) } }
        if (indices.any { samples.composition(it) != 0 }) {
            full("ctts") { runs(samples.size) { samples.composition(it) + track.bias } }
        }
        if (track.video) full("stss") {
            writeInt(indices.count { samples.length(it).sync })
            for (i in indices) if (samples.length(i).sync) writeInt(i + 1)
        }
        // One sample per chunk allows either input interleaving without buffering media.
        full("stsc") { repeat(4) { writeInt(1) } }
        full("stsz") {
            writeInt(0)
            writeInt(samples.size)
            for (i in indices) writeInt(samples.length(i).bytes)
        }
        full("co64") {
            writeInt(samples.size)
            for (i in indices) writeLong(samples.offset(i))
        }
    }

    private inline fun runs(total: Int, value: (Int) -> Int) {
        val countAt = size()
        writeInt(0)
        var count = 0
        var start = 0
        while (start < total) {
            val current = value(start)
            var end = start + 1
            while (end < total && value(end) == current) end++
            writeInt(end - start)
            writeInt(current)
            start = end
            count++
        }
        flush()
        output.patch(base + countAt, ByteBuffer.allocate(4).putInt(count).flip())
    }
}
