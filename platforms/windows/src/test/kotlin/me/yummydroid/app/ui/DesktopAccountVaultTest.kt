package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopAccountVaultTest {
    @get:Rule val folder = TemporaryFolder()

    private val shelf get() = DesktopShelf(folder.root)
    private val vault get() = shelf.accounts

    @Test
    fun savedAccountsAreEncryptedAndSurviveRestartWithoutSecretsInToString() {
        windowsOnly()
        val first = login(7, "Synthetic One", "vault-token-one")
        val second = login(9, "Synthetic Two", "vault-token-two")
        val saved = DesktopVaultState(entries = listOf(first, second), activeId = second.id)

        assertEquals(saved, vault.update { saved })
        val encrypted = vaultFile().readBytes().decodeToString()
        for (secret in listOf(first.nickname, first.token, second.nickname, second.token)) {
            assertFalse(encrypted.contains(secret))
            assertFalse(vault.read().toString().contains(secret))
        }
        assertEquals(saved, DesktopShelf(folder.root).accounts.read())
    }

    @Test
    fun updateReadsTheLatestStateInsteadOfApplyingAStaleSnapshot() {
        windowsOnly()
        val first = login(1, "First", "latest-token-one")
        val second = login(2, "Second", "latest-token-two")
        val stale = vault.read()

        vault.update { it.copy(entries = listOf(first), activeId = first.id) }
        vault.update { latest ->
            assertEquals(stale, DesktopVaultState())
            latest.copy(entries = latest.entries + second, activeId = second.id)
        }

        assertEquals(listOf(first, second), vault.read().entries)
        assertEquals(second.id, vault.read().activeId)
    }

    @Test
    fun legacyTokenIsOnlyConsumedByExplicitUpdateAndCannotResurrect() {
        windowsOnly()
        val legacy = "legacy-vault-token"
        shelf.saveToken(legacy)
        val oldLegacyFile = File(folder.root, "session.dpapi")
        val oldLegacyBytes = oldLegacyFile.readBytes()

        assertEquals(legacy, vault.read().legacy)
        val migrated = login(3, "Legacy account", legacy)
        assertEquals(
            DesktopVaultState(entries = listOf(migrated), activeId = migrated.id),
            vault.update { it.copy(entries = listOf(migrated), activeId = migrated.id, legacy = null) },
        )
        assertFalse(oldLegacyFile.exists())

        oldLegacyFile.writeBytes(oldLegacyBytes)
        assertEquals(DesktopVaultState(), vault.update { DesktopVaultState() })
        assertEquals(DesktopVaultState(), DesktopShelf(folder.root).accounts.read())
    }

    @Test
    fun corruptVaultRefusesToOverwriteEncryptedData() {
        windowsOnly()
        vault.update { DesktopVaultState(entries = listOf(login(1, "Safe", "safe-token")), activeId = 1) }
        val file = vaultFile()
        val corrupted = byteArrayOf(1, 2, 3, 4)
        file.writeBytes(corrupted)

        assertFailsWithIo { vault.read() }
        assertFailsWithIo { vault.update { DesktopVaultState() } }
        assertTrue(file.readBytes().contentEquals(corrupted))
    }

    @Test
    fun failedTransformLeavesPersistedStateUntouched() {
        windowsOnly()
        val saved = DesktopVaultState(entries = listOf(login(1, "Safe", "safe-token")), activeId = 1)
        vault.update { saved }
        val file = vaultFile()
        val before = file.readBytes()

        val failure = runCatching { vault.update { error("test transform failure") } }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(file.readBytes().contentEquals(before))
        assertEquals(saved, vault.read())
    }

    @Test
    fun invalidEntriesAndActiveAccountAreRejectedWithoutChangingState() {
        windowsOnly()
        val saved = DesktopVaultState(entries = listOf(login(1, "Safe", "safe-token")), activeId = 1)
        vault.update { saved }
        val invalidStates = listOf(
            saved.copy(entries = listOf(login(0, "Bad", "bad-token")), activeId = null),
            saved.copy(entries = listOf(login(1, "One", "one-token"), login(1, "Two", "two-token")), activeId = 1),
            saved.copy(entries = listOf(login(2, "", "name-token")), activeId = 2),
            saved.copy(entries = listOf(login(3, "Token", "")), activeId = 3),
            saved.copy(entries = listOf(login(4, "First", "same-token"), login(5, "Second", "same-token")), activeId = 4),
            saved.copy(activeId = 99),
        )

        invalidStates.forEach { invalid ->
            assertTrue(runCatching { vault.update { invalid } }.exceptionOrNull() != null)
            assertEquals(saved, vault.read())
        }
    }

    private fun vaultFile() = File(folder.root, "accounts.dpapi").also { assertTrue(it.exists()) }

    private fun login(id: Long, nickname: String, token: String) = DesktopSavedLogin(id, nickname, token)

    private fun windowsOnly() = assumeTrue(System.getProperty("os.name").startsWith("Windows"))

    private fun assertFailsWithIo(action: () -> Unit) {
        assertTrue(runCatching(action).exceptionOrNull() is IOException)
    }
}
