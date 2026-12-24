package fr.lillite.partage.core.cast

import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.X509TrustManager

/**
 * LG-13, LG-14: a Chromecast shows a certificate it made itself (no authority signs it), as VLC
 * and every sender without Google's SDK see it. So the first one seen on the local network is
 * kept by its SHA-256 fingerprint ([pin]), and a later change is refused ([check]) until the
 * person accepts the new one ([Changed]): the same rule as an SSH host key. The connection is only ever made to an address of the local network.
 */
class CastTrust(val pin: String?) {
    /** The fingerprint of the last handshake, to keep as [pin] the first time. */
    @Volatile var seen: String? = null
        private set

    fun context(): SSLContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(Keep()), java.security.SecureRandom()) }

    /** After the handshake: the certificate must be the one kept, when one is. */
    fun check(session: SSLSession) {
        val cert = session.peerCertificates.firstOrNull() as? X509Certificate ?: throw javax.net.ssl.SSLPeerUnverifiedException("pas de certificat")
        val f = fingerprint(cert)
        seen = f
        if (pin != null && !MessageDigest.isEqual(pin.toByteArray(), f.toByteArray())) throw Changed(f)
    }

    /**
     * The TV shows another certificate than the one kept. A Chromecast renews its own every day or
     * two, so this is said to the person, who keeps the new one or not ([fingerprint] is the new one).
     */
    class Changed(val fingerprint: String) : javax.net.ssl.SSLPeerUnverifiedException("le certificat de cette télé a changé")

    /** Takes the chain as it comes; [check] then holds it to the kept fingerprint. */
    private class Keep : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            throw java.security.cert.CertificateException("aucun client attendu")

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            // its dates are not held to: a Chromecast renews it on its own clock, often days off
            if (chain.isNullOrEmpty()) throw java.security.cert.CertificateException("pas de certificat")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        fun fingerprint(c: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString(":") { "%02X".format(it) }
    }
}
