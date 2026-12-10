package fr.lillite.partage.core.security

import java.io.File

/**
 * Private data kept on the phone (CF-80): conversations, friends, search history, wishes…
 * Each store reads and writes through here. With a [Sealer] set (the Android Keystore's key, in
 * the app), a file is written sealed: unreadable when copied off the phone. Files written before
 * (plain) are still read, and sealed at their next save: no migration step, nothing lost.
 *
 * A sealed file starts with [MAGIC]. A sealed file that cannot be opened (key gone) is never
 * deleted: it is renamed aside (« .illisible ») and the store starts empty, so that the user's
 * data is not overwritten in silence.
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

    /** The file's bytes, opened if sealed; null when absent or unreadable (then moved aside). */
    fun readBytes(f: File): ByteArray? {
        if (!f.isFile) return null
        val raw = f.readBytes()
        if (raw.size < MAGIC.size || !raw.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return raw
        val s = sealer
        val opened = s?.let { runCatching { it.open(raw.copyOfRange(MAGIC.size, raw.size)) }.getOrNull() }
        if (opened == null) {
            // Key gone (or setting turned off without a key): keep the file, never overwrite it.
            val aside = File(f.parentFile, f.name + ".illisible")
            if (!aside.exists()) f.renameTo(aside)
            return null
        }
        return opened
    }

    fun readText(f: File): String? = readBytes(f)?.toString(Charsets.UTF_8)

    fun readLines(f: File): List<String> = readText(f)?.lines()?.filter { it.isNotEmpty() } ?: emptyList()

    /** Writes through a temporary file then a rename: a cut never leaves half a file. */
    fun writeBytes(f: File, plain: ByteArray) {
        val s = sealer?.takeIf { sealWrites }
        val bytes = if (s == null) plain else MAGIC + s.seal(plain)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) error("Enregistrement impossible : ${f.name}") }
    }

    fun writeText(f: File, text: String) = writeBytes(f, text.toByteArray(Charsets.UTF_8))
}
