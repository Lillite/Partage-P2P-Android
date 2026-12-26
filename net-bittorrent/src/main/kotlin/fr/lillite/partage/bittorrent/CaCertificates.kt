package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import org.libtorrent4j.swig.libtorrent
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * DG-39: the certificate authorities of the phone, given to libtorrent (native patch 0017). libtorrent
 * looks for them in the files of a Linux PC, which Android does not have: every HTTPS and WSS tracker and
 * web seed was refused with « certificate verify failed ». The list is the one the system applies to the
 * rest of the app, so an authority the user removed from the phone is refused here too.
 */
internal object CaCertificates {
    /** Before each session starts; without them the session still works, HTTPS trackers aside. */
    fun install(authorities: () -> List<X509Certificate> = ::system) {
        runCatching {
            val all = authorities()
            libtorrent.set_ca_certificates_ex(pem(all))
            Journal.i("BitTorrent", "Trackers HTTPS : ${all.size} autorités de certification données à libtorrent")
        }.onFailure { Journal.w("BitTorrent", "Autorités de certification du téléphone illisibles : trackers HTTPS refusés", it) }
    }

    fun system(): List<X509Certificate> =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509TrustManager>().flatMap { it.acceptedIssuers.asList() }.distinct()

    fun pem(authorities: List<X509Certificate>): String {
        val lines = Base64.getMimeEncoder(PEM_LINE, "\n".toByteArray())
        return authorities.flatMap { listOf("-----BEGIN CERTIFICATE-----", lines.encodeToString(it.encoded), "-----END CERTIFICATE-----") }
            .joinToString("") { it + "\n" }
    }

    private const val PEM_LINE = 64
}
