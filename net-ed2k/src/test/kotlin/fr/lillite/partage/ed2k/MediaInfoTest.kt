package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaInfoTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun known(name: String, b: Int) = KnownFile("/x/$name", name, 10, 0, ByteArray(16) { b.toByte() }, emptyList(), null)

    @Test fun readsMediaFilesOnceAndKeepsThem() {
        val dir = tmp.newFolder()
        val store = MediaInfoStore(dir)
        var calls = 0
        val files = listOf(known("film.mkv", 1), known("notes.txt", 2), known("chanson.mp3", 3))
        val n = store.fill(files, { f -> calls++; if (f.name.endsWith(".mkv")) MediaInfo(lengthSec = 5400, bitrateKbps = 2000, title = "Film\tx") else null })
        assertEquals(1, n)
        assertEquals(2, calls) // the text file is not read
        store.fill(files, { calls++; null })
        assertEquals(2, calls) // nothing read twice
        val again = MediaInfoStore(dir)
        assertEquals(MediaInfo(5400, 2000, "", "", "", "Filmx"), again.get(files[0].md4Hex))
        assertNull(again.get(files[2].md4Hex))
    }
}
