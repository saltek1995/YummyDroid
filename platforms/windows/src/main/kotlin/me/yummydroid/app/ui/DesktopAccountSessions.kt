package me.yummydroid.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.ClientAuthSession
import me.yummydroid.app.data.ClientSavedAccountPolicy
import me.yummydroid.app.data.RejectedSession
import me.yummydroid.app.data.SavedAccountConsent
import me.yummydroid.app.data.SessionValidation
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.R
import me.yummydroid.app.data.resolveClientSession
import me.yummydroid.app.data.recheckClientSession

internal data class DesktopAccountSummary(val id: Long, val nickname: String)
internal class DesktopAccountProblem(message: String) : Exception(message)

private fun DesktopVaultState.find(id: Long?) = entries.firstOrNull { it.id == id }
private fun DesktopVaultState.policy() = ClientSavedAccountPolicy { id -> find(id)?.token }

private fun DesktopVaultState.withoutRejected(rejected: RejectedSession) =
    policy().rejectedId(rejected)?.let { remove(it) } ?: this

private fun DesktopVaultState.withLogin(entry: DesktopSavedLogin) =
    copy(entries = listOf(entry) + entries.filterNot { it.id == entry.id })

private fun DesktopVaultState.remove(id: Long) =
    copy(entries = entries.filterNot { it.id == id }, activeId = activeId?.takeUnless { it == id })

private fun UserProfile.loginWith(token: String) = DesktopSavedLogin(id, nickname, token)

// Keep credentials out of UI models. Never hold a session or file lock while validating against the site.
internal class DesktopAccountSessions(private val state: DesktopState, private val vault: DesktopAccountVault) {
    private val changes = Mutex()
    private var saved by mutableStateOf(DesktopVaultState())
    private var storageError by mutableStateOf(false)
    val summaries get() = saved.entries.map { DesktopAccountSummary(it.id, it.nickname) }
    val hasLegacy get() = saved.legacy != null
    val notice get() = when {
        storageError -> text(R.string.session_storage_open_failed)
        hasLegacy -> text(R.string.session_legacy_notice)
        else -> null
    }
    val remembered get() = state.token?.let { saved.find(state.profile?.id)?.token == it } == true

    private fun text(resId: Int, vararg formatArgs: Any) =
        desktopText(state.preferences.uiLanguage, resId, *formatArgs)

    private fun checkRevision(expected: Long) {
        if (state.sessionRevision != expected) throw DesktopAccountProblem(text(R.string.session_account_changed))
    }

    private suspend fun readOrUpdate(action: (() -> DesktopVaultState)) {
        try {
            saved = withContext(Dispatchers.IO) { action() }
            storageError = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: DesktopAccountProblem) {
            throw problem
        } catch (_: Exception) {
            storageError = true
            throw DesktopAccountProblem(text(R.string.session_storage_open_failed))
        }
    }

    suspend fun refresh() = changes.withLock { readOrUpdate(vault::read) }

    // Cancellation before the locked comparison leaves both sessions untouched. Once the file
    // has been replaced, finish updating the in-memory snapshot on the UI dispatcher too.
    private suspend fun persist(transform: (DesktopVaultState) -> DesktopVaultState) {
        val caller = currentCoroutineContext()
        withContext(NonCancellable) {
            readOrUpdate {
                vault.update(beforeCommit = { caller.ensureActive() }) { latest ->
                    caller.ensureActive()
                    transform(latest)
                }
            }
        }
    }

    suspend fun start() {
        val revision = state.sessionRevision
        var failure: String? = null
        try {
            refresh()
            val active = saved.find(saved.activeId)
            if (saved.legacy != null || active != null) {
                validate(active, revision, rememberOutgoing = false, startup = true)
                return
            }
        } catch (problem: DesktopAccountProblem) {
            failure = notice ?: problem.message
        }
        changes.withLock {
            if (state.sessionRevision == revision) {
                state.adopt(null, null, restoring = true, startupFailed = failure != null)
                state.message = failure
            }
        }
    }

    suspend fun switch(id: Long, revision: Long, rememberOutgoing: Boolean) {
        val selected = saved.find(id) ?: throw DesktopAccountProblem(text(R.string.session_saved_changed))
        if (state.profile?.id == id) return
        validate(selected, revision, rememberOutgoing)
    }

    suspend fun restoreLegacy(revision: Long) = validate(null, revision, rememberOutgoing = false)

    suspend fun recheck(revision: Long) {
        if (revision != state.sessionRevision) return
        val owner = state.profile?.id ?: return
        val credential = state.token ?: return
        state.catalog.api.recheckClientSession(credential, owner, connected = { state.online }) { rejected, result ->
            changes.withLock {
                if (state.sessionRevision != revision || !rejected.matches(state.profile?.id, state.token)) return@withLock
                state.adopt(null, null) {
                    try {
                        // A temporary login may have a separate, still valid saved login for the same viewer.
                        persist { live -> live.withoutRejected(rejected) }
                    } catch (_: DesktopAccountProblem) {
                        // The vault reports its own error. Do not retain a known-invalid session in memory.
                        saved = saved.withoutRejected(rejected)
                    }
                }
                state.promptSignIn(if (result is SessionValidation.IdentityMismatch) text(R.string.session_wrong_viewer) else text(R.string.session_ended))
            }
        }
    }

    private suspend fun validate(
        entry: DesktopSavedLogin?, revision: Long, rememberOutgoing: Boolean, startup: Boolean = false,
    ) {
        checkRevision(revision)
        var credential = entry?.token ?: saved.legacy ?: throw DesktopAccountProblem(text(R.string.session_saved_changed))
        fun checkTarget(live: DesktopVaultState) {
            val same = if (entry == null) live.legacy == credential else live.find(entry.id)?.token == credential
            if (!same || (startup && live.activeId != entry?.id)) throw DesktopAccountProblem(text(R.string.session_saved_changed))
        }
        val cached = entry?.takeIf { startup }?.let { UserProfile(it.id, it.nickname, "") }
        // A legacy token has no known owner and cannot be replaced in the old file format.
        val rotate: (suspend (String, String) -> Boolean)? = if (cached == null) null else { _, next ->
            changes.withLock {
                checkRevision(revision)
                persist { live ->
                    checkTarget(live)
                    if (next == credential) live else live.withLogin(cached.loginWith(next))
                }
                credential = next
                true
            }
        }
        val restored = state.catalog.api.resolveClientSession(
            credential, entry?.id, cached, connected = { state.online }, commitRotation = rotate,
        ) ?: throw DesktopAccountProblem(text(R.string.session_saved_changed))
        currentCoroutineContext().ensureActive()
        changes.withLock {
            checkRevision(revision)
            restored.finish(
                reject = { result, rejected ->
                    persist { live ->
                        checkTarget(live)
                        if (entry == null) DesktopVaultState() else live.withoutRejected(checkNotNull(rejected))
                    }
                    throw DesktopAccountProblem(if (result is SessionValidation.IdentityMismatch) text(R.string.session_wrong_viewer) else text(R.string.session_saved_rejected))
                },
                unavailable = { throw DesktopAccountProblem(text(R.string.session_validation_retry)) },
            ) { user, verified ->
                val consent = SavedAccountConsent.explicit(rememberOutgoing)
                val plan = when {
                    !verified -> null // Inconclusive startup can retain the cached viewer without saving it.
                    entry == null -> saved.policy().login(
                        ClientAuthSession(restored.token, user), SavedAccountConsent.Remember, current(), consent,
                    )
                    else -> saved.policy().switch(entry.id, restored.token, user, current(), consent)
                        ?: throw DesktopAccountProblem(text(R.string.session_saved_changed))
                }
                state.adopt(user, restored.token, restoring = startup) {
                    persist { live ->
                        checkTarget(live)
                        if (plan == null) live else {
                            val migrated = if (entry == null) DesktopVaultState() else live
                            migrated.applyActivation(plan)
                        }
                    }
                }
            }
        }
    }

    private fun current(): ClientAuthSession? {
        val profile = state.profile ?: return null
        return ClientAuthSession(state.token ?: return null, profile)
    }

    private fun DesktopVaultState.applyActivation(plan: ClientSavedAccountPolicy.Activation): DesktopVaultState =
        plan.writes.fold(this) { base, login -> base.keep(login) }.copy(activeId = plan.activeSavedId)

    private fun DesktopVaultState.keep(login: ClientAuthSession?): DesktopVaultState {
        if (login == null) return this
        val id = login.profile.id
        if (find(id)?.token != saved.find(id)?.token) throw DesktopAccountProblem(text(R.string.session_saved_changed))
        return withLogin(login.profile.loginWith(login.token))
    }

    suspend fun login(user: UserProfile, token: String, remember: Boolean, revision: Long, rememberOutgoing: Boolean) =
        changes.withLock {
            checkRevision(revision)
            val plan = saved.policy().login(
                ClientAuthSession(token, user), SavedAccountConsent.explicit(remember),
                current(), SavedAccountConsent.explicit(rememberOutgoing),
            )
            state.adopt(user, token) {
                persist { live ->
                    if (live.legacy != null) throw DesktopAccountProblem(text(R.string.session_legacy_notice))
                    live.applyActivation(plan)
                }
            }
        }

    suspend fun remember(revision: Long) = changes.withLock {
        checkRevision(revision)
        val current = saved.policy().outgoingToSave(current(), SavedAccountConsent.Remember) ?: return@withLock
        persist { live ->
            if (live.legacy != null) throw DesktopAccountProblem(text(R.string.session_legacy_notice))
            live.keep(current).copy(activeId = current.profile.id)
        }
    }

    suspend fun forget(id: Long?, revision: Long) = changes.withLock {
        checkRevision(revision)
        val previous = if (id == null) saved.legacy else saved.find(id)?.token
        if (previous == null) throw DesktopAccountProblem(text(R.string.session_saved_changed))
        persist { live ->
            if (id == null && live.legacy == previous) DesktopVaultState()
            else if (id != null && live.find(id)?.token == previous) live.remove(id)
            else throw DesktopAccountProblem(text(R.string.session_saved_changed))
        }
    }

    suspend fun leave(revision: Long, rememberOutgoing: Boolean, logout: Boolean) = changes.withLock {
        checkRevision(revision)
        val outgoing = saved.policy().outgoingToSave(current(), SavedAccountConsent.explicit(rememberOutgoing))
        val owner = state.profile?.id ?: return@withLock
        val credential = state.token
        val savedCredential = saved.find(owner)?.token
        state.adopt(null, null) {
            persist { live ->
                if (logout) {
                    // A temporary session can have a different, older login saved for the same viewer.
                    val known = savedCredential != null && live.find(owner)?.token == savedCredential
                    if (known) live.remove(owner) else live
                } else {
                    val base = live.keep(outgoing)
                    if (base.activeId == owner && base.find(owner)?.token == credential) base.copy(activeId = null) else base
                }
            }
        }
    }

    suspend fun renamed(revision: Long, user: UserProfile) = changes.withLock {
        if (state.sessionRevision != revision || !remembered || user.id != state.profile?.id) return@withLock
        val credential = state.token ?: return@withLock
        persist { live ->
            if (live.find(user.id)?.token != credential) live
            else live.copy(entries = live.entries.map { if (it.id == user.id) it.copy(nickname = user.nickname) else it })
        }
    }

    // The password has already changed on the site. Never repeat the remote request on disk errors.
    suspend fun passwordChanged(revision: Long, replacement: String?) = withContext(NonCancellable) {
        changes.withLock {
            if (revision != state.sessionRevision) return@withLock false
            val user = state.profile ?: return@withLock false
            val old = state.token ?: return@withLock false
            val next = replacement?.takeIf { it.isNotBlank() }
            var failed = false
            try {
                persist { live ->
                    if (next == null) live.withoutRejected(RejectedSession(user.id, old))
                    else live.policy().replacement(ClientAuthSession(old, user), next)?.let {
                        live.withLogin(it.profile.loginWith(it.token))
                    } ?: live
                }
            } catch (_: DesktopAccountProblem) {
                failed = true
            }
            state.passwordApplied(next, failed)
            next != null && !failed
        }
    }
}
