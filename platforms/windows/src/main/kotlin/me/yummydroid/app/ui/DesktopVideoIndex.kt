package me.yummydroid.app.ui

import java.io.IOException
import java.nio.channels.FileChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.media.MalformedTransportStream
import me.yummydroid.app.media.ProgressiveMp4
import me.yummydroid.app.media.readFragmentedMp4
import me.yummydroid.app.media.readTransportStream

/** Index the original compressed tracks so the local Windows player can seek by time. */
internal suspend fun indexDesktopVideo(input: FileChannel, output: FileChannel, fragmented: Boolean, durationMs: Long, segmentStarts: Set<Long> = emptySet()) {
    try {
        val context = currentCoroutineContext()
        val writer = ProgressiveMp4(output) { context.ensureActive() }
        if (fragmented) readFragmentedMp4(input, writer) else readTransportStream(input, writer, segmentStarts)
        currentCoroutineContext().ensureActive()
        writer.finish(durationMs)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        // Keep a complete set of segments if indexing failed due to disk I/O.
        if (failure is IOException && failure !is MalformedTransportStream) throw failure
        throw InvalidHlsMedia(failure)
    }
}
