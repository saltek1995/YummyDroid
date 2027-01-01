package me.yummydroid.app.ui

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

@androidx.annotation.OptIn(UnstableApi::class)
internal class ProgressiveFixtureDataSource(
    private val bytes: ByteArray,
    private val maxReadBytes: Int = Int.MAX_VALUE,
) : DataSource {
    var readCalls = 0
    var closeCalls = 0
    var position = 0
        private set

    override fun addTransferListener(transferListener: TransferListener) = Unit

    override fun open(dataSpec: DataSpec): Long {
        position = dataSpec.position.toInt()
        return (bytes.size - position).toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        readCalls++
        if (position == bytes.size) return C.RESULT_END_OF_INPUT
        val count = minOf(length, maxReadBytes, bytes.size - position)
        bytes.copyInto(buffer, offset, position, position + count)
        position += count
        return count
    }

    override fun getUri(): Uri? = null

    override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()

    override fun close() {
        closeCalls++
    }
}
