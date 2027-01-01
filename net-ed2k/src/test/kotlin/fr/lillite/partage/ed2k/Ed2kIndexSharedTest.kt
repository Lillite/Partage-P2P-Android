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
        assertEquals(50, b.search("partagé 1.mkv").first { it.md4 == md4(1) }.sources)
        assertEquals(49, b.stats()!!.byOrigin[Ed2kStore.Origin.EXCHANGE])
        // what B only received never goes on to a third member, nor counts on B's profile
        val fromB = Ed2kIndexShared(b)
        assertEquals(listOf(md4(7)), pullAll(fromB).map { it.md4 })
        fromB.refreshCount()
        assertEquals(1, fromB.publicCount)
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

    @Test fun rs143AMemberSendingEmptyPagesForEverIsLeft() = runBlocking {
        var after = 0L
        var asked = 0
        // empty pages that always say « more », the cursor moving on by one
        val end = Ed2kIndexPull({ req ->
            asked++
            after = Ed2kIndexShare.decodeRequest(req)!!
            java.io.ByteArrayOutputStream().also { b ->
                java.io.DataOutputStream(b).use { o ->
                    o.writeByte(Ed2kIndexShare.VERSION)
                    o.writeBoolean(true)
                    o.writeLong(after + 1)
                    o.writeShort(0)
                }
            }.toByteArray()
        }, { it.size }, paceMs = 0).run()
        assertEquals(Ed2kIndexPull.MAX_EMPTY, asked)
        assertEquals(Ed2kIndexPull.ERROR_MALFORMED, end.error)
    }

    @Test fun rs143AWordTheHarvestNoLongerAsksStillKeepsItsFilesHome() {
        val idx = index()
        // 300 searches of the user, each with its own word: far more than the 200 the harvest asks for
        (1..300).forEach { i -> idx.add(listOf(hit("motperso${"%03d".format(i)} film.avi", md4(10_000 + i)))) }
        idx.harvested(hit("motperso001 la suite.mkv", md4(1)), Ed2kStore.Origin.SERVER)
        idx.harvested(hit("Sans rapport.mkv", md4(2)), Ed2kStore.Origin.SERVER)
        assertEquals(listOf(md4(2)), pullAll(Ed2kIndexShared(idx)).map { it.md4 })
    }

    @Test fun rs143AWorkForgottenLeavesAMarkOnItsFilesNeverTheWord() {
        val idx = index()
        var works = listOf("Astérix et Obélix")
        val shared = Ed2kIndexShared(idx, { works })
        idx.harvested(hit("Asterix Mission Cleopatre.avi", md4(1)), Ed2kStore.Origin.SERVER)
        idx.harvested(hit("Sans rapport.mkv", md4(2)), Ed2kStore.Origin.SERVER)
        assertEquals(listOf(md4(2)), pullAll(shared).map { it.md4 })
        // the history is cleared: the work is no longer known, its file stays home all the same
        assertEquals(1, shared.forgetWorks(works))
        works = emptyList()
        assertEquals(listOf(md4(2)), pullAll(shared).map { it.md4 })
        // seen again by the harvest: the mark stays; the export leaves it out too
        idx.harvested(hit("Asterix Mission Cleopatre.avi", md4(1)), Ed2kStore.Origin.KAD)
        assertEquals(listOf(md4(2)), pullAll(shared).map { it.md4 })
        val out = java.io.StringWriter()
        assertEquals(1, idx.exportPublic(out, "2027-01-01"))
        assertFalse(md4(1) in out.toString())
    }

    @Test fun rs143AMarkShowsNowhereInTheFigures() {
        val idx = index()
        val shared = Ed2kIndexShared(idx)
        idx.harvested(hit("Asterix Mission Cleopatre.avi", md4(1)), Ed2kStore.Origin.SERVER)
        idx.harvested(hit("Sans rapport.mkv", md4(2)), Ed2kStore.Origin.SERVER)
        val before = idx.stats()!!
        assertEquals(1, shared.forgetWorks(listOf("Astérix")))
        // read again past the figures' own cache
        val after = idx.stats(now = System.currentTimeMillis() + 3_600_000L)!!
        assertEquals(before.byOrigin, after.byOrigin)
        assertEquals(before.files, after.files)
    }

    @Test fun rs143AShortWordsAndSignsAreMarkedToo() {
        val idx = index()
        val shared = Ed2kIndexShared(idx)
        // « Ça » (2 letters once accent-free, 3 bytes for the harvest), a file two words name; whole words only
        idx.harvested(hit("Ca va.mkv", md4(1)), Ed2kStore.Origin.SERVER)
        idx.harvested(hit("Vacances.mkv", md4(6)), Ed2kStore.Origin.SERVER)
        idx.harvested(hit("Remise.pdf", md4(3)), Ed2kStore.Origin.SERVER)
        idx.harvested(hit("Dune Arrakis.mkv", md4(4)), Ed2kStore.Origin.SERVER)
        idx.harvested(hit("Autre chose.mkv", md4(5)), Ed2kStore.Origin.SERVER)
        assertEquals(1, shared.forgetWorks(listOf("Ça")))
        // one file, two words: counted once
        assertEquals(1, shared.forgetWorks(listOf("Dune Arrakis")))
        // a year or a fixed word of a work marks nothing (they say nothing of it)
        assertEquals(0, shared.forgetWorks(listOf("2021 mkv")))
        assertEquals(setOf(md4(3), md4(5), md4(6)), pullAll(Ed2kIndexShared(idx)).map { it.md4 }.toSet())
    }

    @Test fun rs143AForgottenWordsLeaveTheHarvestAndFilesFoundLaterAreMarkedAgain() = runBlocking {
        val idx = index()
        var told: Set<String> = emptySet()
        val shared = Ed2kIndexShared(idx, onForget = { told = it }, scope = this, againMs = 50)
        shared.forgetWorks(listOf("Astérix"))
        assertEquals(setOf("asterix"), told)
        val words = HarvestWords()
        words.names = { listOf("Astérix et Obélix") }
        words.next()
        words.told("astérix", 3)
        words.forget(told)
        assertNull(words.yieldOf("astérix"))
        // never asked again, though the names still hold it
        repeat(400) { assertFalse(words.next() in setOf("astérix", "asterix")) }
        // a search asked before brings a file now: marked on the second pass
        idx.harvested(hit("Asterix le Gaulois.avi", md4(7)), Ed2kStore.Origin.KAD)
        // left out at once (the words are kept in memory), then marked: gone for a new start as well
        assertEquals(emptyList<String>(), pullAll(shared).map { it.md4 })
        delay(500)
        assertEquals(emptyList<String>(), pullAll(Ed2kIndexShared(idx)).map { it.md4 })
    }

    @Test fun rs143AnIndexInMemoryDropsTheBaseLeftOnDisk() {
        val dir = Files.createTempDirectory("rs143m").toFile()
        val disk = Ed2kIndex(File(dir, "index-emule.tsv"))
        disk.harvested(hit("Asterix.avi", md4(1)), Ed2kStore.Origin.SERVER)
        disk.flush()
        assertTrue(disk.dbFile.isFile)
        val mem = Ed2kIndex(File(dir, "index-emule.tsv"), inMemory = true)
        Ed2kIndexShared(mem).forgetWorks(listOf("Astérix"))
        assertFalse(disk.dbFile.isFile)
    }

    @Test fun rs143NothingIsAskedWhenNothingCouldBeKept() = runBlocking {
        var asked = 0
        val pulls = Ed2kIndexPulls(this, { _, _ ->
            asked++
            ByteArray(0)
        }, { it.size }, paceMs = 0, ready = { false })
        assertTrue(pulls.start(member()))
        withTimeout(5_000) { while (pulls.state.value?.progress?.done != true) delay(10) }
        assertEquals(0, asked)
        assertEquals(Ed2kIndexPull.ERROR_NO_INDEX, pulls.state.value!!.progress.error)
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
        // stopped: another one may start at once, runs to its end, and the stopped one never writes over it
        gate.complete(Unit)
        assertTrue(pulls.start(member("cd".repeat(16))))
        withTimeout(5_000) { while (pulls.state.value?.progress?.complete != true) delay(10) }
        delay(100)
        assertEquals("cd".repeat(16), pulls.state.value!!.member)
        assertFalse(pulls.state.value!!.stopped)
        assertEquals(10, pulls.state.value!!.progress.received)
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
