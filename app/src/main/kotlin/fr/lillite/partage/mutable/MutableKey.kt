package fr.lillite.partage.mutable

import android.content.Context
import fr.lillite.partage.KeystoreSealer
import fr.lillite.partage.core.files.writeBytesAtomically
import java.io.File
import java.security.SecureRandom

/**
 * LF-11: the ed25519 key this phone publishes its mutable torrents with (BEP 46). Only its 32-byte
 * seed is kept, sealed by the Android keystore in « mutable-cle.bin » (saved by the backups like
 * the other sealed files). Made the first time a torrent is published; the same key for every
 * link, told apart by their salt, so that the followers recognise the publisher.
 */
object MutableKey {
    private const val SEED_SIZE = 32
    const val FILE = "mutable-cle.bin"
    const val ALIAS = "partage-mutable"
    private val sealer by lazy { KeystoreSealer(ALIAS) }
    private val lock = Any()

    private fun file(context: Context) = File(context.filesDir, FILE)

    /**
     * The seed; made and sealed when there is none yet only when [create] (a first publication:
     * reading the links or putting them again never makes a key behind the user's back). Null when
     * there is none, or when the keystore refuses to open it.
     */
    fun seed(context: Context, create: Boolean = false): ByteArray? = synchronized(lock) {
        val f = file(context)
        if (f.isFile) return runCatching { sealer.open(f.readBytes()) }.getOrNull()?.takeIf { it.size == SEED_SIZE }
        if (!create) return null
        val seed = ByteArray(SEED_SIZE).also { SecureRandom().nextBytes(it) }
        f.writeBytesAtomically(sealer.seal(seed))
        seed
    }

    /** True when a sealed key exists that this phone can no longer open (keystore reset): the page offers a new one. */
    fun unreadable(context: Context): Boolean = synchronized(lock) {
        val f = file(context)
        f.isFile && runCatching { sealer.open(f.readBytes()) }.getOrNull()?.size != SEED_SIZE
    }

    /** Throws the key away: the links published with it can no longer be updated. */
    fun forget(context: Context) = synchronized(lock) { file(context).delete() }
}
