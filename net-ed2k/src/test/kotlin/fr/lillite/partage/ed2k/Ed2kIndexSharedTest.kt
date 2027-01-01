package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.index.Ed2kIndexShare
import fr.lillite.partage.core.index.Ed2kStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-143, part 2: the public eMule index of one user received by another, page after page. */
class Ed2kIndexSharedTest {
    private fun md4(i: Int) = "%032x".format(i)

    private fun hit(name: String, md4: String, sources: Int = 2) = SearchHit(
        title = name, size = 1_000, link = "ed2k://|file|x|1000|$md4|/", network = NetworkId.ED2K, origin = "t",
        id = ContentId.Ed2kHash(md4), sources = sources,
    )

    private fun index(): Ed2kIndex = Ed2kIndex(File(Files.createTempDirectory("rs143b").toFile(), "index-emule.tsv"))

    private fun member(hash: String = "ab".repeat(16)) = DirectoryEntry(
        userHash = hash, pseudo = "Membre", host = "203.0.113.5", port = 4662, fileCount = null, country = null,
        openList = false, firewalled = false, ed2kEntries = 1_000,
    )

    @Test fun rs143OnlyTheHarvestsFilesAreServedNeverThoseOfTheUsersSearches() {
        val idx = index()
        (1..30).forEach { idx.harvested(hit("Moisson $it.mkv", md4(it)), Ed2kStore.Origin.SERVER) }
        idx.harvested(hit("Kaamelott livre VI.mkv", md4(100)), Ed2kStore.Origin.KAD)
        idx.flush()
        // the user searched « kaamelott »: the answer stays home, and so does any file named with that word
        idx.add(listOf(hit("Kaamelott livre I.avi", md4(200)), hit("Kaamelott livre II.avi", md4(201)), hit("3.mkv", md4(3))))
        // a work searched (the app gives its names): its files stay home too
        val shared = Ed2kIndexShared(idx, { listOf("Astérix et Obélix") })
        idx.harvested(hit("Asterix et Obelix Mission Cleopatre.avi", md4(300)), Ed2kStore.Origin.SERVER)
        val got = pullAll(shared)
        val hashes = got.map { it.md4 }.toSet()
        assertEquals(29, got.size)
        assertFalse(md4(3) in hashes)
        assertFalse(md4(100) in hashes)
        assertFalse(md4(200) in hashes)
        assertFalse(md4(300) in hashes)
    }

    @Test fun rs143WhatIsReceivedJoinsTheIndexMarkedAndNeverChangesWhatWasThere() = runBlocking {
        val a = index()
        (1..50).forEach { a.harvested(hit("Partagé $it.mkv", md4(it), sources = if (it == 1) 900_000 else 2), Ed2kStore.Origin.SERVER) }
        a.harvested(hit("Nom chez A.mkv", md4(7)), Ed2kStore.Origin.SERVER)
        val from = Ed2kIndexShared(a)
        val b = index()
        b.harvested(hit("Nom chez B.mkv", md4(7)), Ed2kStore.Origin.KAD)
        b.flush()
        val to = Ed2kIndexShared(b)
        val end = Ed2kIndexPull({ from.serve(it)!! }, to::receive, paceMs = 0).run()
        assertTrue(end.complete)
        assertEquals(50, end.received)
        assertEquals(49, end.added)
        assertEquals(50, b.size)
        // the file B saw keeps B's name: a member never renames it
        assertEquals("Nom chez B.mkv", b.search("nom chez").single().name)
        assertTrue(b.search("chez a").isEmpty())
        // received files are found by a search, marked as such, with bounded counts
        assertEquals(5_000, b.search("partagé 1.mkv").first { it.md4 == md4(1) }.sources)
        assertEquals(49, b.stats()!!.byOrigin[Ed2kStore.Origin.EXCHANGE])
        // the same index a second time brings nothing new
        assertEquals(0, Ed2kIndexPull({ from.serve(it)!! }, to::receive, paceMs = 0).run().added)
    }

    @Test fun rs143APullStopsAtTheFirstMissingOrMalformedAnswer() = runBlocking {
        val keep = { l: List<Ed2kIndexShare.Entry> -> l.size }
        val silent = Ed2kIndexPull({
            delay(10_000)
            ByteArray(0)
        }, keep, paceMs = 0, timeoutMs = 50).run()
        assertEquals(Ed2kIndexPull.ERROR_SILENT, silent.error)
        assertTrue(silent.done)
        val junk = Ed2kIndexPull({ byteArrayOf(1, 2, 3) }, keep, paceMs = 0).run()
        assertEquals(Ed2kIndexPull.ERROR_MALFORMED, junk.error)
        val refused = Ed2kIndexPull({ error("Index non partagé") }, keep, paceMs = 0).run()
        assertEquals("Index non partagé", refused.error)
        assertFalse(refused.complete)
    }

    @Test fun rs143APullStopsAtItsLimitAndPacesItsPages() = runBlocking {
        val idx = index()
        (1..2_500).forEach { idx.harvested(hit("Fichier $it.mkv", md4(it)), Ed2kStore.Origin.SERVER) }
        val from = Ed2kIndexShared(idx)
        var asked = 0
        val t0 = System.currentTimeMillis()
        val end = Ed2kIndexPull({
            asked++
            from.serve(it)!!
        }, { it.size }, paceMs = 100, maxFiles = 1_500).run()
        assertEquals(2, asked)
        assertEquals(2_000, end.received)
        assertTrue(end.done)
        assertFalse(end.complete)
        assertNull(end.error)
        assertTrue(System.currentTimeMillis() - t0 >= 100)
    }

    @Test fun rs143OnePullAtATimeAndTheUserCanStopIt() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val idx = index()
        (1..10).forEach { idx.harvested(hit("Fichier $it.mkv", md4(it)), Ed2kStore.Origin.SERVER) }
        val from = Ed2kIndexShared(idx)
        val pulls = Ed2kIndexPulls(this, { _, body ->
            gate.await()
            from.serve(body)!!
        }, { it.size }, paceMs = 0)
        assertTrue(pulls.start(member()))
        assertFalse(pulls.start(member("cd".repeat(16))))
        assertEquals("ab".repeat(16), pulls.state.value!!.member)
        pulls.stop()
        withTimeout(5_000) { while (pulls.state.value?.progress?.done != true) delay(10) }
        assertTrue(pulls.state.value!!.stopped)
        // stopped: another one may start, and runs to its end
        val again = Ed2kIndexPulls(this, { _, body -> from.serve(body)!! }, { it.size }, paceMs = 0)
        assertTrue(again.start(member()))
        withTimeout(5_000) { while (again.state.value?.progress?.done != true) delay(10) }
        assertTrue(again.state.value!!.progress.complete)
        assertEquals(10, again.state.value!!.progress.received)
    }

    @Test fun rs143TheCountOnTheProfileIsReadOnceAnHour() {
        var t = 1_000_000L
        val idx = index()
        (1..5).forEach { idx.harvested(hit("Fichier $it.mkv", md4(it)), Ed2kStore.Origin.SERVER) }
        idx.add(listOf(hit("Ma recherche.mkv", md4(99))))
        val shared = Ed2kIndexShared(idx, now = { t })
        assertEquals(0, shared.publicCount)
        shared.refreshCount()
        assertEquals(5, shared.publicCount)
        idx.harvested(hit("Fichier 6.mkv", md4(6)), Ed2kStore.Origin.SERVER)
        t += 60_000
        shared.refreshCount()
        assertEquals(5, shared.publicCount)
        t += 3_600_000
        shared.refreshCount()
        assertEquals(6, shared.publicCount)
    }

    @Test fun rs143NothingIsServedWithoutTheIndexOnDisk() {
        val idx = Ed2kIndex(File(Files.createTempDirectory("rs143c").toFile(), "index-emule.tsv"), inMemory = true)
        idx.add(listOf(hit("Fichier.mkv", md4(1))))
        assertNull(Ed2kIndexShared(idx).serve(Ed2kIndexShare.encodeRequest(0)))
        val off = index().apply { enabled = false }
        assertNull(Ed2kIndexShared(off).serve(Ed2kIndexShare.encodeRequest(0)))
        assertEquals(0, Ed2kIndexShared(off).receive(listOf(Ed2kIndexShare.Entry(md4(1), "x", 1, 0, 0, 0))))
    }

    /** Every page [shared] gives, read as the receiver does. */
    private fun pullAll(shared: Ed2kIndexShared): List<Ed2kIndexShare.Entry> {
        val got = ArrayList<Ed2kIndexShare.Entry>()
        var after = 0L
        while (true) {
            val a = Ed2kIndexShare.decodeAnswer(shared.serve(Ed2kIndexShare.encodeRequest(after))!!, after)!!
            got += a.entries
            after = a.next
            if (!a.more) return got
        }
    }
}
