package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ProviderStreamModelsTest {
    @Test
    fun incompleteKodikDocumentsIdentifyTheMissingField() {
        val type = "var type = 'serial';"
        val cases = listOf(
            "<html></html>" to "type",
            type to "id",
            "$type var videoId = '42';" to "hash",
        )
        for ((document, field) in cases) {
            val failure = assertFailsWith<PlayerLayoutChanged> { document.kodikParams() }
            assertEquals("Kodik: $field was not found", failure.message)
        }
    }

    @Test
    fun kodikNormalizesAnUnpaddedLinkAndIgnoresEmptySources() {
        val link = KodikLinkDto(src = "Tg9rHO4clODhlK9tkOthj2ZtTu1eVI", type = "video/mp4")
        val video = KodikFtorDto(links = mapOf("1080" to listOf(KodikLinkDto()), "720" to listOf(link)))

        assertEquals(
            KodikStream("https://cdn.test/episode.mp4", "video/mp4", 720),
            video.bestStream(PreferredQuality.Auto),
        )
    }

    @Test
    fun aksorOmitsBlankQualitiesAndFallsBackBelowTheRequestedHeight() {
        val video = AksorVideoDto(
            AksorQualitiesDto(q4k = "https://cdn.test/4k.mp4", q2k = " ", q360 = "https://cdn.test/low.mp4"),
        )

        assertEquals(AksorStream("https://cdn.test/low.mp4", 360), video.bestStream(PreferredQuality.P720))
        assertNull(AksorVideoDto().bestStream(PreferredQuality.Auto))
    }

    @Test
    fun cvhAutoSelectsTheHighestProgressiveSourceWithoutAManifest() {
        val video = CvhVideoDto(
            CvhSourcesDto(mpegMediumUrl = "https://cdn.test/low.mp4", mpegHighUrl = "https://cdn.test/hd.mp4"),
        )

        assertEquals(CvhStream("https://cdn.test/hd.mp4", "video/mp4", 720), video.sources?.bestStream(PreferredQuality.Auto))
        assertNull(CvhSourcesDto().bestStream(PreferredQuality.Auto))
    }

    @Test
    fun emptyCvhPlaylistAndMissingSourcesOfferNoPlayableVariant() {
        assertNull(CvhPlaylistDto().items.selectCvhItem(1, 1, listOf("Studio")))
        assertNull(CvhVideoDto().sources?.bestStream(PreferredQuality.Auto))
    }

    @Test
    fun cvhPlaylistMatchesBothEpisodeAndStudioWhenLineupsChange() {
        val requested = CvhItemDto(vkId = "selected", voiceStudio = "Studio", episode = 2)
        val playlist = CvhPlaylistDto(listOf(
            requested.copy(vkId = "previous", episode = 1),
            requested.copy(vkId = "other", voiceStudio = "Studio Plus"),
            requested,
        ))

        assertEquals(requested, playlist.items.selectCvhItem(1, 2, listOf("Studio")))
        assertNull(playlist.items.selectCvhItem(1, 1, listOf("Studio Plus")))
    }
}
