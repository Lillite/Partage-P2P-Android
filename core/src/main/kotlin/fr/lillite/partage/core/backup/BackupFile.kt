package fr.lillite.partage.core.backup

import fr.lillite.partage.core.i18n.Texts
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A [BackupArchive] written and read piece by piece (PN-15): its size never has to fit in memory. The format is the same. */
object BackupFile {
    fun write(content: BackupContent, password: CharArray, out: OutputStream, rounds: Int = BackupArchive.ROUNDS) {
        val random = SecureRandom()
        val salt = ByteArray(BackupArchive.SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(GcmStream.IV_BYTES).also(random::nextBytes)
        val header = BackupArchive.MAGIC + salt + BackupArchive.int(rounds) + iv
        out.write(header)
        GcmStream(BackupArchive.key(password, salt, rounds), iv, header).encrypt(out) { zip(content, it) }
        out.flush()
    }

    private fun zip(content: BackupContent, out: OutputStream) {
        val z = ZipOutputStream(out)
        content.names.forEach { n ->
            z.putNextEntry(ZipEntry(n))
            content.open(n)!!.use { it.copyTo(z) }
            z.closeEntry()
        }
        z.finish()
    }

    /** Checks the backup kept in [file] whole, then reads it; the parts [big] accepts go to files made by [spool]. */
    fun read(file: File, password: CharArray, big: (String) -> Boolean, spool: () -> File): BackupContent {
        if (file.length() <= BackupArchive.HEADER_BYTES) throw BackupArchive.NotABackup()
        val header = ByteArray(BackupArchive.HEADER_BYTES - GcmStream.TAG_BYTES)
        file.inputStream().use { DataInputStream(it).readFully(header) }
        val gcm = opener(header, password)
        fun body(): InputStream = file.inputStream().buffered().also { DataInputStream(it).readFully(ByteArray(header.size)) }
        if (!body().use(gcm::verify)) throw BackupArchive.WrongPassword()
        return body().use { BackupArchive.unzip(gcm.decrypt(it), big, spool) }
    }

    /**
     * PN-27: reads a backup just written from its first byte to its last, and tells what it holds. What is not
     * exactly a backup made with [password] fails: a byte changed or missing included.
     */
    fun inspect(input: InputStream, password: CharArray): BackupListing {
        var size = 0L
        val counted = object : java.io.FilterInputStream(input) {
            override fun read(): Int = super.read().also { if (it >= 0) size++ }

            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) size += it }
        }
        val header = ByteArray(BackupArchive.HEADER_BYTES - GcmStream.TAG_BYTES)
        try {
            DataInputStream(counted).readFully(header)
            val plain = opener(header, password).decrypt(counted)
            val (names, at) = BackupArchive.names(plain)
            // the tag is checked at the very end: nothing read before counts without it
            val rest = ByteArray(1 shl 16)
            while (plain.read(rest) >= 0) Unit
            return BackupListing.of(names, at, size)
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // whatever a changed byte makes of it
            throw java.io.IOException(Texts.get("backup.unreadable"), e)
        }
    }

    private fun opener(header: ByteArray, password: CharArray): GcmStream {
        val buf = ByteBuffer.wrap(header)
        val magic = ByteArray(BackupArchive.MAGIC.size).also { buf.get(it) }
        val salt = ByteArray(BackupArchive.SALT_BYTES).also { buf.get(it) }
        val rounds = buf.getInt()
        val iv = ByteArray(GcmStream.IV_BYTES).also { buf.get(it) }
        if (!magic.contentEquals(BackupArchive.MAGIC) || rounds !in 10_000..2_000_000) throw BackupArchive.NotABackup()
        return GcmStream(BackupArchive.key(password, salt, rounds), iv, header)
    }
}
