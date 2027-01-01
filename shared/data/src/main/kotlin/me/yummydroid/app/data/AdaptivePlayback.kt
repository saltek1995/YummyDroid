package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException

class UnsupportedAllohaBootstrap : IOException("Alloha bootstrap version is unsupported")

/** A change in the player page is recoverable. Transport and provider errors are not parser misses. */
class PlayerLayoutChanged(message: String) : IOException(message)

/** Only discovery is generic. An interactive frame requires its own control and progress protocol. */
suspend fun PlaybackRoute.resolveAdaptively(
    browserAvailable: Boolean,
    primary: suspend () -> ResolvedVideoStream,
    discover: suspend () -> ResolvedVideoStream,
): ResolvedVideoStream {
    val failure = try {
        return primary()
    } catch (failure: Exception) {
        failure.throwIfResolutionStopped()
        if (!browserAvailable || !allowsDiscoveryAfter(failure)) throw failure
        failure
    }

    currentCoroutineContext()[HttpRequestPolicy]?.beforeRequest()
    return discoverAfterFailure(failure, discover)
}

private fun PlaybackRoute.allowsDiscoveryAfter(failure: Exception): Boolean = when (this) {
    PlaybackRoute.Alloha -> failure is UnsupportedAllohaBootstrap
    PlaybackRoute.Cvh, PlaybackRoute.Kodik, PlaybackRoute.Aksor, PlaybackRoute.Sibnet, PlaybackRoute.Page ->
        failure is PlayerLayoutChanged || failure is SerializationException
    else -> false
}

private suspend fun PlaybackRoute.discoverAfterFailure(
    failure: Exception,
    discover: suspend () -> ResolvedVideoStream,
): ResolvedVideoStream {
    return try {
        // Alloha and CVH retain the existing provider timeout and session handoff.
        if (this == PlaybackRoute.Alloha || this == PlaybackRoute.Cvh) discover()
        else withTimeoutOrNull(5_000L) { discover() } ?: throw failure
    } catch (runtimeFailure: Exception) {
        runtimeFailure.throwIfResolutionStopped()
        if (this == PlaybackRoute.Alloha) throw runtimeFailure
        if (failure !== runtimeFailure) failure.addSuppressed(runtimeFailure)
        throw failure
    }
}

private val dynamicMarkup = Regex("""(?i)<(?:script|iframe|video|source)\b""")
internal fun String.noPlayerStream(message: String): IOException =
    if (dynamicMarkup.containsMatchIn(this)) PlayerLayoutChanged(message) else IOException(message)
