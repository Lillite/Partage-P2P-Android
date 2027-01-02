package fr.lillite.partage.core.backup

import fr.lillite.partage.core.i18n.Texts
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * The complete backup in one file (CF-63): named parts (settings, eMule, torrents, friends,
 * conversations, sites and their keys…) in a zip, encrypted with a password: PBKDF2-HMAC-SHA256
 * (310 000 rounds, 16-byte salt) gives an AES-256-GCM key; the header is authenticated too.
 *
 * File: « PPSAV1\n », salt (16), rounds (4, big-endian), IV (12), then the encrypted zip.
 */
object BackupArchive {
    internal val MAGIC = "PPSAV1\n".toByteArray(Charsets.US_ASCII)
    const val ROUNDS = 310_000

    /** Refuses archives bigger than this (a backup holds settings and lists, not downloads). */
    const val MAX_BYTES = 512L * 1024 * 1024
    const val EXTENSION = "ppsav"

    /** Magic, salt, rounds, nonce and tag: a file not longer than this holds nothing. */
    const val HEADER_BYTES = 7 + 16 + 4 + 12 + 16
    internal const val SALT_BYTES = 16

    class WrongPassword(cause: Throwable? = null) : Exception(Texts.get("backup.wrongPassword"), cause)
    class NotABackup : Exception(Texts.get("backup.notBackup"))

    fun zip(parts: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bo ->
        ZipOutputStream(bo).use { z -> parts.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    fun unzip(bytes: ByteArray): Map<String, ByteArray> = unzip(ByteArrayInputStream(bytes)).parts

    /** The parts of a zip; those [big] accepts go to files made by [spool] instead of the memory. */
    fun unzip(input: InputStream, big: (String) -> Boolean = { false }, spool: () -> File = { error("spool") }): BackupContent {
        val parts = LinkedHashMap<String, ByteArray>()
        val files = LinkedHashMap<String, File>()
        val z = ZipInputStream(input)
        var total = 0L
        var at = 0L

        // Names are keys, never paths: nothing in a backup can write outside its place.
        fun next() = generateSequence { z.nextEntry }.firstOrNull(::isPart)?.also { at = maxOf(at, it.time) }?.name
        try {
            while (true) {
                val name = next() ?: break
                if (big(name)) (files[name] ?: spool().also { files[name] = it }).outputStream().use { total = copy(z, it, total) }
                else parts[name] = ByteArrayOutputStream().also { total = copy(z, it, total) }.toByteArray()
            }
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            files.values.forEach { it.delete() }
            throw e
        }
        return BackupContent(parts, files, at = at)
    }

    private fun isPart(e: ZipEntry) = !e.isDirectory && !e.name.contains("..") && !e.name.startsWith("/")

    /** The names in a zip and the date of the newest, nothing kept of what it holds. */
    internal fun names(input: InputStream): Pair<List<String>, Long> {
        val z = ZipInputStream(input)
        val all = generateSequence { z.nextEntry }.map { it.name to it.time }.toList()
        return all.map { it.first } to (all.maxOfOrNull { it.second } ?: 0L)
    }

    /** Counted while reading: a small archive can never inflate past the limit. Returns the new total. */
    private fun copy(z: InputStream, out: OutputStream, before: Long): Long {
        var total = before
        val buf = ByteArray(65536)
        while (true) {
            val r = z.read(buf)
            if (r < 0) return total
            total += r
            require(total <= MAX_BYTES) { Texts.get("backup.tooBig") }
            out.write(buf, 0, r)
        }
    }

    fun encrypt(plain: ByteArray, password: CharArray, random: SecureRandom = SecureRandom(), rounds: Int = ROUNDS): ByteArray {
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val header = MAGIC + salt + int(rounds) + iv
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(password, salt, rounds), GCMParameterSpec(128, iv))
        c.updateAAD(header)
        return header + c.doFinal(plain)
    }

    fun decrypt(file: ByteArray, password: CharArray): ByteArray {
        if (!isBackup(file)) throw NotABackup()
        var o = MAGIC.size
        val salt = file.copyOfRange(o, o + 16); o += 16
        val rounds = ((file[o].toInt() and 0xFF) shl 24) or ((file[o + 1].toInt() and 0xFF) shl 16) or ((file[o + 2].toInt() and 0xFF) shl 8) or (file[o + 3].toInt() and 0xFF); o += 4
        if (rounds !in 10_000..2_000_000) throw NotABackup()
        val iv = file.copyOfRange(o, o + 12); o += 12
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(password, salt, rounds), GCMParameterSpec(128, iv))
        c.updateAAD(file.copyOfRange(0, o))
        return try { c.doFinal(file, o, file.size - o) } catch (e: javax.crypto.AEADBadTagException) { throw WrongPassword(e) }
    }

    fun isBackup(file: ByteArray): Boolean =
        file.size > MAGIC.size + 16 + 4 + 12 + 16 && file.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)

    internal fun key(password: CharArray, salt: ByteArray, rounds: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, rounds, 256)
        try {
            return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally { spec.clearPassword() }
    }

    internal fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
}

/**
 * Scheduled backups (CF-64): file names that sort by date, and which old ones go once more than
 * [keep] are there. Only files of this form are ever touched in the chosen folder.
 */
object BackupRotation {
    private val NAME = Regex("""partage-p2p-(\d{8})-(\d{6})\.${BackupArchive.EXTENSION}""")

    fun name(at: java.time.LocalDateTime): String =
        "partage-p2p-" + at.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "." + BackupArchive.EXTENSION

    fun isOurs(name: String) = NAME.matches(name)

    /** The names to delete so that only the [keep] newest of ours stay (others are never listed). */
    fun toDelete(names: List<String>, keep: Int): List<String> =
        names.filter(::isOurs).sortedDescending().drop(keep.coerceAtLeast(1))

    /** Is a scheduled backup due? [everyDays]: 1 daily, 7 weekly; 0 off. */
    fun due(lastAt: Long, everyDays: Int, now: Long): Boolean =
        everyDays > 0 && (lastAt <= 0 || now - lastAt >= everyDays * 86_400_000L - 3_600_000L || now < lastAt)

    /** Local folder variant (tests, desktop version). */
    fun prune(dir: File, keep: Int): List<String> {
        val gone = toDelete(dir.list()?.toList() ?: emptyList(), keep)
        gone.forEach { File(dir, it).delete() }
        return gone
    }
}
