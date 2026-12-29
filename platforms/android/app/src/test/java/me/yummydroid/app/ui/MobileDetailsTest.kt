package me.yummydroid.app.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MobileDetailsTest {
    @Test fun galleryStillTakesPrecedenceAndNeverRepeatsThePoster() {
        val frames = listOf("  ", "poster", " first ", "second", "first")
        val choices = (0..30).map { seed ->
            selectDetailsBackdrop(frames, "poster", "cover", kotlin.random.Random(seed))
        }
        assertEquals(setOf<String?>("first", "second"), choices.toSet())
        assertEquals("only", selectDetailsBackdrop(listOf("only"), "poster", "cover"))
        assertEquals("cover", selectDetailsBackdrop(listOf("poster"), "poster", "cover"))
        assertNull(selectDetailsBackdrop(listOf(" ", "poster"), "poster", "poster"))
        assertNull(selectDetailsBackdrop(emptyList(), "", null))
    }

    @Test fun artworkReservesSpaceOnlyInPortraitOnPhones() {
        val phone = resolveDetailsHeroLayoutGeometry(390.dp, 840.dp, hasArtwork = true)
        assertTrue(phone.mobilePortrait && phone.mobileBanner)
        assertTrue(phone.topPadding > phone.verticalPadding)
        val plain = resolveDetailsHeroLayoutGeometry(390.dp, 840.dp)
        assertTrue(plain.mobilePortrait && !plain.mobileBanner)
        assertEquals(plain.verticalPadding, plain.topPadding)
        for (other in listOf(
            resolveDetailsHeroLayoutGeometry(390.dp, 840.dp, hasArtwork = true, television = true),
            resolveDetailsHeroLayoutGeometry(840.dp, 390.dp, hasArtwork = true),
            resolveDetailsHeroLayoutGeometry(700.dp, 980.dp, fontScale = 1.5f, hasArtwork = true),
        )) {
            assertFalse(other.mobilePortrait || other.mobileBanner)
            assertEquals(other.verticalPadding, other.topPadding)
        }
    }

    @Test fun densityScalingAndCameraClearanceUseTheActualPhoneWindow() {
        val phone = resolveDetailsHeroLayoutGeometry(
            780.dp, 1680.dp, responsiveWidth = 390.dp, responsiveHeight = 840.dp,
            cutout = TopCutout(360.dp, 420.dp, 72.dp), hasArtwork = true,
        )
        assertTrue(phone.mobileBanner)
        assertTrue(phone.topPadding >= 72.dp)
        assertTrue(phone.topPadding >= 76.dp)
        val tallNotch = resolveDetailsHeroLayoutGeometry(
            320.dp, 680.dp, cutout = TopCutout(50.dp, 260.dp, 84.dp), hasArtwork = true,
        )
        assertEquals(88.dp, tallNotch.topPadding)
    }
}
