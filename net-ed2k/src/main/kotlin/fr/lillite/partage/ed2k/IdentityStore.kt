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
        return if (s != null) keep(s, p) else p // migrates to the sealed copy
    }

    /** Replaces the key, as asked (an import); sealed when possible. */
    fun write(bytes: ByteArray) {
        val data = sealer?.let { seal(it, bytes) }
        if (data != null && sealed.isFile && opened(sealer) == null) putAside()
        store(data, bytes)
    }

    /**
     * Saves a key nobody chose (made for want of another, or from the plain copy) and returns the one to
     * use: the sealed key when it opens at last, now that sealing works. A new one never replaces it.
     */
    private fun keep(s: SecretSealer, bytes: ByteArray): ByteArray {
        val data = seal(s, bytes)
        if (data != null && sealed.isFile) {
            opened(s)?.let { old ->
                erasePlain()
                return old
            }
            putAside()
        }
        store(data, bytes)
        return bytes
    }

    private fun seal(s: SecretSealer, bytes: ByteArray): ByteArray? =
        runCatching { s.seal(bytes) }.onFailure { Journal.w(TAG, "Scellement de la clé RSA impossible : copie en clair", it) }.getOrNull()

    private fun opened(s: SecretSealer?): ByteArray? = runCatching { s?.open(sealed.readBytes()) }.getOrNull()

    private fun putAside() = check(PrivateStore.keepUnreadable(sealed)) { "Ancienne clé RSA illisible, gardée" }

    /** Atomically: [data] when it could be sealed, else [bytes] in clear. */
    private fun store(data: ByteArray?, bytes: ByteArray) {
        dataDir.mkdirs()
        val target = if (data != null) sealed else plain
        val tmp = File(target.path + ".tmp")
        tmp.writeBytes(data ?: bytes)
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
        if (data != null) erasePlain()
    }

    /** Our key, created on first use. */
    fun loadOrCreate(): RsaKey {
        val before = read()
        before?.let { b -> runCatching { return RsaKey.fromCryptKeyDat(b) }.onFailure { Journal.w(TAG, "Clé RSA endommagée : nouvelle clé", it) } }
        val k = RsaKey.generate()
        val made = RsaKey.toCryptKeyDat(k)
        val s = sealer
        if (before == null && s != null) {
            // the time of a new key, the Keystore may answer again: the credits earned with the old one stay
            runCatching { return RsaKey.fromCryptKeyDat(keep(s, made)) }
        }
        write(made)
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
