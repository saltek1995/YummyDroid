package me.yummydroid.app.data

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.SerializationException

class ReplayQueueTest {
    private val directory = Files.createTempDirectory("queue-replay").toFile()
    private val file = directory.resolve("pending.json")
    private val lock = Any()
    private var decodes = 0

    private fun queue() = ReplayQueue(
        file, lock,
        decode = { text ->
            decodes++
            AppJson.decodeFromString<List<String>>(text)
        },
        encode = { entries -> entries.encodeAppJson() },
    )

    @AfterTest
    fun cleanUp() { directory.deleteRecursively() }

    @Test
    fun replayDecodesAnUnchangedQueueOnceAndPublishesOnlyAfterEachReplacement() {
        val replay = queue()
        val initial = listOf("a", "b", "c")
        file.writeJson(initial)
        val snapshot = replay.snapshot()
        for ((index, item) in snapshot.withIndex()) {
            assertEquals(initial.drop(index), replay.snapshot())
            assertTrue(replay.acknowledge(item, requireHead = true) { pending ->
                assertEquals(initial.drop(index + 1), pending)
                assertEquals(pending, AppJson.decodeFromString<List<String>>(file.readText()))
            })
        }
        assertEquals(initial, snapshot)
        assertTrue(replay.snapshot().isEmpty())
        assertEquals(1, decodes)
    }

    @Test
    fun sameSizeReplacementAndDeletionInvalidateTheSnapshotBetweenReplies() {
        val replay = queue()
        assertTrue(replay.snapshot().isEmpty())
        file.writeJson(listOf("a", "b"))
        val time = file.lastModified()
        assertEquals("a", replay.snapshot().first())
        file.writeJson(listOf("c", "a"))
        assertTrue(file.setLastModified(time))
        assertFalse(replay.acknowledge("a", requireHead = true) { error("Superseded head") })
        assertFalse(replay.acknowledge("b", requireHead = false) { error("Missing vote") })
        assertTrue(replay.acknowledge("a", requireHead = false))
        assertEquals(listOf("c"), replay.snapshot())
        assertTrue(file.delete())
        assertFalse(replay.acknowledge("c", requireHead = true))
        assertFalse(file.exists())
    }

    @Test
    fun malformedReplacementCannotUseThePreviousSnapshotOrAcknowledgeASecondTime() {
        val replay = queue()
        file.writeJson(listOf("a"))
        assertEquals(listOf("a"), replay.snapshot())
        file.writeText("[")
        assertFailsWith<SerializationException> { replay.acknowledge("a", requireHead = true) }
        assertFailsWith<SerializationException> { replay.snapshot() }
        assertEquals("[", file.readText())
        file.writeJson(listOf("b"))
        assertTrue(replay.acknowledge("b", requireHead = true))
        assertFalse(replay.acknowledge("b", requireHead = true))
    }
}
