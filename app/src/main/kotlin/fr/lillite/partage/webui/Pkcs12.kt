package fr.lillite.partage.webui

import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** LE-3: a certificate imported by the user, as a PKCS#12 file (.p12, .pfx) and its password. */
object Pkcs12 {
    /** The first key of [p12] and its chain; throws with a message that says why it cannot be used. */
    fun read(p12: ByteArray, password: String): Pair<PrivateKey, List<X509Certificate>> {
        val ks = runCatching { KeyStore.getInstance("PKCS12").apply { load(p12.inputStream(), password.toCharArray()) } }
            .getOrElse { throw IllegalArgumentException("Fichier PKCS#12 illisible ou mot de passe faux", it) }
        val alias = requireNotNull(ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) }) { "Ce fichier ne contient aucune clé privée" }
        val key = requireNotNull(ks.getKey(alias, password.toCharArray()) as? PrivateKey) { "Clé privée illisible" }
        val chain = ks.getCertificateChain(alias)?.filterIsInstance<X509Certificate>().orEmpty()
        require(chain.isNotEmpty()) { "Ce fichier ne contient pas de certificat" }
        return key to chain
    }
}
