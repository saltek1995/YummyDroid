package me.yummydroid.app.ui

import java.io.IOException
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.data.SocialDraft
import me.yummydroid.app.data.SocialDraftKey
import me.yummydroid.app.data.SocialDraftKind
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopSocialDraftsTest {
    @get:Rule val folder = TemporaryFolder()

    private val chat = SocialDraftKey(17, SocialDraftKind.Message, 9)
    private val inline = chat.copy(kind = SocialDraftKind.AnimeComment)
    private val other = chat.copy(profileId = 21)

    private suspend fun SocialDrafts.open(key: SocialDraftKey): SocialDraftEditor {
        val editor = editor(key).also { attach(it) }
        flushAndAwait()
        assertTrue(editor.ready)
        assertFalse(editor.error)
        return editor
    }

    @Test
    fun windowClosePersistsProtectedDraftsAndOnlyTheSubmittedVersionDisappears() = runBlocking(Dispatchers.Swing) {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val first = desktopSocialDrafts(folder.root)
        val message = first.open(chat)
        val comment = first.open(inline)
        val secondViewer = first.open(other)
        message.change("  private answer  ", 42)
        comment.change("unfinished comment")
        secondViewer.change("different viewer")
        first.flushAndAwait()

        val files = folder.root.walk().filter { it.isFile }.toList()
        assertEquals(2, files.size)
        files.forEach { file ->
            val encrypted = Base64.decode(file.readText()).decodeToString()
            listOf("private answer", "unfinished comment", "different viewer", "replyId").forEach {
                assertFalse(it in encrypted)
            }
        }

        val reopened = desktopSocialDrafts(folder.root)
        val restored = reopened.open(chat)
        assertEquals(SocialDraft("  private answer  ", 42), restored.value)
        assertEquals("unfinished comment", reopened.open(inline).text)
        assertEquals("different viewer", reopened.open(other).text)
        restored.submitted("private answer", 41)
        assertEquals(42L, restored.replyId)
        restored.clearSubmitted()
        reopened.flushAndAwait()

        val afterSend = desktopSocialDrafts(folder.root)
        assertEquals(SocialDraft(""), afterSend.open(chat).value)
        assertEquals("unfinished comment", afterSend.open(inline).text)
        assertEquals("different viewer", afterSend.open(other).text)
    }

    @Test
    fun unavailableProtectionDoesNotLeavePlaintextOnDiskOrInTheInputBuffer() = runBlocking(Dispatchers.Swing) {
        lateinit var buffer: ByteArray
        val unavailable = object : DesktopAccountProtection by desktopPlatform.accountProtection {
            override fun protect(plaintext: ByteArray): ByteArray {
                buffer = plaintext
                throw IOException("Protection unavailable")
            }
        }
        val drafts = desktopSocialDrafts(folder.root, unavailable)
        val editor = drafts.open(chat)
        editor.change("private answer")
        drafts.flushAndAwait()
        assertTrue(editor.error)
        assertEquals("private answer", editor.text)
        assertTrue(buffer.isNotEmpty() && buffer.all { it == 0.toByte() })
        assertFalse(folder.root.walk().any { it.isFile })
    }
}
