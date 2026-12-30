package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackSourceSelectionTest {
    @Test
    fun extraQualityAndSitePriorityCannotIntroduceAnAlternativeVideo() {
        val selected = kodikSourceVideo()
        val others = listOf(cvhSourceVideo(), selected.copy(id = selected.id + 1),
            selected.copy(url = "https://other.invalid/high/1080p"))
        for (pool in listOf(others, others + selected, listOf(selected) + others)) {
            assertEquals(listOf(selected), selected.playbackMetadataCandidates(pool))
        }
    }
}
