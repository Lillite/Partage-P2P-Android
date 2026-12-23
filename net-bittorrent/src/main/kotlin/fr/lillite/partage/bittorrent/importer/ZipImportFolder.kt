package fr.lillite.partage.bittorrent.importer

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * LF-5: a « BT_backup » folder inside a .zip (the app's own export, or one made on a computer). The
 * folder may be at the top of the archive or one level down (« BT_backup/… »). Read once, bounded:
 * at most [MAX_ENTRIES] files and [MAX_TOTAL] bytes, so a hostile archive cannot fill the memory.
 */
class ZipImportFolder private constructor(private val files: Map<String, ByteArray>) : ImportFolder {
    override fun list(dir: String): List<String> {
        val prefix = if (dir.isEmpty()) "" else dir.trimEnd('/') + "/"
        return files.keys.filter { it.startsWith(prefix) && '/' !in it.removePrefix(prefix) }.map { it.removePrefix(prefix) }.sorted()
    }

    override fun read(path: String, max: Int): ByteArray? = files[path]?.takeIf { it.size <= max }

    class TooBig : IllegalArgumentException("archive trop grande")

    companion object {
        const val MAX_ENTRIES = 50_000
        const val MAX_TOTAL = 256L * 1024 * 1024

        fun read(input: InputStream): ZipImportFolder {
            val raw = LinkedHashMap<String, ByteArray>()
            var total = 0L
            ZipInputStream(input).use { zip ->
                var e: ZipEntry? = zip.nextEntry
                while (e != null) {
                    val name = e.name.replace('\\', '/')
                    // never a path that climbs out, never an absolute one
                    val safe = !e.isDirectory && !name.startsWith("/") && name.split('/').none { it == ".." }
                    if (safe) {
                        if (raw.size >= MAX_ENTRIES) throw TooBig()
                        val bytes = entry(zip, MAX_TOTAL - total)
                        total += bytes.size
                        raw[name] = bytes
                    }
                    e = zip.nextEntry
                }
            }
            // « BT_backup/x.fastresume » and « x.fastresume » are read the same way
            val top = raw.keys.mapNotNull { it.substringBefore('/', "").takeIf { d -> d.isNotEmpty() } }.toSet()
            val strip = top.singleOrNull()?.takeIf { d -> raw.keys.all { it.startsWith("$d/") } }
            return ZipImportFolder(if (strip == null) raw else raw.mapKeys { it.key.removePrefix("$strip/") })
        }

        /** One entry, refused past [room] bytes (a zip bomb stops there, not at the end). */
        private fun entry(zip: ZipInputStream, room: Long): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = zip.read(buf)
                if (n < 0) break
                if (out.size() + n > room) throw TooBig()
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        /** LF-5: [entries] (file name to bytes) written as « BT_backup/<name> » in a .zip. */
        fun write(entries: Map<String, ByteArray>, out: java.io.OutputStream, folder: String = "BT_backup") {
            ZipOutputStream(out).use { zip ->
                entries.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry("$folder/$name"))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }
    }
}
