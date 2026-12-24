package fr.lillite.partage.bittorrent.importer

import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.core.i18n.Texts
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

    class TooBig(message: String = Texts.get("bt.import.zipTooBig")) : IllegalArgumentException(message)

    companion object {
        const val MAX_ENTRIES = 50_000
        const val MAX_TOTAL = 64L * 1024 * 1024

        /** Only what a « BT_backup » holds is kept in memory; the rest is read past. */
        private fun wanted(name: String) = name.endsWith(".torrent") || name.endsWith(".fastresume") || name.substringAfterLast('/') == "queue"

        fun read(input: InputStream): ZipImportFolder {
            val raw = LinkedHashMap<String, ByteArray>()
            var total = 0L
            ZipInputStream(input).use { zip ->
                var e: ZipEntry? = zip.nextEntry
                while (e != null) {
                    val name = e.name.replace('\\', '/')
                    // never a path that climbs out, never an absolute one, never macOS's « __MACOSX » copies
                    val safe = !e.isDirectory && !name.startsWith("/") && name.split('/').none { it == ".." || it == "__MACOSX" }
                    if (safe && wanted(name)) {
                        if (raw.size >= MAX_ENTRIES) throw TooBig()
                        val bytes = entry(zip, MAX_TOTAL - total, name)
                        total += bytes.size
                        raw[name] = bytes
                    }
                    e = zip.nextEntry
                }
            }
            // the folder that holds the « .fastresume » files is the BT_backup, wherever it is in the archive
            val dirs = raw.keys.filter { it.endsWith(".fastresume") }.map { it.substringBeforeLast('/', "") }.distinct()
            if (dirs.size > 1) throw IllegalArgumentException(Texts.get("bt.import.zipManyFolders", dirs.joinToString(", ") { it.ifEmpty { "/" } }))
            val dir = dirs.singleOrNull().orEmpty()
            if (dir.isEmpty()) return ZipImportFolder(raw)
            return ZipImportFolder(raw.filterKeys { it.startsWith("$dir/") }.mapKeys { it.key.removePrefix("$dir/") })
        }

        /** One entry, refused past [room] bytes (a zip bomb stops there, not at the end). */
        private fun entry(zip: ZipInputStream, room: Long, name: String): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = zip.read(buf)
                if (n < 0) break
                if (out.size() + n > TorrentFiles.MAX_SIZE) throw TooBig(Texts.get("bt.import.zipEntryTooBig", name, TorrentFiles.MAX_SIZE / (1024 * 1024)))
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
