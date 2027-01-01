package me.yummydroid.app.ui

import me.yummydroid.app.data.EpisodeKind
import me.yummydroid.app.data.EpisodeMetadata
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class EpisodeMetadataTest {
    @Test
    fun explicitLabelsRetainTheSuppliedNumberAndPunctuation() {
        assertEquals(EpisodeMetadata(EpisodeKind.Filler, "013"), episodeMetadata("013 [Филлер]"))
        assertEquals(EpisodeMetadata(EpisodeKind.Filler, "2"), episodeMetadata("Філер №2"))
        assertEquals(EpisodeMetadata(EpisodeKind.Recap, "8,5"), episodeMetadata("8,5 (RECAP)"))
        assertEquals(EpisodeMetadata(EpisodeKind.Recap, "10"), episodeMetadata("10 — рекап"))
        assertEquals(EpisodeMetadata(EpisodeKind.Special, "2"), episodeMetadata("Special-2"))
        assertEquals(EpisodeMetadata(EpisodeKind.Special, "1.5"), episodeMetadata("Спецвипуск 1.5"))
        assertEquals(EpisodeMetadata(EpisodeKind.Ova, "01"), episodeMetadata("OVA #01"))
        assertEquals(EpisodeMetadata(EpisodeKind.Oad, "3"), episodeMetadata("OAD3"))
    }

    @Test
    fun unnumberedLabelsHaveNoInventedOrdinal() {
        assertEquals(EpisodeMetadata(EpisodeKind.Special, null), episodeMetadata(" (Special Episode) "))
        assertEquals(EpisodeMetadata(EpisodeKind.Recap, null), episodeMetadata("Рекап"))
        assertEquals(EpisodeMetadata(EpisodeKind.Ona, null), episodeMetadata("[ONA]"))
    }

    @Test
    fun numbersAmbiguousShorthandAndTitlesDoNotImplyEpisodeKinds() {
        listOf(
            "", "0", "00", "12.5", "12,5", "1-12", "1", "SP", "S2", "EX", "Bonus",
            "Trailer", "Special trailer", "OVA preview", "Filler-free", "not a recap",
            "Special 2: new story", "1 (filler) 2", "OVA 1 / OVA 2", "1 [Recap",
            "OVA" + "0".repeat(100),
        ).forEach { label -> assertNull(episodeMetadata(label), label) }
    }
}
