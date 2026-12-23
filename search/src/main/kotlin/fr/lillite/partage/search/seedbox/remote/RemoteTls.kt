package fr.lillite.partage.search.seedbox.remote

import okhttp3.OkHttpClient
import okhttp3.internal.tls.OkHostnameVerifier
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * LE-44: a certificate the phone's trust store does not know (a self-signed one, as a NAS or another
 * phone running Partage P2P has) is refused at first, with its SHA-256 fingerprint; once the user has
 * trusted it, that one certificate, and no other, is accepted for this client. A changed certificate
 * is then refused with a clear message. A certificate the trust store knows is checked as usual
 * (a renewal changes it, so it is not pinned).
 */
object RemoteTls {
    /** The SHA-256 of a certificate, as « AB:CD:… » (the form browsers show). */
    fun fingerprint(c: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString(":") { "%02X".format(it) }

    /** [http] with [pin] trusted on top of the trust store; [http] itself when no pin is set. */
    fun pinned(http: OkHttpClient, pin: String): OkHttpClient {
        val system = systemTrust()
        val tm = PinTrust(system, pin.trim().uppercase())
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        return http.newBuilder()
            .sslSocketFactory(ctx.socketFactory, tm)
            .hostnameVerifier { host, session ->
                // a trusted self-signed certificate seldom names the address typed: the pin is the check
                val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
                (tm.pin.isNotEmpty() && leaf != null && fingerprint(leaf) == tm.pin) || OkHostnameVerifier.verify(host, session)
            }
            .build()
    }

    private fun systemTrust(): X509TrustManager {
        val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        f.init(null as KeyStore?)
        return f.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private class PinTrust(private val system: X509TrustManager, val pin: String) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            val leaf = chain.firstOrNull() ?: throw CertificateException("aucun certificat")
            val seen = fingerprint(leaf)
            if (pin.isNotEmpty() && seen == pin) return
            try {
                system.checkServerTrusted(chain, authType)
            } catch (e: CertificateException) {
                throw UntrustedCertificate(seen, changed = pin.isNotEmpty(), e)
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }
}

/**
 * LE-44: the server showed a certificate the phone does not trust; [fingerprint] is shown to the user,
 * who may trust it. [changed]: another certificate had been trusted for this client.
 */
class UntrustedCertificate(val fingerprint: String, val changed: Boolean, cause: Throwable? = null) :
    CertificateException(if (changed) "certificat changé" else "certificat inconnu", cause)

/** The [UntrustedCertificate] behind [e], when a refused TLS handshake is what failed. */
fun untrustedIn(e: Throwable?): UntrustedCertificate? {
    var t = e
    repeat(MAX_CAUSES) {
        if (t is UntrustedCertificate) return t
        t = t?.cause ?: return null
    }
    return null
}

private const val MAX_CAUSES = 8
