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
            val flags = tfhd.int
            require(flags and 0x02003b.inv() == 0 && flags and 0x020001 != 0x020001)
            val track = requireNotNull(tracks[tfhd.int]) { "Unknown fragmented MP4 track" }
            val base = when {
                flags and 1 != 0 -> tfhd.long.also { require(it >= 0) }
                flags and 0x020000 != 0 -> start
                else -> previousEnd
            }
            if (flags and 2 != 0) require(tfhd.int == 1)
            val defaults = SampleDefaults(
                duration = if (flags and 8 != 0) tfhd.int else track.duration,
                size = if (flags and 16 != 0) tfhd.int else track.size,
                flags = if (flags and 32 != 0) tfhd.int else track.flags,
            )
            require(!tfhd.hasRemaining())
            val time = when (tfdt.int) {
                0 -> tfdt.fragmentUInt()
                0x01000000 -> tfdt.long
                else -> error("Unsupported MP4 decode time")
            }
            require(time >= 0 && !tfdt.hasRemaining())
            val dts = Math.addExact(time, track.shift)
            require(track.nextDts == null || track.nextDts == dts) { "Discontinuous MP4 track" }
            track.nextDts = dts
            previousEnd = base
            for (run in runs) {
                previousEnd = readRun(run.data, base, previousEnd, track, defaults)
            }
        }
        require(media.isEmpty()) { "Unreferenced MP4 media data" }
    }

    private class SampleDefaults(val duration: Int, val size: Int, val flags: Int)

    private fun readRun(
        run: ByteBuffer,
        base: Long,
        previousEnd: Long,
        track: FragmentTrack,
        defaults: SampleDefaults,
    ): Long {
        val flags = run.int
        require(flags and 0x01000f05.inv() == 0 && flags and 0x404 != 0x404)
        val count = run.int
        require(count in 1..1_000_000)
        val start = if (flags and 1 != 0) Math.addExact(base, run.int.toLong()) else previousEnd
        val firstFlags = if (flags and 4 != 0) run.int else defaults.flags
        require(run.remaining() == count * Integer.bitCount(flags and 0xf00) * 4)
        val range = requireNotNull(media.floorEntry(start)) { "MP4 offset outside media data" }
        var position = start
        var dts = checkNotNull(track.nextDts)
        repeat(count) { index ->
            val duration = if (flags and 0x100 != 0) run.int else defaults.duration
            val size = if (flags and 0x200 != 0) run.int else defaults.size
            val sampleFlags = when {
                flags and 0x400 != 0 -> run.int
                index == 0 -> firstFlags
                else -> defaults.flags
            }
            val composition = when {
                flags and 0x800 == 0 -> 0L
                flags and 0x01000000 != 0 -> run.int.toLong()
                else -> run.fragmentUInt()
            }
            require(duration > 0 && size in 1..MAX_SAMPLE && size <= range.value - position) {
                "Invalid MP4 sample duration or extent"
            }
            if (size > sample.capacity()) {
                sample = ByteBuffer.allocate(maxOf(size, sample.capacity() * 2).coerceAtMost(MAX_SAMPLE))
            }
            val data = readAt(position, size, sample)
            val pts = Math.addExact(dts, composition)
            sink.sample(track.format.kind, data, dts, pts, duration, sampleFlags and 0x10000 == 0)
            dts = Math.addExact(dts, duration.toLong())
            position += size
        }
        track.nextDts = dts
        media.remove(range.key)
        if (range.key < start) media[range.key] = start
        if (position < range.value) media[position] = range.value
        return position
    }
}
