package me.yummydroid.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** Separate from the active session. Only an explicit remember action can add an account. */
class SavedAccounts internal constructor(
    private val prefs: SharedPreferences,
    private val auth: AuthStorage,
    private val cipher: AuthTokenCipher,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("yummydroid_saved_accounts", Context.MODE_PRIVATE),
        AuthStorage(context),
        AuthTokenCipher(),
    )

    fun profiles(): List<UserProfile> = synchronized(lock) {
        prefs.all.mapNotNull { (key, value) ->
            val id = key.removePrefix(PREFIX).toLongOrNull() ?: return@mapNotNull null
            if (id <= 0L || key != keyFor(id)) return@mapNotNull null
            val entry = (value as? String)?.decodeAppJsonOrNull<SavedAccountEntry>() ?: return@mapNotNull null
            if (entry.nickname.isBlank() || entry.encrypted.isBlank()) return@mapNotNull null
            UserProfile(id, entry.nickname, entry.avatarUrl)
        }.sortedWith(compareBy({ it.nickname.lowercase() }, { it.id }))
    }

    fun rememberCurrent(profileId: Long): Boolean = storeCurrent(profileId)

    fun isTemporaryLogin(): Boolean = auth.refreshConsent() == SavedAccountConsent.Temporary

    // The repository holds the active session lock. Prepare both encrypted records before the
    // last cancellation check, then write the saved login only if the active session committed.
    internal fun completeLogin(
        storage: AuthStorage,
        session: ClientAuthSession,
        remember: Boolean,
        beforeCommit: () -> Unit,
    ): Unit = synchronized(lock) {
        val plan = policy.login(session, SavedAccountConsent.explicit(remember))
        val encoded = plan.writes.singleOrNull()?.let { encode(it.token, it.profile) }
        storage.saveSession(
            plan.session.token, plan.session.profile, temporaryLogin = plan.activeSavedId == null, beforeCommit = beforeCommit,
        )
        if (encoded != null) prefs.edit { putString(keyFor(plan.session.profile.id), encoded) }
    }

    /** Call after a login or token rotation. A forgotten account must stay forgotten. */
    fun refreshCurrent(): Boolean = try {
        storeCurrent(null)
    } catch (_: AuthTokenStorageException) {
        // A temporary Keystore failure must not discard the earlier saved sign-in or end a live session.
        false
    }

    private fun storeCurrent(optInId: Long?): Boolean {
        val current = auth.readSession() ?: return false
        val id = current.profile.id
        if (optInId != null && id != optInId) return false
        var stored = false
        auth.withSession(current) {
            synchronized(lock) {
                val consent = if (optInId == null) auth.refreshConsent() else SavedAccountConsent.Remember
                val login = policy.login(current, consent).writes.singleOrNull() ?: return@synchronized
                val encoded = encode(login.token, login.profile)
                prefs.edit { putString(keyFor(id), encoded) }
                if (optInId != null) auth.markRemembered()
                stored = true
            }
        }
        return stored
    }

    fun forget(profileId: Long): Boolean = synchronized(lock) {
        val key = keyFor(profileId)
        if (!prefs.contains(key)) return@synchronized false
        prefs.edit { remove(key) }
        true
    }

    // Called with the active store locked. A saved login for the same viewer can be independent.
    internal fun replaceIfMatching(current: ClientAuthSession, replacement: String) = synchronized(lock) {
        policy.replacement(current, replacement)?.let { login ->
            val encoded = encode(login.token, login.profile)
            prefs.edit { putString(keyFor(login.profile.id), encoded) }
        }
    }

    /** A later sign-in may have saved a fresh credential since the rejected session was cleared. */
    internal fun forgetRejected(rejected: RejectedSession) {
        auth.withSession(null) {
            synchronized(lock) {
                val id = try {
                    policy.rejectedId(rejected)
                } catch (_: AuthTokenStorageException) {
                    // A locked vault cannot prove that the saved login is the rejected one.
                    return@synchronized
                }
                if (id != null) forget(id)
            }
        }
    }

    internal fun beginSwitch(profileId: Long, storage: AuthStorage = auth): SavedAccountSwitch? {
        if (profileId <= 0L) return null
        val current = storage.readSession()
        if (current?.profile?.id == profileId) return null
        var request: SavedAccountSwitch? = null
        storage.withSession(current) {
            synchronized(lock) {
                val entry = entry(profileId) ?: return@synchronized
                val token = entry.tokenFor(profileId) ?: return@synchronized
                request = SavedAccountSwitch(profileId, token, entry.encrypted, storage, current)
            }
        }
        return request
    }

    internal fun rejectSwitch(
        request: SavedAccountSwitch,
        rejected: RejectedSession = RejectedSession(request.profileId, request.token),
    ): Boolean = synchronized(lock) {
        val id = switchPolicy(request).rejectedId(rejected) ?: return@synchronized false
        id == request.profileId && forget(id)
    }

    internal fun completeSwitch(
        request: SavedAccountSwitch,
        profile: UserProfile,
        beforeCommit: () -> Unit = {},
        recordCommit: (UserProfile) -> Unit = {},
    ): Boolean {
        var switched = false
        // Always take the active session lock first. Never hold either lock during network calls.
        request.storage.withSession(request.current) {
            synchronized(lock) {
                val plan = switchPolicy(request).switch(
                    request.profileId, request.token, profile, request.current, request.storage.refreshConsent(),
                ) ?: return@synchronized
                val encoded = plan.writes.associate { keyFor(it.profile.id) to encode(it.token, it.profile) }
                request.storage.saveSession(plan.session.token, plan.session.profile, beforeCommit = beforeCommit)
                // Only mark the commit here. Publication must happen after all storage locks are released.
                recordCommit(plan.session.profile)
                prefs.edit { encoded.forEach { (key, value) -> putString(key, value) } }
                switched = true
            }
        }
        return switched
    }

    private val policy = ClientSavedAccountPolicy { id -> entry(id)?.tokenFor(id) }

    // The checked ciphertext identifies the selected record, even if a later
    // save reused the same token. A locked outgoing record cannot grant consent.
    private fun switchPolicy(request: SavedAccountSwitch) = ClientSavedAccountPolicy { id ->
        if (id == request.profileId) {
            request.token.takeIf { entry(id)?.encrypted == request.encrypted }
        } else try {
            entry(id)?.tokenFor(id)
        } catch (_: AuthTokenStorageException) {
            null
        }
    }

    private fun entry(id: Long): SavedAccountEntry? =
        (prefs.all[keyFor(id)] as? String)?.decodeAppJsonOrNull<SavedAccountEntry>()
            ?.takeIf { it.nickname.isNotBlank() && it.encrypted.isNotBlank() }

    private fun SavedAccountEntry.tokenFor(id: Long): String? {
        val credential = cipher.decrypt(encrypted)
        val prefix = credentialPrefix(id)
        if (!credential.startsWith(prefix)) return null
        return credential.removePrefix(prefix).takeIf(String::isNotBlank)
    }

    private fun encode(token: String, profile: UserProfile): String = SavedAccountEntry(
        nickname = profile.nickname,
        avatarUrl = profile.avatarUrl,
        encrypted = cipher.encrypt(credentialPrefix(profile.id) + token),
    ).encodeAppJson()

    private companion object {
        val lock = Any()
        const val PREFIX = "account_"
        fun keyFor(id: Long) = PREFIX + id
        // Bind the account ID to the credential inside the authenticated ciphertext.
        fun credentialPrefix(id: Long) = "saved-account-v1:$id\n"
    }
}

@Serializable
private data class SavedAccountEntry(val nickname: String, val avatarUrl: String, val encrypted: String)

// Keep credentials out of generated data-class string representations.
internal class SavedAccountSwitch(
    val profileId: Long,
    val token: String,
    val encrypted: String,
    val storage: AuthStorage,
    val current: ClientAuthSession?,
)

class SavedLoginExpired(cause: IOException) : IOException("Saved account requires sign-in.", cause)
class SignInOfflineException : IOException("Sign-in requires an internet connection.")

// Only clear a matching copy. Finish device I/O after releasing the session lock.
suspend fun <T> YummyAnimeRepository.withRejectedSessionCleanup(
    savedAccounts: SavedAccounts,
    transfer: SessionTransfer,
    request: suspend (reject: (RejectedSession) -> Unit) -> T,
): T {
    var rejected: RejectedSession? = null
    try {
        return request { checked ->
            rejected = checked
            savedAccounts.forgetRejected(checked)
        }
    } finally {
        rejected?.let { checked ->
            withContext(NonCancellable) {
                transfer.forgetRejected(checked)
            }
        }
    }
}

suspend fun YummyAnimeRepository.switchSavedAccount(
    vault: SavedAccounts,
    profileId: Long,
    onRejected: (RejectedSession) -> Unit = {},
    onCommitted: ((UserProfile) -> Unit)? = null,
): UserProfile = deliverSessionCommit(onCommitted) { recordCommit ->
    withContext(Dispatchers.IO) {
        if (!isNetworkAvailable()) throw SignInOfflineException()
        val storage = authStorage ?: throw IOException("Account storage is unavailable.")
        val request = vault.beginSwitch(profileId, storage) ?: throw IOException("Saved account is unavailable.")
        val selected = api.resolveClientSession(request.token, request.profileId, connected = isNetworkAvailable)
            ?: throw IOException("Saved account changed.")
        val operation = currentCoroutineContext()
        val profile = selected.finish(
            reject = { result, rejected ->
                val checked = checkNotNull(rejected)
                if (!vault.rejectSwitch(request, checked)) throw IOException("Saved account changed.")
                onRejected(checked)
                throw SavedLoginExpired(result.failure)
            },
            unavailable = { throw it },
        ) { user, _ -> user }
        synchronized(contentContextLock) {
            if (!vault.completeSwitch(request, profile, { operation.ensureActive() }, recordCommit)) {
                throw IOException("Account session changed. Please retry.")
            }
            invalidateAccountContent()
        }
        profile
    }
}
