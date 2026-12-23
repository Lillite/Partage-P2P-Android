package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.i18n.Texts
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One file of an eMule collection. */
data class CollectionFile(val name: String, val size: Long, val md4: String, val aich: String? = null, val comment: String = "", val rating: Int = 0) {
    fun link(): String = Links.ed2kLink(name, size, md4, aich, emptyList(), emptyList())
}

/** An eMule collection (.emulecollection, ED-63): a named list of files to download together. */
data class Ed2kCollection(val name: String, val author: String, val files: List<CollectionFile>) {
    /** The text form eMule reads too: one ed2k link per line. */
    fun toText(): String = files.joinToString("\r\n", postfix = "\r\n") { it.link() }

    companion object {
        private const val FT_FILENAME = 0x01
        private const val FT_FILESIZE = 0x02
        private const val FT_FILESIZE_HI = 0x3A
        private const val FT_AICH_HASH = 0x27
        private const val FT_FILEHASH = 0x28
        private const val FT_COLLECTIONAUTHOR = 0x31
        private const val FT_FILECOMMENT = 0xF6
        private const val FT_FILERATING = 0xF7
        private const val MAX_FILES = 10_000

        /**
         * Reads both forms: eMule's binary collection (version 1, or 2 with large files) and the
         * text one (ed2k links, one per line). [fallbackName] names a text collection.
         */
        fun parse(bytes: ByteArray, fallbackName: String = "Collection"): Ed2kCollection {
            if (bytes.size >= 4) {
                val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val version = b.int
                if (version == 1 || version == 2) {
                    runCatching { return binary(b, fallbackName) }
                }
            }
            val files = String(bytes, Charsets.UTF_8).lineSequence().mapNotNull { line ->
                (Links.parse(line.trim()) as? ParsedLink.Ed2kFile)?.let { CollectionFile(it.name, it.size, it.hash.hex, it.aichRoot) }
            }.distinctBy { it.md4 }.take(MAX_FILES).toList()
            require(files.isNotEmpty()) { Texts.get("ed2k.collection.aucunFichierCette") }
            return Ed2kCollection(fallbackName, "", files)
        }

        private fun binary(b: ByteBuffer, fallbackName: String): Ed2kCollection {
            var name = fallbackName
            var author = ""
            repeat(b.int.coerceIn(0, 100)) {
                val t = readTag(b)
                when (t.id) {
                    FT_FILENAME -> (t.value as? String)?.let { name = it }
                    FT_COLLECTIONAUTHOR -> (t.value as? String)?.let { author = it }
                }
            }
            val count = b.int
            require(count in 0..MAX_FILES) { "Collection illisible" }
            val files = ArrayList<CollectionFile>(count)
            repeat(count) {
                var fName = ""; var size = 0L; var hi = 0L; var md4: String? = null; var aich: String? = null; var comment = ""; var rating = 0
                repeat(b.int.coerceIn(0, 100)) {
                    val t = readTag(b)
                    when (t.id) {
                        FT_FILENAME -> fName = t.value as? String ?: fName
                        FT_FILESIZE -> size = (t.value as? Number)?.toLong() ?: size
                        FT_FILESIZE_HI -> hi = (t.value as? Number)?.toLong() ?: 0
                        FT_FILEHASH -> md4 = (t.value as? ByteArray)?.joinToString("") { "%02x".format(it) }
                        FT_AICH_HASH -> aich = (t.value as? String)?.uppercase()?.takeIf { Regex("[A-Z2-7]{32}").matches(it) }
                        FT_FILECOMMENT -> comment = t.value as? String ?: ""
                        FT_FILERATING -> rating = ((t.value as? Number)?.toInt() ?: 0).coerceIn(0, 5)
                    }
                }
                if (hi > 0 && size <= 0xFFFFFFFFL) size = size or (hi shl 32)
                val h = md4
                if (h != null && size > 0 && fName.isNotBlank()) files += CollectionFile(Links.safeName(fName), size, h, aich, comment, rating)
            }
            require(files.isNotEmpty()) { Texts.get("ed2k.collection.aucunFichierCette2") }
            return Ed2kCollection(name, author, files)
        }

        private class Tag(val id: Int, val value: Any?)

        /** eMule's CTag as written in files: short (id in one byte) or named form. */
        private fun readTag(b: ByteBuffer): Tag {
            var type = b.get().toInt() and 0xFF
            val id: Int
            if (type and 0x80 != 0) {
                type = type and 0x7F
                id = b.get().toInt() and 0xFF
            } else {
                val len = b.short.toInt() and 0xFFFF
                id = if (len == 1) b.get().toInt() and 0xFF else { b.position(b.position() + len); -1 }
            }
            val value: Any? = when (type) {
                0x01 -> ByteArray(16).also { b.get(it) }
                0x02 -> str(b, b.short.toInt() and 0xFFFF)
                0x03 -> b.int.toLong() and 0xFFFFFFFFL
                0x04 -> b.float
                0x05 -> b.get()
                0x07 -> { val n = b.int; require(n in 0..b.remaining()); b.position(b.position() + n); null }
                0x08 -> b.short.toInt() and 0xFFFF
                0x09 -> b.get().toInt() and 0xFF
                0x0A -> { val n = b.get().toInt() and 0xFF; b.position(b.position() + n); null }
                0x0B -> b.long
                in 0x11..0x20 -> str(b, type - 0x10)
                else -> error(Texts.get("ed2k.collection.typeTagInconnu", type))
            }
            return Tag(id, value)
        }

        private fun str(b: ByteBuffer, n: Int): String {
            require(n <= b.remaining())
            val a = ByteArray(n).also { b.get(it) }
            return String(a, Charsets.UTF_8)
        }
    }
}
