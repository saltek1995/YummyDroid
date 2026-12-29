package me.yummydroid.app.data

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import me.yummydroid.app.data.ProfileImageKind.Avatar
import me.yummydroid.app.data.ProfileImageKind.Banner

class ProfileImagePreparationTest {
    @Test
    fun allExifOrientationsRotateAndReflectTheBannerAroundItsCentre() {
        val transforms = mapOf(
            1 to Triple(0f, 1f, 1f),
            2 to Triple(0f, -1f, 1f),
            3 to Triple(180f, 1f, 1f),
            4 to Triple(0f, 1f, -1f),
            5 to Triple(90f, 1f, -1f),
            6 to Triple(90f, 1f, 1f),
            7 to Triple(90f, -1f, 1f),
            8 to Triple(270f, 1f, 1f),
            0 to Triple(0f, 1f, 1f),
            9 to Triple(0f, 1f, 1f),
        )
        for ((orientation, transform) in transforms) {
            val plan = ProfileImagePlan(Banner, 1370, 1370, orientation)
            assertEquals(transform, Triple(plan.rotation, plan.scaleX, plan.scaleY), "EXIF $orientation")
            assertEquals(685f, plan.centerX)
            assertEquals(85f, plan.centerY)
            if (orientation in 5..8) {
                assertEquals(listOf(600, 0, 770, 1370), plan.crop())
                assertEquals(ProfileImagePlan.Bounds(-85f, -685f, 85f, 685f), plan.destination())
            } else {
                assertEquals(listOf(0, 600, 1370, 770), plan.crop())
                assertEquals(ProfileImagePlan.Bounds(-685f, -85f, 685f, 85f), plan.destination())
            }
        }
    }

    @Test
    fun centreCropLeavesTheSparePixelOnTheRightOrBottomAndNeverEmptiesTheRegion() {
        assertEquals(listOf(1, 0, 4, 3), ProfileImagePlan(Avatar, 6, 3, 1).crop())
        assertEquals(listOf(0, 1, 3, 4), ProfileImagePlan(Avatar, 3, 6, 1).crop())
        val tiny = ProfileImagePlan(Banner, 1, 1, 1)
        assertEquals(listOf(0, 0, 1, 1), tiny.crop())
        assertEquals(1, tiny.sampleSize)
        assertEquals(ProfileImagePlan.Bounds(-685f, -685f, 685f, 685f), tiny.destination())
        assertFailsWith<IllegalArgumentException> { ProfileImagePlan(Avatar, 0, 10, 1) }
        assertFailsWith<IllegalArgumentException> { ProfileImagePlan(Banner, 10, -1, 1) }
    }

    @Test
    fun regionSamplingUsesPowersOfTwoAndFillsTheTargetAfterDecoderRounding() {
        val plan = ProfileImagePlan(Avatar, 1750, 1900, 1)
        assertEquals(4, plan.sampleSize)
        assertEquals(ProfileImagePlan.Bounds(-125f, -125.25f, 125f, 125.25f), plan.destination(500, 501))
        assertFailsWith<IllegalArgumentException> { plan.destination(1, 0) }
        val huge = ProfileImagePlan(Banner, 27_400, Int.MAX_VALUE, 1)
        assertEquals(16, huge.sampleSize)
        assertEquals(27_400, huge.right - huge.left)
        assertEquals(3_400, huge.bottom - huge.top)
        assertEquals((Int.MAX_VALUE - 3_400) / 2, huge.top)
    }

    @Test
    fun fullDecodeLimitsAreInclusiveAndCheckTheActualFormat() {
        with(BufferedProfileImage) {
            requireLength(1)
            requireLength(20L * 1024 * 1024)
            assertFailsWith<IllegalArgumentException> { requireLength(0) }
            assertFailsWith<IllegalArgumentException> { requireLength(20L * 1024 * 1024 + 1) }
            requireSource("PNG", 6_000, 4_000)
            requireSource("JPEG", 16_384, 1)
            requireSource("WEBP", 1, 16_384)
            assertFailsWith<IllegalArgumentException> { requireSource("GIF", 1, 1) }
            assertFailsWith<IllegalArgumentException> { requireSource("PNG", 6_000, 4_001) }
            assertFailsWith<IllegalArgumentException> { requireSource("JPEG", 16_385, 1) }
            assertFailsWith<IllegalArgumentException> { requireSource("WEBP", 1, 16_385) }
            assertFailsWith<IllegalArgumentException> { requireSource("PNG", 0, 1) }
        }
    }

    @Test
    fun pngHeaderAndByteBoundsAreCheckedForTheChosenDestination() {
        for (kind in ProfileImageKind.entries) {
            val limit = if (kind == Avatar) 2_000_000 else 4_000_000
            val png = ByteBuffer.allocate(limit).putLong(0x89504E470D0A1A0AuL.toLong())
                .putInt(13).putInt(0x49484452).putInt(kind.width).putInt(kind.height).array()
            assertSame(png, kind.validatedPng(png))
            assertFailsWith<IllegalArgumentException> { kind.validatedPng(png.copyOf(23)) }
            assertFailsWith<IllegalArgumentException> { kind.validatedPng(png.copyOf(limit + 1)) }
            for (offset in listOf(0, 11, 12, 19, 23)) {
                val damaged = png.copyOf(24)
                damaged[offset] = (damaged[offset] + 1).toByte()
                assertFailsWith<IllegalArgumentException> { kind.validatedPng(damaged) }
            }
            val other = if (kind == Avatar) Banner else Avatar
            assertFailsWith<IllegalArgumentException> { other.validatedPng(png.copyOf(24)) }
        }
    }

    private fun ProfileImagePlan.crop() = listOf(left, top, right, bottom)
}
