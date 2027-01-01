package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Test

/** PN-32: a download is listed once, also in the second when it ends. */
class ListedDownloadsTest {
    private fun meta(id: String, finishedAt: Long = 0) = id to DownloadMeta(id, "file $id", finishedAt = finishedAt)

    private fun ids(l: ListedDownloads) = l.running + l.finished.map { it.id } + l.away.map { it.id }

    @Test
    fun aFileJustFinishedAndStillInTheSessionIsListedOnce() {
        val l = ListedDownloads.of(setOf("a", "b"), mapOf(meta("a", finishedAt = 5), meta("b")), emptySet())
        assertEquals(listOf("b"), l.running)
        assertEquals(listOf("a"), l.finished.map { it.id })
        assertEquals(listOf("b", "a"), ids(l))
    }

    @Test
    fun aFileOutOfReachIsListedOnceToo() {
        val metas = mapOf(meta("a", finishedAt = 5), meta("b"), meta("c"))
        val l = ListedDownloads.of(setOf("b"), metas, setOf("a", "b", "c"))
        assertEquals(listOf("b", "a", "c"), ids(l))
    }

    @Test
    fun aTransferWithoutItsRecordIsStillShown() {
        assertEquals(listOf("x"), ListedDownloads.of(setOf("x"), emptyMap(), emptySet()).running)
    }
}
