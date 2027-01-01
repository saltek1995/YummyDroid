package me.yummydroid.app.data

import java.io.IOException
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class SocialDraftStorageTest {
    @get:Rule val folder = TemporaryFolder()
    private val secret = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AuthTokenCipher { secret }
    private val message = SocialDraftKey(17, SocialDraftKind.Message, 23)
    private val reply = SocialDraftKey(17, SocialDraftKind.Reply, 23, 12, 14, CommentTarget.Anime.name)
    private val draft = SocialDraft("  Private message\nПривет 🌿  ", replyId = 78)

    private fun storage() = SocialDraftStorage(folder.root, cipher)
    private fun onlyFile() = folder.root.listFiles()!!.single()

    @Test
    fun preservesExactTextAndReplyAcrossReopeningWithoutPlaintextOrUnnecessaryWrites() = runBlocking {
        val store = storage()
        assertNull(store.read(message))
        store.save(message, draft)
        val encoded = onlyFile().readText()
        assertFalse(encoded.contains("Private message"))
        assertFalse(encoded.contains("Привет"))
        assertFalse(encoded.contains("replyId"))
        assertEquals(draft, storage().read(message))
        storage().save(message, draft)
        assertEquals(encoded, onlyFile().readText())
        store.save(message, SocialDraft("  "))
        assertEquals(SocialDraft("  "), store.read(message))
        store.save(message, SocialDraft(""))
        assertNull(store.read(message))
        store.save(message, draft)
        store.save(message, null)
        assertNull(store.read(message))
    }

    @Test
    fun separatesAccountsConversationsCommentTargetsThreadsAndRecipients() = runBlocking {
        val keys = listOf(
            message, message.copy(profileId = 99), message.copy(objectId = 42),
            message.copy(kind = SocialDraftKind.AnimeComment),
            message.copy(kind = SocialDraftKind.Discussion, target = CommentTarget.Post.name),
            message.copy(kind = SocialDraftKind.Discussion, target = CommentTarget.Review.name),
            reply, reply.copy(threadId = 15), reply.copy(recipientId = 15), reply.copy(target = CommentTarget.Post.name),
        )
        // Each destination must survive writes and removal from a different editor instance.
        keys.forEachIndexed { index, key -> storage().save(key, SocialDraft("draft $index")) }
        storage().save(reply, null)
        keys.forEachIndexed { index, key ->
            val expected = if (key == reply) null else SocialDraft("draft $index")
            assertEquals(expected, storage().read(key), key.toString())
        }
    }

    @Test
    fun onlyMatchingTrimmedTextAndReplyCanBeClearedAfterSubmission() = runBlocking {
        val store = storage()
        store.save(message, draft)
        store.save(reply, SocialDraft("another editor"))
        val encoded = onlyFile().readText()
        assertFalse(store.clearSubmitted(message, draft.copy(replyId = null)))
        assertFalse(store.clearSubmitted(message, draft.copy(text = "edited")))
        assertEquals(encoded, onlyFile().readText())
        assertTrue(storage().clearSubmitted(message, draft.copy(text = draft.text.trim())))
        assertNull(store.read(message))
        assertFalse(store.clearSubmitted(message, draft))
        assertEquals(SocialDraft("another editor"), store.read(reply))
    }

    @Test
    fun corruptionOrAnotherOwnersCiphertextBlocksReadsWritesAndClearing() = runBlocking {
        val store = storage()
        store.save(message, draft)
        val file = onlyFile()
        val original = file.readText()
        store.save(message.copy(profileId = 99), draft)
        val other = folder.root.listFiles()!!.single { it != file }.readText()
        val invalid = listOf("", original.drop(8), other, cipher.encrypt("invalid snapshot"), cipher.encrypt("[]"))
        for (encoded in invalid) {
            file.writeText(encoded)
            assertFailsWith<IOException> { store.read(message) }
            assertFailsWith<IOException> { store.save(reply, SocialDraft("new reply")) }
            assertFailsWith<IOException> { store.clearSubmitted(message, draft) }
            assertEquals(encoded, file.readText())
        }
        file.writeText(original)
        assertEquals(draft, storage().read(message))
    }

    @Test
    fun unavailableKeysAndFailedEncryptionLeaveTheSavedDraftRecoverable() = runBlocking {
        storage().save(message, draft)
        val original = onlyFile().readText()
        val locked = SocialDraftStorage(folder.root, AuthTokenCipher { throw KeyStoreException() })
        assertFailsWith<IOException> { locked.read(message) }
        assertFailsWith<IOException> { locked.save(message, null) }
        val readOnly = SocialDraftStorage(folder.root, AuthTokenCipher { create ->
            if (create) throw KeyStoreException()
            secret
        })
        assertFailsWith<IOException> { readOnly.save(message, SocialDraft("replacement")) }
        assertEquals(original, onlyFile().readText())
        assertEquals(draft, storage().read(message))
    }

    @Test
    fun rejectsInvalidDestinationsAndOversizedOrMalformedTextWithoutTruncation() = runBlocking {
        val store = storage()
        store.save(message, draft)
        val invalid = listOf(
            message.copy(profileId = 0), message.copy(objectId = -1), message.copy(threadId = 1),
            message.copy(kind = SocialDraftKind.Discussion, target = CommentTarget.Anime.name),
            reply.copy(threadId = 0), reply.copy(recipientId = 0), reply.copy(target = "invalid"),
        )
        invalid.forEach { key -> assertFailsWith<IllegalArgumentException> { store.save(key, draft) } }
        assertFailsWith<IOException> { store.save(message, SocialDraft("x".repeat(65_537))) }
        assertFailsWith<IOException> { store.save(message, SocialDraft("broken\uD800")) }
        assertFailsWith<IOException> { store.save(message, draft.copy(replyId = 0)) }
        assertEquals(draft, store.read(message))
    }

    @Test
    fun fullStoreAllowsUpdatesAndRemovalButNeverEvictsAnUnsentDraft() = runBlocking {
        val store = storage()
        // Reopen a nearly full encrypted snapshot. Only the boundary insertion needs to rewrite it.
        val keys = (1L..128L).map { message.copy(objectId = it) }
        val records = keys.map { key ->
            buildJsonObject {
                put("key", AppJson.encodeToJsonElement(key))
                put("draft", AppJson.encodeToJsonElement(draft))
            }
        }
        val file = folder.root.resolve("${message.profileId}.drafts")
        file.writeText(cipher.encrypt(records.dropLast(1).encodeAppJson()))
        store.save(keys.last(), draft)
        val full = file.readText()
        assertEquals(records, Json.parseToJsonElement(cipher.decrypt(full)).jsonArray.toList())
        assertFailsWith<IOException> { store.save(reply, SocialDraft("overflow")) }
        assertEquals(full, file.readText())
        assertEquals(draft, store.read(keys.first()))
        assertEquals(draft, store.read(keys.last()))
        assertNull(store.read(reply))
        store.save(keys.first(), SocialDraft("edited"))
        store.save(keys.last(), null)
        store.save(reply, SocialDraft("a new reply"))
        assertEquals(SocialDraft("edited"), store.read(keys.first()))
        assertEquals(SocialDraft("a new reply"), store.read(reply))
    }

    @Test
    fun concurrentEditorsAcrossInstancesKeepEveryUpdateAndProtectNewerText() = runBlocking {
        val keys = (1L..24L).map { message.copy(objectId = it) }
        keys.map { key -> async { storage().save(key, draft) } }.awaitAll()
        keys.forEach { assertEquals(draft, storage().read(it)) }
        keys.flatMap { key ->
            listOf(
                async { storage().clearSubmitted(key, draft) },
                async { storage().save(key, SocialDraft("new text")) },
            )
        }.awaitAll()
        keys.forEach { assertEquals(SocialDraft("new text"), storage().read(it)) }
    }
}
