package me.yummydroid.app.media

import java.nio.ByteBuffer

internal enum class TrackKind { VIDEO, AUDIO }

/** One unencrypted AVC or AAC sample entry, including its box size and type. */
internal data class TrackFormat(
    val kind: TrackKind,
    val timescale: Int,
    val entry: ByteArray,
    val width: Int = 0,
    val height: Int = 0,
)

/**
 * A consumer of compressed samples in decode order per track. Timestamps are
 * in that track's timescale on a common timeline, before edit lists. Never
 * zero tracks independently. The caller owns [ByteBuffer] storage after write.
 */
internal interface Mp4SampleSink {
    fun configure(format: TrackFormat)
    fun sample(
        kind: TrackKind,
        data: ByteBuffer,
        dts: Long,
        pts: Long,
        duration: Int,
        sync: Boolean,
    )
}
