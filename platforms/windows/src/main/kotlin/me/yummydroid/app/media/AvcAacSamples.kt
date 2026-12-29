package me.yummydroid.app.media

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

private const val TS_CLOCK = 90_000
private const val MAX_NALS = 4096
private const val AAC_FRAME_SAMPLES = 1024
private val aacRates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

/** Converts complete TS PES payloads without decoding or resetting either track's time origin. */
internal class AvcAacSamples(private val sink: Mp4SampleSink) {
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private var pictureSetId: Int? = null
    private var audioConfig: Int? = null
    private var nextAudioTime: Long? = null

    fun video(payload: ByteArray, dts90k: Long, pts90k: Long) {
        tsCheck(payload.size in 5..(32 * 1024 * 1024), "Invalid AVC PES size")
        // A three-byte Annex B prefix grows by one byte when replaced with a four-byte length.
        val sample = ByteBuffer.allocate(payload.size + minOf(MAX_NALS, payload.size / 5))
        var hasSlice = false
        var idr = false
        payload.forEachNal { start, end ->
            val header = payload[start].toInt()
            tsCheck(header >= 0, "Invalid AVC NAL header")
            val type = header and 31
            when (type) {
                7, 8 -> {
                    tsCheck(!hasSlice && header and 0x60 != 0 && end - start in 4..65535, "Invalid AVC parameter set")
                    val nal = payload.copyOfRange(start, end)
                    if (type == 7) {
                        tsCheck(sps == null || nal.contentEquals(sps), "Changed AVC SPS")
                        sps = nal
                    } else {
                        tsCheck(pps == null || nal.contentEquals(pps), "Changed AVC PPS")
                        pps = nal
                    }
                }
                1, 5 -> {
                    val slice = AvcBits(payload, start, end)
                    val firstMb = slice.ue(1_048_575)
                    tsCheck((firstMb == 0) == !hasSlice, "Expected one AVC picture per PES")
                    tsCheck(!hasSlice || idr == (type == 5), "Mixed AVC slice types")
                    idr = type == 5
                    tsCheck(idr || pictureSetId != null, "Missing initial AVC key frame")
                    val sliceType = slice.ue(9) % 5
                    tsCheck(!idr || (header and 0x60 != 0 && sliceType == 2), "Invalid AVC IDR slice")
                    val id = slice.ue(255)
                    if (pictureSetId == null) configureVideo()
                    tsCheck(id == pictureSetId, "Unknown AVC PPS")
                    hasSlice = true
                    sample.putInt(end - start).put(payload, start, end - start)
                }
                6 -> sample.putInt(end - start).put(payload, start, end - start) // SEI
                9 -> tsCheck(!hasSlice, "Multiple AVC access units")
                10, 11, 12 -> Unit // End markers and filler are not needed in MP4.
                else -> throw MalformedTransportStream("Unsupported AVC NAL type")
            }
        }
        tsCheck(hasSlice, "Missing AVC picture")
        sink.sample(TrackKind.VIDEO, sample.flip(), dts90k, pts90k, duration = 0, sync = idr)
    }

    private fun configureVideo() {
        val sequence = sps ?: throw MalformedTransportStream("Missing AVC SPS")
        val picture = pps ?: throw MalformedTransportStream("Missing AVC PPS")
        val dimensions = parseAvcSps(sequence)
        val bits = AvcBits(picture, 0, picture.size)
        pictureSetId = bits.ue(255)
        tsCheck(bits.ue(31) == dimensions.id, "Unknown AVC SPS")
        val entry = avcEntry(sequence, picture, dimensions)
        sink.configure(TrackFormat(TrackKind.VIDEO, TS_CLOCK, entry, dimensions.width, dimensions.height))
    }

    fun audio(payload: ByteArray, pts90k: Long) {
        tsCheck(payload.size in 8..65535, "Invalid AAC PES size")
        var offset = 0
        var time = 0L
        while (offset < payload.size) {
            fun byte(i: Int) = payload.tsByte(offset + i)
            tsCheck(payload.size - offset >= 7 && byte(0) == 0xff && byte(1) and 0xf6 == 0xf0, "Invalid ADTS header")
            val headerSize = if (byte(1) and 1 == 1) 7 else 9
            val length = ((byte(3) and 3) shl 11) or (byte(4) shl 3) or (byte(5) ushr 5)
            tsCheck(length > headerSize && length <= payload.size - offset, "Truncated ADTS frame")
            tsCheck(byte(2) ushr 6 == 1 && byte(6) and 3 == 0, "Expected one AAC-LC block")
            val frequencyIndex = (byte(2) ushr 2) and 15
            val channelConfig = ((byte(2) and 1) shl 2) or (byte(3) ushr 6)
            // Version zero mp4a stores the sample rate as an unsigned 16.16 fixed-point number.
            tsCheck(frequencyIndex in 2..12 && channelConfig != 0, "Unsupported AAC parameters")
            val rate = aacRates[frequencyIndex]
            val config = (2 shl 11) or (frequencyIndex shl 7) or (channelConfig shl 3)
            if (audioConfig == null) {
                audioConfig = config
                val channels = if (channelConfig == 7) 8 else channelConfig
                sink.configure(TrackFormat(TrackKind.AUDIO, rate, aacEntry(rate, channels, config)))
            }
            tsCheck(audioConfig == config, "Changed AAC configuration")
            if (offset == 0) {
                // Round a PES time once. Adjacent PES boundaries can differ by one sample
                // after quantization to 90 kHz, especially for 44.1 kHz AAC.
                val scaled = Math.floorDiv(pts90k, TS_CLOCK) * rate +
                    (Math.floorMod(pts90k, TS_CLOCK).toLong() * rate + TS_CLOCK / 2) / TS_CLOCK
                time = nextAudioTime ?: scaled
                tsCheck(scaled in (time - 1)..(time + 1), "Discontinuous AAC timestamps")
            }
            val raw = ByteBuffer.wrap(payload, offset + headerSize, length - headerSize).slice()
            sink.sample(TrackKind.AUDIO, raw, time, time, AAC_FRAME_SAMPLES, sync = true)
            time += AAC_FRAME_SAMPLES
            offset += length
        }
        nextAudioTime = time
    }

    fun finish() {
        tsCheck(pictureSetId != null, "Missing AVC video")
    }
}

private inline fun ByteArray.forEachNal(consume: (Int, Int) -> Unit) {
    var start = -1
    var zeros = 0
    var count = 0
    for (i in indices) {
        if (this[i].toInt() == 0) {
            zeros++
            continue
        }
        if (this[i].toInt() == 1 && zeros >= 2) {
            val end = i - zeros
            if (start < 0) {
                tsCheck(end == 0, "Invalid AVC prefix")
            } else {
                tsCheck(end - start >= 2, "Empty AVC NAL")
                consume(start, end)
            }
            tsCheck(++count <= MAX_NALS, "Excessive AVC NAL count")
            start = i + 1
        }
        zeros = 0
    }
    tsCheck(start >= 0 && size - zeros - start >= 2, "Truncated AVC NAL")
    consume(start, size - zeros)
}

private fun sampleBox(type: String, body: DataOutputStream.() -> Unit): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use {
        it.writeInt(0)
        it.writeBytes(type)
        it.body()
    }
    return bytes.toByteArray().apply { ByteBuffer.wrap(this).putInt(size) }
}

private fun avcEntry(sps: ByteArray, pps: ByteArray, size: AvcSps) = sampleBox("avc1") {
    writeLong(1) // reserved bytes and data_reference_index
    write(ByteArray(16))
    writeShort(size.width)
    writeShort(size.height)
    writeInt(72 shl 16)
    writeInt(72 shl 16)
    writeInt(0)
    writeShort(1)
    write(ByteArray(32)) // compressor name
    writeShort(24)
    writeShort(-1)
    write(sampleBox("avcC") {
        writeByte(1)
        write(sps, 1, 3) // profile, compatibility and level
        writeByte(0xff) // four-byte NAL lengths
        writeByte(0xe1) // one SPS
        writeShort(sps.size)
        write(sps)
        writeByte(1)
        writeShort(pps.size)
        write(pps)
        if (sps[1].toInt() == 100) writeInt(0xfdf8f800.toInt()) // High, 4:2:0, 8-bit, no extensions
    })
}

private fun aacEntry(rate: Int, channels: Int, config: Int) = sampleBox("mp4a") {
    writeLong(1)
    writeLong(0)
    writeShort(channels)
    writeShort(16)
    writeInt(0)
    writeInt(rate shl 16)
    write(sampleBox("esds") {
        writeInt(0)
        write(byteArrayOf(3, 25, 0, 2, 0)) // ES_Descriptor
        write(byteArrayOf(4, 17, 0x40, 0x15, 0, 0x20, 0)) // MPEG-4 audio, 8192-byte buffer
        writeLong(0) // unknown max and average bit rates
        writeShort(0x0502) // DecoderSpecificInfo
        writeShort(config)
        write(byteArrayOf(6, 1, 2)) // SLConfigDescriptor
    })
}
