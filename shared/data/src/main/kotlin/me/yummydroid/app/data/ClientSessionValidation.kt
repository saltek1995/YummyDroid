package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class SessionIdentityChangedException : IOException("Account identity changed.")

// A forbidden resource (403) does not establish that the credential stopped working.
fun Throwable.isSessionRejected(): Boolean =
    this is ApiHttpException && statusCode == 401 || this is SessionIdentityChangedException

private fun Exception.sessionRejection(): SessionValidation.Rejected? =
    if (this is ApiHttpException && isSessionRejected()) SessionValidation.Rejected(this) else null

/** Only Invalid permits discarding the exact credential that was checked. */
sealed interface SessionValidation {
    class Valid(val profile: UserProfile) : SessionValidation
    sealed class Invalid(val failure: IOException) : SessionValidation
    class Rejected internal constructor(failure: ApiHttpException) : Invalid(failure)
    class IdentityMismatch internal constructor() : Invalid(SessionIdentityChangedException())
    class Uncertain(val failure: Exception) : SessionValidation
}

// An incomplete response cannot prove that the token belongs to somebody else.
fun UserProfile.validateSessionOwner(expectedProfileId: Long?): SessionValidation = when {
    id <= 0L || nickname.isBlank() -> SessionValidation.Uncertain(IOException("Incomplete account profile."))
    expectedProfileId != null && id != expectedProfileId -> SessionValidation.IdentityMismatch()
    else -> SessionValidation.Valid(this)
}

suspend fun YummyAnimeApi.validateSession(token: String, expectedProfileId: Long?): SessionValidation {
    val operation = currentCoroutineContext()
    operation.ensureActive()
    val result = try {
        if (token.isBlank()) throw IOException("Missing account token.")
        getProfile(token).validateSessionOwner(expectedProfileId)
    } catch (failure: Exception) {
        failure.throwIfCancellation()
        failure.sessionRejection() ?: SessionValidation.Uncertain(failure)
    }
    operation.ensureActive()
    return result
}

/** Proof of which login was checked. Retain the pre-refresh value only for copies
 * of this same login that were not rotated with the active store. */
class RejectedSession(
    val profileId: Long,
    private val checked: String,
    private val original: String = checked,
) {
    fun matches(owner: Long?, credential: String?): Boolean =
        owner == profileId && !credential.isNullOrBlank() && (credential == checked || credential == original)
}

/** A recheck never rotates the credential, updates counters or displaces a newer login. */
suspend fun YummyAnimeApi.recheckClientSession(
    token: String,
    owner: Long,
    connected: () -> Boolean = { true },
    reject: suspend (RejectedSession, SessionValidation.Invalid) -> Unit,
) {
    if (!connected()) return
    val result = validateSession(token, owner)
    if (result is SessionValidation.Invalid) reject(RejectedSession(owner, token), result)
}

/** A local viewer may survive an inconclusive startup check. The cache is never
 * evidence for activating a different account or for migrating an unowned token. */
class ClientSessionResolution internal constructor(
    val token: String,
    val validation: SessionValidation,
    cachedViewer: UserProfile?,
    private val expectedOwner: Long?,
    private val original: String,
) {
    val viewer: UserProfile? = when (validation) {
        is SessionValidation.Valid -> validation.profile
        is SessionValidation.Invalid -> null
        is SessionValidation.Uncertain -> cachedViewer
    }

    /** Apply exactly one result under the caller's storage lock. A stale credential
     * is checked by the adapter atomically with its write. Only a verified
     * rejection may delete it. A cached viewer is usable only during restore. */
    suspend fun <T> finish(
        reject: suspend (SessionValidation.Invalid, RejectedSession?) -> T,
        unavailable: suspend (Exception) -> T,
        accept: suspend (profile: UserProfile, verified: Boolean) -> T,
    ): T {
        currentCoroutineContext().ensureActive()
        return when (validation) {
            is SessionValidation.Invalid -> reject(validation, expectedOwner?.let { RejectedSession(it, token, original) })
            is SessionValidation.Valid -> accept(validation.profile, true)
            is SessionValidation.Uncertain -> if (viewer != null) accept(viewer, false) else unavailable(validation.failure)
        }
    }
}

// Only a previously active login can rotate in place. The storage adapter
// compares the original credential under its lock. Null means another login won.
suspend fun YummyAnimeApi.resolveClientSession(
    token: String,
    expectedOwner: Long?,
    activeViewer: UserProfile? = null,
    connected: () -> Boolean = { true },
    commitRotation: (suspend (String, String) -> Boolean)? = null,
): ClientSessionResolution? {
    currentCoroutineContext().ensureActive()
    val cached = activeViewer?.takeIf { it.canRestoreSession(expectedOwner, token) }
    fun offline(credential: String) = ClientSessionResolution(
        credential, SessionValidation.Uncertain(IOException("Network unavailable.")), cached, expectedOwner, token,
    )
    if (!connected()) return offline(token)
    val credential = if (commitRotation != null && token.isNotBlank()) {
        val renewed = try {
            refreshToken(token)
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            failure.throwIfCancellation()
            val rejection = failure.sessionRejection()
            if (rejection != null) return ClientSessionResolution(token, rejection, null, expectedOwner, token)
            token
        }
        currentCoroutineContext().ensureActive()
        if (!commitRotation(token, renewed)) return null
        // A successful rotation remains valid even when we lose the connection before the profile request.
        if (!connected()) return offline(renewed)
        renewed
    } else token
    return ClientSessionResolution(credential, validateSession(credential, expectedOwner), cached, expectedOwner, token)
}

private fun UserProfile.canRestoreSession(expectedOwner: Long?, token: String): Boolean =
    id == expectedOwner && id > 0 && nickname.isNotBlank() && token.isNotBlank()
