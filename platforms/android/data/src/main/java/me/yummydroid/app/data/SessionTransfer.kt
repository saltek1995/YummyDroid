package me.yummydroid.app.data

import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The implementation must store one app-scoped, device-only entry and never enable cloud backup. */
interface SessionTransferStore {
    suspend fun isProtected(): Boolean
    suspend fun write(bytes: ByteArray): Int
    suspend fun read(): ByteArray?
    suspend fun delete(): Boolean
}

class SessionTransferException(val reason: Reason) : IOException() {
    enum class Reason {
        Unavailable, ScreenLockRequired, ServicesMissing, ServicesDisabled, ServicesOutdated, Timeout,
        Missing, Expired, Changed,
    }
}

/** A manually created snapshot, independent of the locally remembered account list. */
class SessionTransfer(private val store: SessionTransferStore, private val state: SharedPreferences) {
    suspend fun save(repository: YummyAnimeRepository, profileId: Long) = serialized {
        requireProtection()
        val storage = checkNotNull(repository.authStorage)
        val session = storage.readSession() ?: fail(SessionTransferException.Reason.Changed)
        if (profileId <= 0L || session.profile.id != profileId) fail(SessionTransferException.Reason.Changed)
        val token = session.token.encodeToByteArray()
        require(token.size in 1..MAX_TOKEN_SIZE && session.token.all { it.code in 33..126 })
        val bytes = ByteBuffer.allocate(Long.SIZE_BYTES + token.size).putLong(profileId).put(token).array()
        val operation = currentCoroutineContext()
        operation.ensureActive()
        // A Google Play services write can outlive a dismissed dialog. Finish or discard it before
        // allowing a competing removal, and reject unfinished writes after process death.
        withContext(NonCancellable) {
            check(markPendingDeletion())
            try {
                check(storage.withSession(session) { operation.ensureActive() })
                check(service { store.write(bytes) } == bytes.size)
                if (!storage.withSession(session) { operation.ensureActive() }) fail(SessionTransferException.Reason.Changed)
                recordOwner(profileId)
            } catch (failure: Exception) {
                discard()
                throw failure
            }
        }
    }

    /** Only the account number crosses into UI state. Confirm it before contacting the profile API. */
    suspend fun findProfileId(): Long = serialized { readEntry().profileId }

    suspend fun restore(
        repository: YummyAnimeRepository,
        expectedProfileId: Long,
        onCommitted: ((UserProfile) -> Unit)? = null,
    ): UserProfile = deliverSessionCommit(onCommitted) { recordCommit ->
        serialized {
            val storage = checkNotNull(repository.authStorage)
            if (!storage.withSession(null) {}) fail(SessionTransferException.Reason.Changed)
            if (!repository.isNetworkAvailable()) throw SignInOfflineException()
            val entry = readEntry()
            if (entry.profileId != expectedProfileId) fail(SessionTransferException.Reason.Changed)
            val profile = try {
                repository.api.accountProfile(entry.token, expectedProfileId)
            } catch (failure: IOException) {
                if (failure.isSessionRejected()) rejectEntry()
                throw failure
            }
            val operation = currentCoroutineContext()
            operation.ensureActive()
            synchronized(repository.contentContextLock) {
                val saved = storage.withSession(null) {
                    storage.saveSession(entry.token, profile) { operation.ensureActive() }
                    recordCommit(profile)
                }
                if (!saved) fail(SessionTransferException.Reason.Changed)
                repository.invalidateAccountContent()
            }
            profile
        }
    }

    /** Deletion is allowed even after the screen lock has been disabled. */
    suspend fun clear(): Boolean = serialized { deleteEntry() }

    internal suspend fun forgetRejected(rejected: RejectedSession) = serialized {
        if (state.getLong(OWNER, 0L) != rejected.profileId) return@serialized
        val current = try {
            readEntry()
        } catch (_: SessionTransferException) {
            // A protected or missing entry is never accepted without a new server check.
            return@serialized
        }
        if (rejected.matches(current.profileId, current.token)) discard()
    }

    /** Never block local sign-out on a missing or temporarily unavailable Google service. */
    suspend fun invalidate(profileId: Long, unlessActiveIn: YummyAnimeRepository? = null) = serialized {
        // A fresh login and save can finish while rejection cleanup is waiting for this mutex.
        if (profileId <= 0L || unlessActiveIn?.cachedProfile()?.id == profileId) return@serialized
        val owner = state.getLong(OWNER, 0L)
        when {
            owner == profileId || state.getBoolean(PENDING_DELETE, false) -> discard()
            // After a reinstall or transfer the entry can exist without local metadata. A sign-out
            // before the first explicit lookup must not allow that account to be restored later.
            owner == 0L -> state.edit { putBoolean(rejected(profileId), true) }
            else -> Unit
        }
    }

    private suspend fun readEntry(): TransferEntry {
        requireProtection()
        if (state.getBoolean(PENDING_DELETE, false)) {
            discard()
            fail(SessionTransferException.Reason.Missing)
        }
        val bytes = service { store.read() } ?: fail(SessionTransferException.Reason.Missing)
        if (bytes.size !in (Long.SIZE_BYTES + 1)..(Long.SIZE_BYTES + MAX_TOKEN_SIZE)) rejectEntry()
        val id = ByteBuffer.wrap(bytes).long
        if (id <= 0L || state.getBoolean(rejected(id), false)) rejectEntry()
        if ((Long.SIZE_BYTES until bytes.size).any { bytes[it].toInt() !in 33..126 }) rejectEntry()
        recordOwner(id)
        return TransferEntry(id, bytes.decodeToString(Long.SIZE_BYTES))
    }

    private fun recordOwner(id: Long) {
        check(state.commitChanges {
            clear()
            putLong(OWNER, id)
        })
    }

    private fun markPendingDeletion(): Boolean = state.commitChanges { putBoolean(PENDING_DELETE, true) }

    private suspend fun rejectEntry(): Nothing {
        discard()
        fail(SessionTransferException.Reason.Expired)
    }

    private suspend fun deleteEntry(): Boolean {
        // Mark before calling Play services, but still try to delete the credential if the disk write failed.
        val marked = markPendingDeletion()
        val deleted = try {
            service { store.delete() }
        } catch (failure: SessionTransferException) {
            // Retry an unwritten marker so the next lookup cannot restore an undeleted credential.
            if (!marked && !markPendingDeletion()) {
                failure.addSuppressed(IOException("Could not persist pending session deletion"))
            }
            throw failure
        }
        state.edit { clear() }
        return deleted
    }

    private suspend fun discard() {
        try {
            deleteEntry()
        } catch (_: IOException) {
            // Pending deletion is retried at the next explicit access.
        }
    }

    private suspend fun requireProtection() {
        if (!service { store.isProtected() }) fail(SessionTransferException.Reason.ScreenLockRequired)
    }

    private suspend fun <T> service(call: suspend () -> T): T = try {
        call()
    } catch (failure: SessionTransferException) {
        throw failure
    } catch (cancelled: CancellationException) {
        currentCoroutineContext().ensureActive()
        if (cancelled is TimeoutCancellationException) fail(SessionTransferException.Reason.Timeout)
        fail(SessionTransferException.Reason.Unavailable)
    } catch (_: Exception) {
        fail(SessionTransferException.Reason.Unavailable)
    }

    private suspend fun <T> serialized(action: suspend () -> T): T =
        withContext(Dispatchers.IO) { lock.withLock { action() } }

    private fun fail(reason: SessionTransferException.Reason): Nothing = throw SessionTransferException(reason)

    private class TransferEntry(val profileId: Long, val token: String)

    private companion object {
        // UI, logout and failed startup validation use different instances of this class.
        val lock = Mutex()
        const val OWNER = "owner"
        const val PENDING_DELETE = "pending_delete"
        const val MAX_TOKEN_SIZE = 1024 - Long.SIZE_BYTES
        fun rejected(id: Long) = "rejected_$id"
    }
}
