package me.yummydroid.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.PlaybackProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WatchHistoryProgressSyncTest {
    @Test
    fun storingRemoteHistoryOnlyWritesTheReceivedSnapshot() = runBlocking {
        val stored = mutableListOf<PlaybackProgress>()
        val sync = WatchHistoryProgressSync(
            readProgress = { stored },
            saveProgressIfNewer = stored::add,
            fetchHistoryPage = { _, _ -> emptyList() },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val remote = listOf(watchHistoryProgress(1, 10, updatedAtMs = 100))
        sync.storeRemoteHistory(remote)
        assertEquals(remote, stored)
    }

    @Test
    fun remoteFetchReturnsFailureWithoutThrowing() = runBlocking {
        val failure = IllegalStateException("offline")
        val sync = WatchHistoryProgressSync(
            readProgress = { emptyList() },
            saveProgressIfNewer = {},
            fetchHistoryPage = { _, _ -> throw failure },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val result = sync.fetchRemoteHistory()

        assertTrue(result.isFailure)
        assertEquals(failure, result.exceptionOrNull())
    }
}
