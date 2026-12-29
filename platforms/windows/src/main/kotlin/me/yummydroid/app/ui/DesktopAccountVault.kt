package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class DesktopSavedLogin(val id: Long, val nickname: String, val token: String) {
    override fun toString() = "DesktopSavedLogin(<redacted>)"
}

internal data class DesktopVaultState(
    val entries: List<DesktopSavedLogin> = emptyList(),
    val activeId: Long? = null,
    val legacy: String? = null,
) {
    override fun toString() = "DesktopVaultState(entries=${entries.size})"
}

// All fields are required, even for an empty vault. Legacy credentials have no place in this format.
@Serializable
private class StoredAccounts(val version: Int, val entries: List<DesktopSavedLogin>, val activeId: Long?)

internal class DesktopAccountVault(
    private val shelf: DesktopShelf,
    root: File,
    private val protection: DesktopAccountProtection = desktopPlatform.accountProtection,
) {
    private val vault = File(root, protection.vaultFileName)
    private val legacyFile = File(root, protection.legacyFileName)

    fun read(): DesktopVaultState = shelf.update { readLocked() }

    // Validation with the service happens before acquiring the lock. The caller can compare the
    // snapshot it validated with the latest credentials here, or abort by throwing from transform.
    fun update(
        beforeCommit: () -> Unit = {},
        transform: (DesktopVaultState) -> DesktopVaultState,
    ): DesktopVaultState = shelf.update {
        val current = readLocked()
        val next = transform(current)
        if (next != current) {
            next.validate()
            require(current.legacy == null || next.entries.isEmpty() || next.entries.any { it.token == current.legacy })
            vault.writeProtected(
                protection, Json.encodeToString(StoredAccounts(VERSION, next.entries, next.activeId)), beforeCommit,
            )
            // Even an empty vault supersedes the legacy file if cleanup fails or the process exits here.
            legacyFile.delete()
        } else beforeCommit()
        next
    }

    internal fun saveLegacy(value: String?) = shelf.update {
        if (value.isNullOrBlank()) {
            Files.deleteIfExists(legacyFile.toPath())
        } else {
            check(Files.notExists(vault.toPath()) && Files.notExists(legacyFile.toPath()))
            legacyFile.writeProtected(protection, value)
        }
        Unit
    }

    private fun readLocked(): DesktopVaultState = try {
        when {
            !Files.notExists(vault.toPath()) -> {
                val stored = Json.decodeFromString<StoredAccounts>(vault.readProtected(protection))
                require(stored.version == VERSION)
                DesktopVaultState(stored.entries, stored.activeId).apply { validate() }
            }
            !Files.notExists(legacyFile.toPath()) -> {
                val token = legacyFile.readProtected(protection)
                require(token.isValidToken())
                DesktopVaultState(legacy = token)
            }
            else -> DesktopVaultState()
        }
    } catch (_: Exception) {
        // JSON errors can contain fragments of the decrypted input.
        throw IOException("Не удалось прочитать сохранённые аккаунты.")
    }

    private fun DesktopVaultState.validate() {
        require(legacy == null)
        val ids = HashSet<Long>()
        val tokens = HashSet<String>()
        for (entry in entries) {
            require(entry.id > 0 && ids.add(entry.id) && entry.nickname.isNotBlank())
            require(entry.token.isValidToken() && tokens.add(entry.token))
        }
        require(activeId == null || activeId in ids)
    }

    // The API sends these credentials in a Bearer authorization header.
    private fun String.isValidToken() = isNotEmpty() && all { it in '!'..'~' }

    private companion object {
        const val VERSION = 1
    }
}

internal fun File.readProtected(protection: DesktopAccountProtection): String {
    val encrypted = readBytes()
    val plaintext = try {
        protection.unprotect(encrypted)
    } finally {
        encrypted.fill(0)
    }
    return try {
        plaintext.decodeToString(throwOnInvalidSequence = true)
    } finally {
        plaintext.fill(0)
    }
}

// Only ciphertext reaches the temporary file.
internal fun File.writeProtected(
    protection: DesktopAccountProtection,
    value: String,
    beforeCommit: () -> Unit = {},
) {
    val plaintext = value.encodeToByteArray(throwOnInvalidSequence = true)
    val encrypted = try {
        protection.protect(plaintext)
    } finally {
        plaintext.fill(0)
    }
    try {
        val temporary = File.createTempFile(".${name}.", ".tmp", parentFile)
        try {
            temporary.writeBytes(encrypted)
            beforeCommit()
            replaceDesktopFile(temporary.toPath(), toPath())
        } finally {
            temporary.delete()
        }
    } finally {
        encrypted.fill(0)
    }
}
