package fr.lillite.partage.core.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** RS-137: the SQLite store of the eMule index: newest answer, first sighting, origins and the user's mark kept. */
class Ed2kStoreTest {
    private fun md4(i: Int) = "%032x".format(i)

    @Test fun rs137AKnownFileTakesTheNewestAnswerAndKeepsItsPast() {
        val f = Files.createTempDirectory("rs137").resolve("i.db").toFile()
        val s = Ed2kStore.open(f) { 1000 }!!
        assertEquals(1, s.put(listOf(Ed2kStoredFile(md4(1), "Premier nom.avi", 10, 1, 0, seen = 100, origins = Ed2kStore.Origin.USER, user = true))))
        assertEquals(0, s.put(listOf(Ed2kStoredFile(md4(1), "Nouveau nom.avi", 10, 7, 2, seen = 200, origins = Ed2kStore.Origin.KAD))))
        val r = s.search(listOf("nouveau"), 10).single()
        assertEquals(7, r.sources)
        assertEquals(2, r.complete)
        assertEquals(200L, r.seen)
        assertEquals(100L, r.first)
        assertEquals(Ed2kStore.Origin.USER or Ed2kStore.Origin.KAD, r.origins)
        assertTrue(r.user)
        // the old name is no longer found
        assertTrue(s.search(listOf("premier"), 10).isEmpty())
        s.close()
        // kept on disk
        assertEquals(1, Ed2kStore.open(f) { 1000 }!!.count)
    }

    @Test fun rs143MarkedFilesGoFirstWhenTheIndexIsFull() {
        val f = Files.createTempDirectory("rs143p").resolve("i.db").toFile()
        var cap = 100
        val s = Ed2kStore.open(f) { cap }!!
        s.put((1..20).map { Ed2kStoredFile(md4(it), "Fichier $it marque.avi".takeIf { _ -> it == 20 } ?: "Fichier $it.avi", 10, 50, 0, seen = 100L + it, origins = Ed2kStore.Origin.KAD) })
        assertEquals(1, s.markPrivate(listOf("marque")))
        cap = 19
        // the next write prunes: the marked file (with the most sources) goes before the others
        s.put(listOf(Ed2kStoredFile(md4(21), "Nouveau.avi", 10, 50, 0, seen = 200, origins = Ed2kStore.Origin.KAD)))
        assertTrue(s.search(listOf("marque"), 10).isEmpty())
        s.close()
    }

    @Test fun rs137NormalisedNames() {
        assertEquals("le fabuleux destin d amelie poulain avi", Ed2kStore.normOf("Le Fabuleux Destin d'Amélie\tPoulain.avi"))
    }
}
