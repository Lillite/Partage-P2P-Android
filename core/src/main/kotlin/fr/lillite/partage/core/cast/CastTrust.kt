package fr.lillite.partage.core.cast

import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.X509TrustManager

/**
 * LG-13, LG-14: a Chromecast shows a TLS certificate it made itself (no authority signs it), as VLC
 * and every sender without Google's SDK see it. So the first one seen on the local network is
 * kept by its SHA-256 fingerprint ([pin]), and a later change is refused ([check]) until the
 * person accepts the new one ([Changed]): the same rule as an SSH host key. The connection is only ever made to an address of the local network.
 *
 * Ticket #287, on top of it: the device authentication of CASTV2 ([CastDeviceAuth]). A TV that proves
 * it is a Google Cast device for this very TLS certificate is kept by its device name ([device]), and
 * once kept needs no question when it renews its certificate (a first proof under another certificate
 * than the one kept is still said once, [Changed]): from then on, a TV under that name that does not prove it
 * again ([NotAuthentic]) or proves another name ([OtherDevice]) is refused. A device that answers with a
 * false proof is always refused, a receiver of another maker that answers with a chain outside Google's
 * roots included. A receiver that does not take part (no answer, or an AuthError) keeps
 * the fingerprint rule alone, as before.
 */
class CastTrust(
    val pin: String?,
    val device: String? = null,
    /** Google's Cast roots; others in tests only. */
    val roots: List<X509Certificate> = CastDeviceAuth.ROOTS,
) {
    /** The fingerprint of the last handshake, to keep as [pin] the first time. */
    @Volatile var seen: String? = null
        private set

    /** The device the last handshake proved, to keep as [device]; null when it did not take part. */
    @Volatile var authenticated: CastDeviceAuth.Device? = null
        private set

    /** What the device authentication of a connection gave. */
    sealed interface Proof {
        data class Valid(val device: CastDeviceAuth.Device) : Proof

        data class False(val why: String) : Proof

        /** No answer in time, or an AuthError: a receiver that does not take part. */
        data class None(val why: String) : Proof
    }

    fun context(): SSLContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(Keep()), java.security.SecureRandom()) }

    /**
     * After the handshake and the device authentication: a proven device is taken (renewed certificate
     * included), a false proof never; without proof, the certificate must be the one kept, when one is.
     */
    @Suppress("ThrowsCount") // a false proof, another device, a missing proof and a changed certificate are four answers
    fun check(session: SSLSession, proof: Proof = Proof.None("non demandée")) {
        val cert = session.peerCertificates.firstOrNull() as? X509Certificate ?: throw javax.net.ssl.SSLPeerUnverifiedException("pas de certificat")
        val f = fingerprint(cert)
        seen = f
        when (proof) {
            is Proof.False -> throw NotAuthentic(proof.why)

            is Proof.Valid -> {
                if (device != null && device != proof.device.name) throw OtherDevice(proof.device.name)
                authenticated = proof.device
                // the device already proven under this name: its daily new certificate is taken without a word;
                // a first proof under another certificate than the one kept is still said once (Changed)
                if (device != null) return
            }

            is Proof.None -> if (device != null) throw NotAuthentic(proof.why)
        }
        if (pin != null && !MessageDigest.isEqual(pin.toByteArray(), f.toByteArray())) throw Changed(f)
    }

    /**
     * The TV shows another certificate than the one kept. A Chromecast renews its own every day or
     * two, so this is said to the person, who keeps the new one or not ([fingerprint] is the new one).
     */
    class Changed(val fingerprint: String) : javax.net.ssl.SSLPeerUnverifiedException("le certificat de cette télé a changé")

    /** A false proof, or none from a TV that proved itself before: not the TV it claims to be. */
    class NotAuthentic(val why: String) : javax.net.ssl.SSLPeerUnverifiedException("cette télé ne prouve pas qu'elle est un appareil Google Cast : $why")

    /** A genuine Cast device, but not the one kept under this TV ([name] is the one that answered). */
    class OtherDevice(val name: String) : javax.net.ssl.SSLPeerUnverifiedException("un autre appareil Google Cast répond à la place de cette télé ($name)")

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
