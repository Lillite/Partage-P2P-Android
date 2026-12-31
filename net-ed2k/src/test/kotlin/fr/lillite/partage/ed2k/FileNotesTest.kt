package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Notes given to a file still downloading: kept, saved, and handed to the shared file. */
class FileNotesTest {
    private val hash = "0123456789abcdef0123456789abcdef"

    @Test fun note_of_a_part_file_is_kept_and_saved() {
        val dir = Files.createTempDirectory("notes").toFile()
        try {
            val a = SharedFiles(dir, { emptyList() })
            assertNull(a.noteFor(hash))
            a.setNote(hash.uppercase(), 4, "très bonne qualité\tsans pub")
            assertEquals(4 to "très bonne qualité\tsans pub", a.noteFor(hash))
            // a new start reads it back (tabs and line breaks flattened in the file)
            val b = SharedFiles(dir, { emptyList() })
            assertEquals(4 to "très bonne qualité sans pub", b.noteFor(hash))
            // rating 0 and no comment: the note is gone
            b.setNote(hash, 0, "")
            assertNull(b.noteFor(hash))
            assertNull(SharedFiles(dir, { emptyList() }).noteFor(hash))
        } finally { dir.deleteTree() }
    }

    @Test fun long_comments_are_cut_like_emule() {
        val dir = Files.createTempDirectory("notes").toFile()
        try {
            val a = SharedFiles(dir, { emptyList() })
            a.setNote(hash, 9, "x".repeat(500))
            assertEquals(5 to "x".repeat(SharedFiles.MAX_COMMENT), a.noteFor(hash))
        } finally { dir.deleteTree() }
    }
}
