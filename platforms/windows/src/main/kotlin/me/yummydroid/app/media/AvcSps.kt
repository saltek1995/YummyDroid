package me.yummydroid.app.media

/** Read the RBSP directly from the NAL, skipping emulation-prevention bytes as needed. */
internal class AvcBits(private val bytes: ByteArray, start: Int, private val end: Int) {
    private var offset = start + 1 // NAL header
    private var remaining = 0
    private var value = 0
    private var zeroes = 0

    private fun bit(): Int {
        if (remaining == 0) {
            value = readRbspByte()
            zeroes = if (value == 0) zeroes + 1 else 0
            remaining = 8
        }
        remaining--
        return (value ushr remaining) and 1
    }

    private fun readRbspByte(): Int {
        tsCheck(offset < end, "Truncated AVC header")
        if (zeroes == 2 && bytes[offset].toInt() == 3) {
            offset++
            tsCheck(offset < end && bytes[offset].toInt() in 0..3, "Invalid AVC escape")
            zeroes = 0
        }
        return bytes[offset++].toInt() and 0xff
    }

    fun flag() = bit() == 1

    fun bits(count: Int): Int {
        var result = 0
        repeat(count) { result = (result shl 1) or bit() }
        return result
    }

    /** Unsigned Exp-Golomb with a field-specific bound before use in lengths or loops. */
    fun ue(max: Int): Int {
        var zeros = 0
        while (!flag()) tsCheck(++zeros <= 30, "AVC code overflow")
        val result = (1 shl zeros) - 1 + bits(zeros)
        tsCheck(result <= max, "Invalid AVC code")
        return result
    }
}

internal data class AvcSps(val id: Int, val width: Int, val height: Int)

/** Baseline, Main and High with 8-bit 4:2:0 samples. The SPS itself is retained verbatim in avcC. */
internal fun parseAvcSps(nal: ByteArray): AvcSps = with(AvcBits(nal, 0, nal.size)) {
    val profile = bits(8)
    tsCheck(profile == 66 || profile == 77 || profile == 100, "Unsupported AVC profile")
    bits(16) // constraint flags, level_idc
    val id = ue(31)
    if (profile == 100) readHighProfile()
    ue(12) // log2_max_frame_num_minus4
    skipPictureOrder()
    ue(16) // max_num_ref_frames
    flag() // gaps_in_frame_num_value_allowed_flag
    readDimensions(id)
}

private fun AvcBits.readDimensions(id: Int): AvcSps {
    val columns = ue(1023) + 1
    val rows = ue(1023) + 1
    val fields = if (flag()) 1 else {
        flag() // mb_adaptive_frame_field_flag
        2
    }
    flag() // direct_8x8_inference_flag
    var width = columns * 16
    var height = rows * 16 * fields
    if (flag()) {
        width -= 2 * (ue(8192) + ue(8192))
        height -= 2 * fields * (ue(8192) + ue(8192))
    }
    flag() // vui_parameters_present_flag
    tsCheck(width in 1..16384 && height in 1..16384, "Invalid AVC dimensions")
    return AvcSps(id, width, height)
}

private fun AvcBits.readHighProfile() {
    tsCheck(ue(3) == 1 && ue(6) == 0 && ue(6) == 0, "Expected 8-bit AVC 4:2:0")
    flag() // qpprime_y_zero_transform_bypass_flag
    if (flag()) skipScalingMatrix()
}

private fun AvcBits.skipScalingMatrix() {
    repeat(8) { i ->
        if (flag()) skipScalingList(if (i < 6) 16 else 64)
    }
}

private fun AvcBits.skipPictureOrder() {
    when (ue(2)) { // pic_order_cnt_type
        0 -> ue(12)
        1 -> {
            flag()
            // These signed offsets can be discarded without mapping sign and magnitude.
            ue(Int.MAX_VALUE)
            ue(Int.MAX_VALUE)
            repeat(ue(255)) { ue(Int.MAX_VALUE) }
        }
    }
}

private fun AvcBits.skipScalingList(size: Int) {
    var scale = 8
    repeat(size) {
        val code = ue(256)
        val delta = if (code and 1 == 0) -(code / 2) else (code + 1) / 2
        scale = (scale + delta) and 255
        if (scale == 0) return
    }
}
