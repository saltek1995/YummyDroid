package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReadingImageTest {
    @Test
    fun onlyAReadyIllustrationCanOpenAndFailureRetriesOnlyThatImage() {
        val actions = mutableListOf<String>()
        fun illustration(id: String) = ArtworkFrame(
            ArtworkPage.Illustration, 0,
            expand = { actions += "open $id" }, retry = { actions += "retry $id" },
        )
        val first = illustration("first")
        val second = illustration("second")
        assertNull(first.action(ArtworkLoad.Loading))
        checkNotNull(first.action(ArtworkLoad.Failed)).invoke()
        checkNotNull(second.action(ArtworkLoad.Ready)).invoke()
        checkNotNull(first.action(ArtworkLoad.Ready)).invoke()
        assertEquals(listOf("retry first", "open second", "open first"), actions)
    }

    @Test
    fun viewerNeverExpandsAgainAndOnlyItsCurrentPageCanRetry() {
        var retries = 0
        fun frame(page: ArtworkPage) = ArtworkFrame(page, 1, { error("Nested viewer") }) { retries++ }
        val current = frame(ArtworkPage.Current)
        val adjacent = frame(ArtworkPage.Adjacent)
        for (load in ArtworkLoad.entries) assertNull(adjacent.action(load))
        assertNull(current.action(ArtworkLoad.Loading))
        assertNull(current.action(ArtworkLoad.Ready))
        checkNotNull(current.action(ArtworkLoad.Failed)).invoke()
        assertEquals(1, retries)
    }
}
