package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import org.dkf.jed2k.protocol.tag.Tag

/**
 * A note published on Kad for a file: the name its author gave it, a rating from
 * 1 (fake) to 5 (excellent), 0 when none, and a comment. [author] is the author's Kad ID.
 */
data class KadNote(val author: String, val fileName: String, val rating: Int, val comment: String) {
    companion object {
        /** eMule's rating names (CFileDetailDialog), index = rating. */
        val RATINGS: List<String> get() = listOf("sansNote", "faux", "mauvais", "correct", "bon", "excellent").map { Texts.get("ed2k.kadNote.$it") }

        /**
         * aMule 2.3.3 reads Kad string tags as Latin-1 and sends them back as UTF-8, so any
         * accented text stored on an aMule node comes back encoded twice ("TrÃ¨s"). Undone here
         * when the text, taken back as Latin-1 bytes, is valid UTF-8 (real text almost never is).
         */
        fun fixUtf8(s: String): String {
            if (s.none { it.code in 0x80..0xFF } || s.any { it.code > 0xFF }) return s
            val dec = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            return runCatching { dec.decode(java.nio.ByteBuffer.wrap(s.toByteArray(Charsets.ISO_8859_1))).toString() }.getOrDefault(s)
        }

        fun of(e: KadSearchEntry): KadNote? {
            var name = ""; var rating = 0; var comment = ""
            for (t in e.info) when (t.id) {
                Tag.TAG_FILENAME -> name = fixUtf8(t.asStringValue() ?: "")
                Tag.TAG_FILERATING -> rating = t.asIntValue().coerceIn(0, 5)
                Tag.TAG_DESCRIPTION -> comment = fixUtf8(t.asStringValue() ?: "").take(SharedFiles.MAX_COMMENT)
            }
            if (rating == 0 && comment.isBlank()) return null
            return KadNote(e.kid.toString(), name, rating, comment)
        }
    }
}
