package me.yummydroid.app.data

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Proxy
import java.net.Socket
import javax.net.ssl.SSLSocket

suspend fun sendPairingSession(
    target: TvPairingTarget,
    identity: TvPairingIdentity,
    deadline: PairingDeadline,
    profileId: Long,
    bindSocket: (Socket) -> Unit,
    confirm: suspend (String) -> Boolean,
    readToken: suspend () -> String,
) {
    val raw = Socket(Proxy.NO_PROXY)
    raw.whilePairing {
        bindSocket(raw)
        raw.connect(target.endpoint, minOf(10_000, deadline.remainingMillis()))
        val factory = identity.context(target.pin).socketFactory
        val socket = factory.createSocket(raw, target.endpoint.hostString, target.endpoint.port, true) as SSLSocket
        socket.whilePairing {
            val code = socket.startPairingHandshake(tv = false, identity, target.pin, deadline)
            sendConfirmedSession(
                DataInputStream(socket.inputStream),
                DataOutputStream(socket.outputStream),
                profileId, target.ticket,
                confirm = { deadline.approve(code, confirm) },
                beforeSend = {
                    socket.checkPairingPeerValidity()
                    deadline.checkActive()
                },
                readToken = readToken,
            )
        }
    }
}
