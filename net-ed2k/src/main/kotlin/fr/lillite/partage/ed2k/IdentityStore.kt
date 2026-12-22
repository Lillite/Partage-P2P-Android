package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import java.io.File

/** Seals small secrets with a key that never leaves the phone (the app uses the Android Keystore). */
interface SecretSealer {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/**
 * NF-09: where our RSA key (eMule's cryptkey.dat, base64 PKCS#8) lives. With a [sealer], only
 * the sealed copy stays on disk; a plain cryptkey.dat left by an older version or an import is
 * sealed, then erased. Without one (tests, a phone without Keystore), the plain file is used.
 */
class IdentityStore(private val dataDir: File, private val sealer: SecretSealer?) {
    private val plain get() = File(dataDir, "cryptkey.dat")
    private val sealed get() = File(dataDir, "cryptkey.sealed")

    /** The cryptkey.dat bytes, or null when there is no key yet (or it cannot be opened). */
    fun read(): ByteArray? {
        val s = sealer
        if (s != null && sealed.isFile) {
            val opened = runCatching { s.open(sealed.readBytes()) }
                .onFailure { Journal.w(TAG, "Clé RSA scellée illisible (clé du Keystore perdue ?) : nouvelle identité sécurisée", it) }
                .getOrNull()
            if (opened != null) { erasePlain(); return opened }
            sealed.renameTo(File(dataDir, "cryptkey.sealed.illisible"))
        }
        val p = plain.takeIf { it.isFile && it.length() > 0 }?.readBytes() ?: return null
        if (s != null) write(p) // migrates to the sealed copy
        return p
    }

    /** Replaces the key (atomically); sealed when possible. */
    fun write(bytes: ByteArray) {
        dataDir.mkdirs()
        val s = sealer
        val data = if (s != null) runCatching { s.seal(bytes) }.onFailure { Journal.w(TAG, "Scellement de la clé RSA impossible : copie en clair", it) }.getOrNull() else null
        val target = if (data != null) sealed else plain
        val tmp = File(target.path + ".tmp")
        tmp.writeBytes(data ?: bytes)
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
        if (data != null) erasePlain()
    }

    /** Our key, created on first use. */
    fun loadOrCreate(): RsaKey {
        read()?.let { b -> runCatching { return RsaKey.fromCryptKeyDat(b) }.onFailure { Journal.w(TAG, "Clé RSA endommagée : nouvelle clé", it) } }
        val k = RsaKey.generate()
        write(RsaKey.toCryptKeyDat(k))
        return k
    }

    private fun erasePlain() {
        val f = plain
        if (!f.isFile) return
        runCatching { f.writeBytes(ByteArray(f.length().toInt())) } // overwrite before delete
        f.delete()
    }

    private companion object { val TAG: String get() = "eMule sécurité" }
}
