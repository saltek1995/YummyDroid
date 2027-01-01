package me.yummydroid.app.media

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.TreeMap
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Read a clear presentation, or exactly one track when the MPD supplies separate files. */
internal suspend fun readFragmentedMp4(input: FileChannel, sink: Mp4SampleSink, expectedKind: TrackKind? = null) {
    FragmentReader(input, sink, currentCoroutineContext()).read(expectedKind)
}

private const val MAX_METADATA = 4 * 1024 * 1024
private const val MAX_SAMPLE = 16 * 1024 * 1024

private class FragmentReader(
    private val input: FileChannel,
    private val sink: Mp4SampleSink,
    private val context: CoroutineContext,
) {
    private val header = ByteBuffer.allocate(16)
    private var sample = ByteBuffer.allocate(64 * 1024)
    private var tracks = emptyMap<Int, FragmentTrack>()

    // Available byte ranges of mdats following the current moof. Removing
    // each run allows interleaved tracks but forbids overlapping samples.
    private val media = TreeMap<Long, Long>()

    fun read(expectedKind: TrackKind?) {
        context.ensureActive()
        val end = input.size()
        var position = 0L
        var moof: ByteBuffer? = null
        var moofStart = 0L
        while (position < end) {
            val remaining = end - position
            require(remaining >= 8) { "Truncated MP4 header" }
            readAt(position, minOf(16L, remaining).toInt(), header)
            val size = header.fragmentUInt()
            val type = header.fragmentType()
            val length = when (size) {
                0L -> remaining
                1L -> header.long
                else -> size
            }
            val body = position + header.position()
            require(length in header.position().toLong()..remaining) { "Invalid MP4 box length" }
            val next = position + length
            when (type) {
                "moov" -> {
                    require(tracks.isEmpty()) { "Repeated initialization segment" }
                    tracks = fragmentTracks(metadata(body, next), expectedKind)
                    tracks.values.forEach { sink.configure(it.format) }
                }
                "moof" -> {
                    require(tracks.isNotEmpty()) { "Missing MP4 initialization segment" }
                    if (moof != null) fragment(moofStart, moof)
                    moofStart = position
                    moof = metadata(body, next)
                }
                "mdat" -> {
                    require(moof != null && body < next && media.size < 4096) { "Invalid MP4 media data" }
                    media[body] = next
                }
            }
            position = next
        }
        fragment(moofStart, requireNotNull(moof) { "Missing MP4 fragments" })
        context.ensureActive()
        require(tracks.values.all { it.nextDts != null }) { "Missing track samples" }
    }

    private fun metadata(start: Long, end: Long): ByteBuffer {
        val size = end - start
        require(size in 1..MAX_METADATA.toLong()) { "Invalid MP4 metadata size" }
        return readAt(start, size.toInt(), ByteBuffer.allocate(size.toInt()))
    }

    private fun readAt(position: Long, length: Int, buffer: ByteBuffer): ByteBuffer {
        buffer.clear()
        while (buffer.position() < length) {
            context.ensureActive()
            buffer.limit(minOf(buffer.position() + 256 * 1024, length))
            require(input.read(buffer, position + buffer.position()) > 0) { "Truncated MP4" }
        }
        return buffer.flip()
    }

    private fun fragment(start: Long, moof: ByteBuffer) {
        val boxes = moof.fragmentBoxes()
        val mfhd = boxes.required("mfhd")
        require(mfhd.remaining() == 8 && mfhd.int == 0)
        val trafs = boxes.filter { it.type == "traf" }
        require(trafs.isNotEmpty() && media.isNotEmpty())
        var previousEnd = start
        for (traf in trafs) {
            val parts = traf.data.fragmentBoxes()
            val tfhd = parts.required("tfhd")
            val tfdt = parts.required("tfdt")
            val runs = parts.filter { it.type == "trun" }
            require(parts.first().type == "tfhd" && runs.isNotEmpty())
            require(parts.indexOfFirst { it.type == "tfdt" } < parts.indexOf(runs.first()))
            val header = trackHeader(tfhd, start, previousEnd)
            header.track.startFragment(tfdt)
            previousEnd = header.base
            for (run in runs) {
                previousEnd = readRun(SampleRun(run.data, header, previousEnd))
            }
        }
        require(media.isEmpty()) { "Unreferenced MP4 media data" }
    }

    private fun trackHeader(tfhd: ByteBuffer, start: Long, previousEnd: Long): TrackHeader {
        val flags = tfhd.int
        require(flags and 0x02003b.inv() == 0 && flags and 0x020001 != 0x020001)
        val track = requireNotNull(tracks[tfhd.int]) { "Unknown fragmented MP4 track" }
        val base = when {
            flags and 1 != 0 -> tfhd.long.also { require(it >= 0) }
            flags and 0x020000 != 0 -> start
            else -> previousEnd
        }
        if (flags and 2 != 0) require(tfhd.int == 1)
        val header = TrackHeader(
            track, base,
            duration = if (flags and 8 != 0) tfhd.int else track.duration,
            size = if (flags and 16 != 0) tfhd.int else track.size,
            flags = if (flags and 32 != 0) tfhd.int else track.flags,
        )
        require(!tfhd.hasRemaining())
        return header
    }

    private fun FragmentTrack.startFragment(tfdt: ByteBuffer) {
        val time = when (tfdt.int) {
            0 -> tfdt.fragmentUInt()
            0x01000000 -> tfdt.long
            else -> error("Unsupported MP4 decode time")
        }
        require(time >= 0 && !tfdt.hasRemaining())
        val dts = Math.addExact(time, shift)
        require(nextDts == null || nextDts == dts) { "Discontinuous MP4 track" }
        nextDts = dts
    }

    private fun readRun(run: SampleRun): Long {
        val track = run.track
        val range = requireNotNull(media.floorEntry(run.start)) { "MP4 offset outside media data" }
        var position = run.start
        var dts = checkNotNull(track.nextDts)
        repeat(run.count) { index ->
            run.readSample(index)
            val size = run.size
            require(run.duration > 0 && size in 1..MAX_SAMPLE && size <= range.value - position) {
                "Invalid MP4 sample duration or extent"
            }
            if (size > sample.capacity()) {
                sample = ByteBuffer.allocate(maxOf(size, sample.capacity() * 2).coerceAtMost(MAX_SAMPLE))
            }
            val data = readAt(position, size, sample)
            val pts = Math.addExact(dts, run.composition)
            sink.sample(track.format.kind, data, dts, pts, run.duration, run.sync)
            dts = Math.addExact(dts, run.duration.toLong())
            position += size
        }
        track.nextDts = dts
        media.remove(range.key)
        if (range.key < run.start) media[range.key] = run.start
        if (position < range.value) media[position] = range.value
        return position
    }
}

private class TrackHeader(
    val track: FragmentTrack,
    val base: Long,
    val duration: Int,
    val size: Int,
    val flags: Int,
)

/** A trun cursor holds only the current sample, even for long runs. */
private class SampleRun(private val data: ByteBuffer, private val defaults: TrackHeader, previousEnd: Long) {
    private val flags = data.int
    private val firstFlags: Int
    val track get() = defaults.track
    val count: Int
    val start: Long
    var duration = 0
        private set
    var size = 0
        private set
    var sync = false
        private set
    var composition = 0L
        private set

    init {
        require(flags and 0x01000f05.inv() == 0 && flags and 0x404 != 0x404)
        count = data.int
        require(count in 1..1_000_000)
        start = if (flags and 1 != 0) Math.addExact(defaults.base, data.int.toLong()) else previousEnd
        firstFlags = if (flags and 4 != 0) data.int else defaults.flags
        require(data.remaining() == count * Integer.bitCount(flags and 0xf00) * 4)
    }

    fun readSample(index: Int) {
        duration = if (flags and 0x100 != 0) data.int else defaults.duration
        size = if (flags and 0x200 != 0) data.int else defaults.size
        val sampleFlags = when {
            flags and 0x400 != 0 -> data.int
            index == 0 -> firstFlags
            else -> defaults.flags
        }
        sync = sampleFlags and 0x10000 == 0
        composition = when {
            flags and 0x800 == 0 -> 0L
            flags and 0x01000000 != 0 -> data.int.toLong()
            else -> data.fragmentUInt()
        }
    }
}
