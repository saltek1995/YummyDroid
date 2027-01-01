package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

class ClientHlsTransferTest {
    private val source = HlsSingleFilePlan(
        0, "init", "mp4", 0,
        listOf(HlsMediaSegment("video", null, 2.0, 4L..9L)), 0L..3L,
    )
    private val plan = OfflineHlsPlan(
        listOf(OfflineHlsPart("init", 0L..3L, 0), OfflineHlsPart("video", 4L..9L, 2000)),
        true, 2000, source.signature(),
    )

    @Test
    fun partLimitIncludesBothEndpointsAndRejectsInvalidOffsetsBeforeWriting() {
        assertEquals(10L, ClientHlsTransfer(plan, partLimit = 6, fileLimit = 10).total)
        for (range in listOf(-1L..2L, 9L..4L, 4L..10L)) {
            val media = plan.parts.last().copy(range = range)
            val broken = plan.copy(parts = listOf(plan.parts.first(), media))
            val failure = assertFailsWith<IOException> {
                ClientHlsTransfer(broken, partLimit = 6, fileLimit = 100)
            }
            assertEquals("Invalid media range", failure.message, range.toString())
        }
    }

    @Test
    fun legacyFormatsResolveToTheSameDurablePrefixAndRejectWrongSizes() = runBlocking {
        val transfer = ClientHlsTransfer(plan, 100, 200)
        val json = """{"version":1,"signature":"${plan.signature}","completed":1,"bytes":4,"total":10}"""
        val saved = Json.decodeFromString<HlsCheckpoint>(json)
        assertEquals(saved, ClientHlsTransfer(source).legacyCheckpoint(true, 0, 4))
        assertFalse(transfer.restore(saved.copy(version = 2), 4))
        assertFalse(transfer.restore(saved.copy(total = 9), 4))
        assertFalse(transfer.restore(saved.copy(signature = "changed"), 4))
        assertFalse(transfer.restore(saved.copy(bytes = 3), 4))
        assertFalse(transfer.restore(saved, 3))
        assertTrue(transfer.restore(saved, 7))
        assertFalse(transfer.needsInit)
        assertEquals(4L, transfer.committed)
        assertFailsWith<IOException> { transfer.requireComplete(4L) }
        var published: HlsCheckpoint? = null
        assertEquals(10L, transfer.writeRemaining(
            append = { part, start ->
                assertEquals(1, part)
                assertEquals(4L, start)
                10L
            },
            persist = { published = it },
        ))
        val restarted = ClientHlsTransfer(source)
        assertTrue(restarted.restore(published, 10))
        restarted.writeRemaining({ _, _ -> error("already written") }, { error("already saved") })
        restarted.requireComplete(10)
        assertFailsWith<IOException> { restarted.requireComplete(11) }
        Unit
    }

    @Test
    fun failedPayloadOrCheckpointCannotAdvanceProgress() = runBlocking {
        val transfer = ClientHlsTransfer(source.copy(initUrl = null, initRange = null))
        assertFalse(transfer.restore(transfer.legacyCheckpoint(true, 0, 2), 2))
        assertFailsWith<IOException> {
            transfer.writeRemaining({ _, _ -> 2L }, { error("short input") })
        }
        assertFailsWith<IOException> {
            transfer.writeRemaining({ _, _ -> 6L }, { throw IOException("full disk") }, { error("not committed") })
        }
        assertEquals(0, transfer.nextSegmentIndex)
        assertEquals(0L, transfer.committed)
        val events = mutableListOf<String>()
        transfer.writeRemaining(
            append = { _, _ -> events += "write"; 6L },
            persist = { events += "save" },
            onCommit = { events += "publish" },
        )
        assertEquals(listOf("write", "save", "publish"), events)
    }
}
