package me.yummydroid.app.media

import java.util.HexFormat
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.Test

class AvcSpsTest {
    @Test
    fun stripsEscapesAcrossReadsAndHonoursTheNalBoundary() {
        val data = byteArrayOf(99, 103, 0, 0, 3, 2, 0, 0, 3, 3, 99)
        val bits = AvcBits(data, 1, data.lastIndex)
        assertEquals(0, bits.bits(15))
        assertEquals(2, bits.bits(9))
        assertEquals(3, bits.bits(24))
        assertFailsWith<MalformedTransportStream> { bits.flag() }
    }

    @Test
    fun rejectsInvalidEscapeTargetsAndOversizedExpGolombCodes() {
        for (nal in listOf("67000003", "6700000304", "67000003ff")) {
            val data = HexFormat.of().parseHex(nal)
            assertFailsWith<MalformedTransportStream> { AvcBits(data, 0, data.size).bits(24) }
        }
        assertFailsWith<MalformedTransportStream> { AvcBits(ByteArray(5), 0, 5).ue(Int.MAX_VALUE) }
        assertFailsWith<MalformedTransportStream> { AvcBits(byteArrayOf(103, 0x40), 0, 2).ue(0) }
    }

    @Test
    fun mainProfilePictureOrderCycleKeepsTheCroppedDimensionsAligned() {
        // Type 1 with non-reference and field offsets -1/+1, then two reference offsets +2/-2.
        val data = HexFormat.of().parseHex("674d001e546990ac0a02ff95")
        assertEquals(AvcSps(1, 640, 360), parseAvcSps(data))
    }

    @Test
    fun highProfileReadsAllCoefficientsOfAnExplicitEightByEightScalingList() {
        // First 8x8 list uses deltas +1, -1 and 62 zeroes, with no early default-matrix marker.
        val data = HexFormat.of().parseHex("6764001ead029fffffffffffffffee8141f9")
        assertEquals(AvcSps(0, 320, 240), parseAvcSps(data))
    }

    @Test
    fun highProfileScalingMatrixAndInterlacedCroppingPreserveTheSpsId() {
        // Two columns and two map rows. Cropping removes four pixels horizontally and eight vertically.
        val data = HexFormat.of().parseHex("6764001e6b611016891a4920")
        assertEquals(AvcSps(2, 28, 56), parseAvcSps(data))
        // 4:2:2 chroma, increased luma depth and increased chroma depth, respectively.
        for (invalid in listOf("6764001e6f611016891a4920", "6764001e69584405a2469248", "6764001e6a984405a2469248")) {
            assertFailsWith<MalformedTransportStream> { parseAvcSps(HexFormat.of().parseHex(invalid)) }
        }
    }
}
