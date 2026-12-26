package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.security.PrivateStore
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
                .onFailure { Journal.w(TAG, "Clé RSA scellée illisible pour l'instant", it) }
                .getOrNull()
            if (opened != null) { erasePlain(); return opened }
            // a passing error of the Keystore keeps the sealed copy: it is put aside only by [write]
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
        if (s != null && data != null) keepOldSealed(s)
        val tmp = File(target.path + ".tmp")
        tmp.writeBytes(data ?: bytes)
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
        if (data != null) erasePlain()
    }

    /** A sealed copy that does not open is put aside, never replaced. */
    private fun keepOldSealed(s: SecretSealer) {
        if (!sealed.isFile || runCatching { s.open(sealed.readBytes()) }.isSuccess) return
        check(PrivateStore.keepUnreadable(sealed)) { "Ancienne clé RSA illisible, gardée" }
    }

    /** Our key, created on first use. */
    fun loadOrCreate(): RsaKey {
        read()?.let { b -> runCatching { return RsaKey.fromCryptKeyDat(b) }.onFailure { Journal.w(TAG, "Clé RSA endommagée : nouvelle clé", it) } }
        val k = RsaKey.generate()
        // the time of a new key, the Keystore may answer again: the credits earned with the old one are worth a last try
        if (sealed.isFile) read()?.let { b -> runCatching { return RsaKey.fromCryptKeyDat(b) } }
        write(RsaKey.toCryptKeyDat(k))
        return k
    }

    private fun erasePlain() {
        val f = plain
        if (!f.isFile) return
        runCatching { f.writeBytes(ByteArray(f.length().toInt())) } // overwrite before delete
        f.delete()
    }

    private companion object { const val TAG = "eMule sécurité" }
}
