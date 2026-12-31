package fr.lillite.partage.core.security

import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.i18n.Texts
import java.io.File

/**
 * Private data kept on the phone (CF-80): conversations, friends, search history, wishes…
 * Each store reads and writes through here. With a [Sealer] set (the Android Keystore's key, in
 * the app), a file is written sealed: unreadable when copied off the phone. Files written before
 * (plain) are still read, and sealed at their next save: no migration step, nothing lost.
 *
 * A sealed file starts with [MAGIC]. A sealed file that cannot be opened is never deleted: the
 * Keystore may only be busy (phone just started), so it stays in its place and opens at the next
 * start. It is renamed aside (« .illisible ») only when the store has something new to write there.
 */
object PrivateStore {
    /** Seals and opens bytes; the app's is AES-256-GCM with a key that never leaves the Keystore. */
    interface Sealer {
        fun seal(plain: ByteArray): ByteArray
        fun open(sealed: ByteArray): ByteArray
    }

    private val MAGIC = "PPSEAL1\n".toByteArray(Charsets.US_ASCII)

    /** The key (null: no Keystore on this phone). Sealed files are always opened with it. */
    @Volatile var sealer: Sealer? = null

    /** The user's choice: new writes sealed (true, default) or plain; turning it off never loses a sealed file. */
    @Volatile var sealWrites: Boolean = true

    fun isSealed(f: File): Boolean = runCatching {
        // readNBytes is Android 13+ only: read the header by hand
        f.isFile && f.length() >= MAGIC.size && f.inputStream().use { s ->
            val b = ByteArray(MAGIC.size); var n = 0
            while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }
            n == b.size && b.contentEquals(MAGIC)
        }
    }.getOrDefault(false)

    /** The file's bytes, opened if sealed; null when absent or unreadable (the file is then kept as it is). */
    fun readBytes(f: File): ByteArray? {
        if (!f.isFile) return null
        val raw = f.readBytes()
        if (raw.size < MAGIC.size || !raw.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return raw
        val s = sealer
        val opened = s?.let { open(it, raw.copyOfRange(MAGIC.size, raw.size)) }
        if (opened == null) unreadable.add(f.absolutePath) else unreadable.remove(f.absolutePath)
        return opened
    }

    /** A passing Keystore error is given a moment before giving up. */
    private fun open(s: Sealer, sealed: ByteArray): ByteArray? {
        for (wait in if (keyLost) NO_WAIT else OPEN_WAITS_MS) {
            if (wait > 0) Thread.sleep(wait)
            runCatching { return s.open(sealed).also { keyLost = false } }
        }
        keyLost = true
        return null
    }

    /** The last file did not open, even after the waits: the next ones are tried once, the start of the app is not held. */
    @Volatile private var keyLost = false
    private val NO_WAIT = longArrayOf(0)
    private val OPEN_WAITS_MS = longArrayOf(0, 50, 200)

    /** Sealed files that did not open in this run: never written over, moved aside first. */
    private val unreadable = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun asideOf(f: File): File {
        var aside = File(f.parentFile, f.name + ".illisible-" + System.currentTimeMillis())
        var i = 1
        while (aside.exists()) aside = File(f.parentFile, f.name + ".illisible-" + System.currentTimeMillis() + "-" + i++)
        return aside
    }

    /**
     * Puts [f], which could not be opened, aside under a name of its own (« .illisible-<time> »): what is
     * written next never replaces it, and a second failure never overwrites the first.
     */
    fun keepUnreadable(f: File): Boolean {
        if (!f.isFile) return true
        val aside = asideOf(f)
        // dated of today: the user is told of it for a while (DamagedFiles)
        return f.renameTo(aside).also { if (it) aside.setLastModified(System.currentTimeMillis()) }
    }

    /** One lock per file: two writers never share the temporary file nor publish half a file. */
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    fun readText(f: File): String? = readBytes(f)?.toString(Charsets.UTF_8)

    fun readLines(f: File): List<String> = readText(f)?.lines()?.filter { it.isNotEmpty() } ?: emptyList()

    /**
     * A copy of [f] beside it, before a store that could read only a part of it (or nothing) writes
     * over it. Nothing when the file is absent or not opened: it is then moved aside at the next write.
     */
    fun keepCopy(f: File) {
        if (!f.isFile || f.absolutePath in unreadable) return
        runCatching {
            val plain = readBytes(f) ?: return
            // the same damage read again at each start is copied once
            val copies = f.parentFile?.listFiles { c -> c.name.startsWith(f.name + ".illisible-") }.orEmpty()
            if (copies.any { c -> readBytes(c)?.contentEquals(plain) == true }) return
            asideOf(f).writeBytesAtomically(sealed(plain))
        }
    }

    /** [plain] as it is written on disk. */
    fun sealed(plain: ByteArray): ByteArray = sealer?.takeIf { sealWrites }?.let { MAGIC + it.seal(plain) } ?: plain

    /** Written aside, flushed to the disk, then swapped: neither a kill nor a power cut leaves half a file. */
    fun writeBytes(f: File, plain: ByteArray) {
        val bytes = sealed(plain)
        synchronized(locks.getOrPut(f.absolutePath) { Any() }) {
            if (f.absolutePath in unreadable) {
                if (!keepUnreadable(f)) error(Texts.get("store.unreadable", f.name))
                unreadable.remove(f.absolutePath)
            }
            f.writeBytesAtomically(bytes)
        }
    }

    fun writeText(f: File, text: String) = writeBytes(f, text.toByteArray(Charsets.UTF_8))
}
