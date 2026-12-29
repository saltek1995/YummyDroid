package me.yummydroid.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import me.yummydroid.app.data.CaptchaRequiredException

typealias CaptchaRetry = (Throwable, suspend () -> Unit) -> Boolean

enum class LoginVerification { NotRequested, AwaitingAnswer, WebsiteRequired }

/** A host can show a verification challenge only when it can return an answer to this request. */
fun Throwable.loginVerification(
    request: CaptchaRetry?,
    isCurrent: () -> Boolean,
    repeatLogin: () -> Unit,
): LoginVerification {
    if (this !is CaptchaRequiredException || !isCurrent()) return LoginVerification.NotRequested
    if (request == null) return LoginVerification.WebsiteRequired
    val accepted = request(this) { if (isCurrent()) repeatLogin() }
    return if (accepted) LoginVerification.AwaitingAnswer else LoginVerification.NotRequested
}

/** One foreground action may wait for the user. Background failures cannot replace it. */
class ClientVerification<Owner : Any>(
    private val scope: CoroutineScope,
    private val submit: (CaptchaRequiredException, String) -> Unit,
    private val clear: () -> Unit,
    private val present: (CaptchaRequiredException, Long) -> Unit,
) {
    private class Pending<Owner>(
        val challenge: CaptchaRequiredException,
        val owner: Owner?,
        val resume: suspend () -> Unit,
    )

    private var sequence = 0L
    private var pending: Pending<Owner>? = null
    val owner get() = pending?.owner

    /** A screen-scoped write completes here, or returns without sending if its draft has changed. */
    fun requestFromScreen(failure: Throwable, resume: suspend () -> Unit): Boolean = request(failure) {
        val current = sequence
        try {
            resume()
        } finally {
            if (sequence == current) clear()
        }
    }

    fun request(failure: Throwable, owner: Owner? = null, resume: suspend () -> Unit): Boolean {
        if (failure !is CaptchaRequiredException || pending != null) return false
        clear()
        pending = Pending(failure, owner, resume)
        present(failure, ++sequence)
        return true
    }

    fun answer(response: String) {
        val action = pending ?: return
        if (response.isBlank()) return
        pending = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            submit(action.challenge, response)
            action.resume()
        }
    }

    fun cancel() {
        pending = null
        clear()
    }
}
