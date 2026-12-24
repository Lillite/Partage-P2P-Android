package fr.lillite.partage.search.seedbox.remote

import org.junit.Assert.assertEquals
import org.junit.Test

/** LE-45: a remote torrent is announced once when it becomes whole, never at the first look. */
class RemoteFinishTest {
    private fun t(hash: String, progress: Double) = RemoteTorrent(hash, hash, 10, progress, 0, 0, RemoteState.DOWNLOADING, null, 0, 0, 0.0, 0, "", "")

    @Test fun onlyNewlyWholeTorrentsAreAnnounced() {
        val f = RemoteFinish()
        assertEquals(emptyList<String>(), f.update(listOf(t("a", 1.0), t("b", 0.5))).map { it.hash })
        assertEquals(emptyList<String>(), f.update(listOf(t("a", 1.0), t("b", 0.9))).map { it.hash })
        assertEquals(listOf("b"), f.update(listOf(t("a", 1.0), t("b", 1.0))).map { it.hash })
        assertEquals(emptyList<String>(), f.update(listOf(t("a", 1.0), t("b", 1.0))).map { it.hash })
        // a new torrent already whole was never seen unfinished: not announced
        assertEquals(emptyList<String>(), f.update(listOf(t("a", 1.0), t("b", 1.0), t("c", 1.0))).map { it.hash })
        // rechecked under 100 %, then whole again
        f.update(listOf(t("c", 0.2)))
        assertEquals(listOf("c"), f.update(listOf(t("c", 1.0))).map { it.hash })
        f.reset()
        assertEquals(emptyList<String>(), f.update(listOf(t("d", 1.0))).map { it.hash })
    }
}
