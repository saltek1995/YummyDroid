package me.yummydroid.app.data

import java.net.Socket
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

class TvPairingIdentity(
    internal val certificate: X509Certificate,
    private val key: PrivateKey,
) {
    internal fun context(expectedTvPin: String?): SSLContext = SSLContext.getInstance("TLS").apply {
        init(arrayOf(SessionKeyManager(certificate, key)), arrayOf(SessionTrustManager(expectedTvPin)), null)
    }
}

// Expose only this session's key. Other application keystore entries are never offered to a peer.
private class SessionKeyManager(
    private val certificate: X509Certificate,
    private val key: PrivateKey,
) : X509KeyManager {
    private val alias = "pairing"

    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) =
        if (keyType == "EC") arrayOf(alias) else null

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = getClientAliases(keyType, issuers)

    override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) =
        alias.takeIf { types?.contains("EC") == true }

    override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) =
        alias.takeIf { type == "EC" }

    override fun getCertificateChain(requested: String?) = if (requested == alias) arrayOf(certificate) else null

    override fun getPrivateKey(requested: String?) = key.takeIf { requested == alias }
}

internal fun X509Certificate.pairingPin(): String =
    MessageDigest.getInstance("SHA-256").digest(encoded).toHexString()

// This manager is scoped to the one pairing socket. Self-signature alone doesn't identify the
// peer. The QR pins the TV's full certificate, and the server verifies the QR ticket.
private class SessionTrustManager(private val expectedTvPin: String?) : X509TrustManager {
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = validate(chain, null)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = validate(chain, expectedTvPin)

    private fun validate(chain: Array<out X509Certificate>?, pin: String?) {
        val certificate = chain?.singleOrNull() ?: throw CertificateException()
        val key = certificate.publicKey as? ECPublicKey ?: throw CertificateException()
        if (key.params.curve.field.fieldSize != 256 || certificate.issuerX500Principal != certificate.subjectX500Principal) {
            throw CertificateException()
        }
        certificate.checkValidity()
        if (pin != null && certificate.pairingPin() != pin) throw CertificateException()
        try {
            certificate.verify(key)
        } catch (_: GeneralSecurityException) {
            throw CertificateException()
        }
    }
}

internal fun SSLSocket.checkPairingPeerValidity() {
    val peer = session.peerCertificates.singleOrNull() as? X509Certificate ?: throw CertificateException()
    peer.checkValidity()
}

private fun SSLSocket.negotiatePairingTls(tv: Boolean, deadline: PairingDeadline) {
    useClientMode = !tv
    if (tv) needClientAuth = true
    enabledProtocols = supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
    soTimeout = minOf(10_000, deadline.remainingMillis())
    startHandshake()
}

internal fun SSLSocket.startPairingHandshake(
    tv: Boolean,
    identity: TvPairingIdentity,
    tvPin: String?,
    deadline: PairingDeadline,
): String {
    require(tv == (tvPin == null))
    negotiatePairingTls(tv, deadline)
    val local = session.localCertificates?.singleOrNull() as? X509Certificate ?: throw CertificateException()
    val peer = session.peerCertificates.singleOrNull() as? X509Certificate ?: throw CertificateException()
    if (local != identity.certificate || peer == local) throw CertificateException()
    val tvCertificate = if (tv) local else peer
    val phoneCertificate = if (tv) peer else local
    if (tvPin != null && tvCertificate.pairingPin() != tvPin) throw CertificateException()
    soTimeout = deadline.remainingMillis()
    // Both endpoints use the same certificate order. Never use the display code as a credential.
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(tvCertificate.encoded)
    val bytes = digest.digest(phoneCertificate.encoded)
    val value = java.nio.ByteBuffer.wrap(bytes).int.toLong() and 0xffff_ffffL
    return (value % 1_000_000L).toString().padStart(6, '0')
}
