package me.yummydroid.app

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File

internal fun sampleCounts(file: File): Map<String, Int> {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(file.absolutePath)
        val mimeTypes = List(extractor.trackCount) {
            extractor.selectTrack(it)
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty()
        }
        val counts = IntArray(mimeTypes.size)
        while (extractor.sampleTrackIndex >= 0) {
            counts[extractor.sampleTrackIndex]++
            if (!extractor.advance()) break
        }
        mimeTypes.indices.associate { mimeTypes[it] to counts[it] }
    } finally {
        extractor.release()
    }
}
