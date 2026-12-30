package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.downloadPlanVoiceKey

class DownloadPlanItemTest {
    @Test
    fun preferredQualityUsesStoredEnumName() {
        assertEquals(PreferredQuality.P1080, item(PreferredQuality.P1080.name).preferredQuality)
    }

    @Test
    fun unknownStoredQualityCannotAuthorizeEvenAFixedFile() {
        val video = downloadPlanTestVideo(1, "CVH", "AniDUB", "1", 720).copy(url = "https://example.test/1.mp4")
        val ticket = item("invalid").copy(groupKey = video.groupKey, voiceKey = video.downloadPlanVoiceKey)
        assertNull(ticket.resolveVideo(listOf(video)))
        assertEquals(video, ticket.copy(qualityName = PreferredQuality.Auto.name).resolveVideo(listOf(video)))
    }

    private fun item(qualityName: String) = DownloadPlanItem(
        episodeKey = "1",
        episodeTitle = "Episode 1",
        videoId = 1,
        voiceKey = "voice",
        voiceTitle = "Voice",
        groupKey = "group",
        qualityName = qualityName,
    )
}
