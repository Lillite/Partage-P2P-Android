package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts
import java.io.File
import java.io.RandomAccessFile

/**
 * Download checker (eMule AI): a look at a finished file before the user opens it. The MD4
 * already proves the file is the one published; this says whether what was published is any
 * good: empty, truncated archive, a program disguised as a video, a DRM-locked media file.
 * Reads at most a few MiB, whatever the file size.
 */
object FileCheck {
    enum class Problem(private val labelKey: String) {
        EMPTY("ed2k.fileCheck.fichierVideContient"),
        SIZE("ed2k.fileCheck.tailleDifferenteCelle"),
        DISGUISED_PROGRAM("ed2k.fileCheck.programmeWindowsDeguise"),
        DISGUISED_SCRIPT("ed2k.fileCheck.scriptRaccourciDeguise"),
        DRM("ed2k.fileCheck.protegeDrmLira"),
        TRUNCATED_ARCHIVE("ed2k.fileCheck.archiveIncompleteAbimee"),
        WRONG_TYPE("ed2k.fileCheck.contenuCorrespondExtension"),
        ;

        val label: String get() = Texts.get(labelKey)
    }

    private val MEDIA = setOf("avi", "mkv", "mp4", "m4v", "mov", "wmv", "asf", "mpg", "mpeg", "vob", "ts", "flv", "webm", "ogm",
        "mp3", "m4a", "wma", "flac", "ogg", "opus", "wav", "aac", "ape")
    private val IMAGES = setOf("jpg", "jpeg", "png", "gif", "bmp", "webp")
    private val DOCS = setOf("pdf", "epub", "cbz", "cbr", "txt", "doc", "docx")
    private val ARCHIVES = setOf("zip", "rar", "7z", "iso")
    private val ASF_ENCRYPTION = guid("2211B3FB-BD23-11D2-B4B7-00A0C955FC6E")
    private val ASF_EXT_ENCRYPTION = guid("298AE614-2622-4C17-B935-DAE07EE9289C")
    private const val HEAD = 1 shl 20

    fun check(f: File, expectedSize: Long): List<Problem> {
        if (!f.isFile) return emptyList()
        val out = ArrayList<Problem>()
        val size = f.length()
        if (expectedSize > 0 && size != expectedSize) out += Problem.SIZE
        RandomAccessFile(f, "r").use { raf ->
            val head = ByteArray(minOf(size, HEAD.toLong()).toInt()).also { raf.readFully(it) }
            if (allZero(raf, head, size)) { out += Problem.EMPTY; return out }
            val ext = f.name.substringAfterLast('.', "").lowercase()
            val looksData = ext in MEDIA || ext in IMAGES || ext in DOCS || ext in ARCHIVES
            when {
                looksData && head.startsWith("MZ") && peOffsetOk(head) -> out += Problem.DISGUISED_PROGRAM
                looksData && (head.startsWith("#!") || head.startsWith("L\u0000\u0000\u0000\u0001\u0014\u0002\u0000")) -> out += Problem.DISGUISED_SCRIPT
            }
            if ((ext == "wmv" || ext == "wma" || ext == "asf") && (indexOf(head, ASF_ENCRYPTION) >= 0 || indexOf(head, ASF_EXT_ENCRYPTION) >= 0)) out += Problem.DRM
            if ((ext == "m4v" || ext == "m4a" || ext == "mp4" || ext == "m4p") && (indexOf(head, "drms".toByteArray()) >= 0 || indexOf(head, "sinf".toByteArray()) >= 0)) out += Problem.DRM
            if (ext == "zip" || ext == "cbz" || ext == "epub" || ext == "docx") {
                if (!head.startsWith("PK")) out += Problem.WRONG_TYPE
                else if (!hasZipEnd(raf, size)) out += Problem.TRUNCATED_ARCHIVE
            }
            if ((ext == "rar" || ext == "cbr") && !head.startsWith("Rar!")) out += Problem.WRONG_TYPE
            if (ext == "7z" && !head.startsWith("7z¼¯'\u001C")) out += Problem.WRONG_TYPE
            if (ext == "pdf" && indexOf(head.copyOf(minOf(head.size, 1024)), "%PDF".toByteArray()) < 0) out += Problem.WRONG_TYPE
            if (ext == "mkv" || ext == "webm") if (!head.startsWith("\u001AEß£")) out += Problem.WRONG_TYPE
            if (ext == "avi" && !(head.startsWith("RIFF") && head.size >= 12 && String(head, 8, 4, Charsets.ISO_8859_1) == "AVI ")) out += Problem.WRONG_TYPE
        }
        return out.distinct()
    }

    /** Whole file zero? Stops at the first byte that is not, so a normal file costs one read. */
    private fun allZero(raf: RandomAccessFile, head: ByteArray, size: Long): Boolean {
        if (head.any { it.toInt() != 0 }) return false
        if (size <= head.size) return true
        // sparse checks over the rest: a real file is not zero at 64 spread offsets
        val buf = ByteArray(4096)
        for (i in 1..64) {
            val pos = size / 65 * i
            raf.seek(pos)
            val n = raf.read(buf)
            if (n > 0 && (0 until n).any { buf[it].toInt() != 0 }) return false
        }
        return true
    }

    private fun peOffsetOk(h: ByteArray): Boolean {
        if (h.size < 0x40) return false
        val off = (h[0x3C].toInt() and 0xFF) or ((h[0x3D].toInt() and 0xFF) shl 8) or ((h[0x3E].toInt() and 0xFF) shl 16)
        return off in 0x40 until h.size - 4 && h[off] == 'P'.code.toByte() && h[off + 1] == 'E'.code.toByte() && h[off + 2].toInt() == 0 && h[off + 3].toInt() == 0
    }

    private fun hasZipEnd(raf: RandomAccessFile, size: Long): Boolean {
        val n = minOf(size, 65_557L).toInt()
        val tail = ByteArray(n)
        raf.seek(size - n)
        raf.readFully(tail)
        return indexOf(tail, byteArrayOf(0x50, 0x4B, 0x05, 0x06)) >= 0
    }

    private fun ByteArray.startsWith(s: String): Boolean {
        val b = s.toByteArray(Charsets.ISO_8859_1)
        return size >= b.size && b.indices.all { this[it] == b[it] }
    }

    private fun indexOf(h: ByteArray, n: ByteArray): Int {
        if (n.isEmpty() || h.size < n.size) return -1
        outer@ for (i in 0..h.size - n.size) {
            for (j in n.indices) if (h[i + j] != n[j]) continue@outer
            return i
        }
        return -1
    }

    /** A GUID as it is written in ASF files (first three groups little endian). */
    private fun guid(s: String): ByteArray {
        val p = s.split('-')
        fun hex(x: String) = x.chunked(2).map { it.toInt(16).toByte() }
        return (hex(p[0]).reversed() + hex(p[1]).reversed() + hex(p[2]).reversed() + hex(p[3]) + hex(p[4])).toByteArray()
    }
}
