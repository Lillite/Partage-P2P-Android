package fr.lillite.partage.ed2k

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RarityTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun entry(name: String, b: Int) = SharedEntry(
        KnownFile("/x/$name", name, 10, 0, ByteArray(16) { b.toByte() }, emptyList(), null),
        FileShareSource(File("/x/$name")),
    )

    @Test fun looksUpOneFileAtATimeAndRemembers() = runBlocking {
        val dir = tmp.newFolder()
        var t = 1_000_000L
        val asked = ArrayList<String>()
        val counts = mapOf(1 to 0, 2 to 40)
        val files = listOf(entry("a", 1), entry("b", 2))
        val r = Rarity(dir, { md4, _ -> asked += md4; if (md4 == files[0].known.md4Hex) counts[1] else counts[2] }, { t })
        assertTrue(r.tick(files))
        assertFalse(r.tick(files)) // 3 min between two lookups
        t += 180
        assertTrue(r.tick(files))
        t += 180
        assertFalse(r.tick(files)) // both known for a day
        assertEquals(2, asked.distinct().size)
        assertTrue(r.get(files[0].known.md4Hex)!!.rare)
        assertFalse(r.get(files[1].known.md4Hex)!!.rare)
        assertEquals(0, files[0].networkSources)
        r.save(files.take(1)) // b is no longer shared
        val again = Rarity(dir, { _, _ -> null }, { t })
        assertEquals(0, again.get(files[0].known.md4Hex)!!.sources)
        assertNull(again.get(files[1].known.md4Hex))
        t += 24 * 3600
        assertFalse(again.tick(files)) // Kad not ready: nothing recorded
        assertEquals(0, again.get(files[0].known.md4Hex)!!.sources)
    }
}
