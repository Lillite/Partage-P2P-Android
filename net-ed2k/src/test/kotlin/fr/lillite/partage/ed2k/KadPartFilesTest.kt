package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Test

/** RS-91: files being downloaded are published on Kad too (as eMule does), never a private one, never twice. */
class KadPartFilesTest {
    private fun md4(b: Int) = ByteArray(16) { b.toByte() }
    private fun shared(b: Int) = KnownFile("/partages/$b", "Partagé $b", 1_000, 1, md4(b), emptyList(), null)

    @Test fun rs91PartFilesAreAddedAfterTheSharedOnes() {
        val list = kadPublishList(listOf(shared(1)), listOf(partialKnown(md4(2), 20_000_000, "En cours.avi", "/dl/En cours.avi"))) { false }
        assertEquals(listOf("Partagé 1", "En cours.avi"), list.map { it.name })
        assertEquals(20_000_000L, list[1].size)
    }

    @Test fun rs91AFileSharedAndDownloadingIsPublishedOnce() {
        val list = kadPublishList(listOf(shared(1)), listOf(partialKnown(md4(1), 1_000, "Doublon", ""), partialKnown(md4(3), 5, "x", ""), partialKnown(md4(3), 5, "x", ""))) { false }
        assertEquals(listOf("Partagé 1", "x"), list.map { it.name })
    }

    @Test fun rs91FilesForSomePeopleOnlyAreNeverPublished() {
        val privateHex = shared(4).md4Hex
        val list = kadPublishList(listOf(shared(4)), listOf(partialKnown(md4(5), 5, "Pièce jointe", ""))) { it == privateHex || it == partialKnown(md4(5), 5, "", "").md4Hex }
        assertEquals(emptyList<String>(), list.map { it.name })
    }
}
