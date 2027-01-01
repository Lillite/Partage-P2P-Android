package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

/** ED-98: a shared file whose content went bad is no longer offered. */
class ShareRecheckTest {
    private val root = Files.createTempDirectory("reverifier").toFile()
    private val part = Ed2kHasher.PART_SIZE
    private var open: SharedFiles? = null
    private var clock = 1_800_000_000L

    @After fun tearDown() {
        open?.stop()
        root.deleteTree()
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!ok()) {
            if (System.currentTimeMillis() > until) throw AssertionError("$what : délai dépassé")
            Thread.sleep(10)
        }
    }

    private fun file(name: String, size: Long = 2 * part + 1000) = File(root, name).apply { RandomAccessFile(this, "rw").use { it.setLength(size) } }

    private fun shared(vararg files: File, days: () -> Int = { 0 }): SharedFiles {
        open?.stop()
        return SharedFiles(File(root, "data"), { files.map { FileShareSource(it) } }, now = { clock }, recheckDays = days).also {
            open = it
            it.start()
        }
    }

    private fun names(s: SharedFiles) = s.files.value.map { it.known.name }

    /** Other bytes, same size and same date: what a worn memory card does. */
    private fun spoil(f: File, at: Long = part + 5) {
        val date = f.lastModified()
        RandomAccessFile(f, "rw").use {
            it.seek(at)
            it.write(7)
        }
        assertTrue(f.setLastModified(date))
        assertEquals(date, f.lastModified())
    }

    private fun checkNow(s: SharedFiles, f: File) = s.recheck(listOf(f.absolutePath))

    @Test fun aSpoiledFileLeavesTheSharesAndStaysOutAfterARestart() {
        val film = file("film.mkv")
        val music = file("son.mp3", 5000)
        var s = shared(film, music)
        waitFor("hachés") { s.files.value.size == 2 }
        val md4 = s.files.value.first { it.known.name == "film.mkv" }.known.md4Hex
        spoil(film)
        var told = 0
        s.onChange = { told++ }
        s.rescan()
        assertEquals("une simple lecture des dossiers n'y voit rien", 2, s.files.value.size)
        checkNow(s, film)
        waitFor("retiré") { s.damaged.value.isNotEmpty() && s.hashing.value == null }
        assertEquals(listOf("son.mp3"), names(s))
        assertNull(s.get(md4))
        assertTrue("serveurs et Kad prévenus", told > 0)
        val d = s.damaged.value.single()
        assertEquals(1, d.badParts)
        assertEquals(3, d.parts)
        assertTrue("rien n'est supprimé", film.isFile)

        s = shared(film, music)
        waitFor("dossiers relus") { names(s) == listOf("son.mp3") && s.damaged.value.size == 1 }
        // put back as it was: one check is enough
        val date = film.lastModified()
        RandomAccessFile(film, "rw").use {
            it.seek(part + 5)
            it.write(0)
        }
        film.setLastModified(date)
        checkNow(s, film)
        waitFor("de nouveau partagé") { s.get(md4) != null && s.damaged.value.isEmpty() }
    }

    @Test fun aFileChangedOnPurposeIsSharedAsAnother() {
        val film = file("film.mkv")
        val s = shared(film)
        waitFor("haché") { s.files.value.size == 1 }
        val md4 = s.files.value.single().known.md4Hex
        spoil(film)
        checkNow(s, film)
        waitFor("retiré") { s.damaged.value.isNotEmpty() }
        s.shareAsNew(film.absolutePath)
        waitFor("repartagé") { s.files.value.size == 1 }
        assertTrue(s.damaged.value.isEmpty())
        assertFalse(s.files.value.single().known.md4Hex == md4)
    }

    @Test fun anotherCopyTakesThePlaceOfTheSpoiledOne() {
        val a = file("a.mkv")
        val b = file("b.mkv")
        val s = shared(a, b)
        waitFor("haché") { s.files.value.size == 1 && s.hashing.value == null }
        s.rescan()
        val one = File(s.files.value.single().source.path)
        spoil(one)
        checkNow(s, one)
        waitFor("l'autre copie") { s.files.value.singleOrNull()?.source?.path == (if (one == a) b else a).absolutePath }
        assertEquals(1, s.damaged.value.size)
    }

    @Test fun theOldestIsCheckedOnTheChargerOnceItsDateHasCome() {
        var days = 0
        val src = Counted(file("a.bin", 5000))
        val s = SharedFiles(File(root, "data"), { listOf(src) }, now = { clock }, recheckDays = { days }).also {
            open = it
            it.start()
        }
        waitFor("haché") { s.files.value.size == 1 }

        fun look() {
            s.recheck(emptyList())
            Thread.sleep(400)
        }
        days = 30
        clock += 29 * ShareRecheck.DAY
        look()
        assertEquals("trop tôt", 1, src.reads.get())
        days = 0
        clock += ShareRecheck.DAY
        look()
        assertEquals("pas sur chargeur", 1, src.reads.get())
        days = 30
        look()
        waitFor("relu") { src.reads.get() == 2 && s.files.value.single().known.checked == clock }
    }

    /** [file] as a source that counts its readings; the reading number [badRead] gives other bytes. */
    private inner class Counted(file: File, val badRead: Int = 0) : ShareSource by FileShareSource(file) {
        val reads = java.util.concurrent.atomic.AtomicInteger()
        private val good = file
        private val other = File(root, "autre").apply { writeBytes(ByteArray(file.length().toInt()) { 9 }) }
        override fun open() = FileShareSource(if (reads.incrementAndGet() == badRead) other else good).open()
    }

    private fun sharing(src: ShareSource, allowed: () -> Boolean = { true }, more: () -> List<ShareSource> = { emptyList() }) =
        SharedFiles(File(root, "data"), { listOf(src) + more() }, hashAllowed = allowed, now = { clock }).also {
            open = it
            it.start()
        }

    @Test fun oneBadReadingIsNotABadFile() {
        val src = Counted(file("a.bin", 5000), badRead = 2)
        val s = sharing(src)
        waitFor("haché") { s.files.value.size == 1 }
        clock += 100
        s.recheck(listOf(src.path))
        waitFor("relu deux fois") { src.reads.get() == 3 && s.files.value.single().known.checked == clock }
        assertTrue(s.damaged.value.isEmpty())
    }

    @Test fun aCheckAskedForDoesNotWaitForTheCharger() {
        var charging = true
        val src = Counted(file("a.bin", 5000))
        val fresh = FileShareSource(file("nouveau.bin", 6000))
        var more = emptyList<ShareSource>()
        val s = sharing(src, { charging }) { more }
        waitFor("haché") { s.files.value.size == 1 && s.hashing.value == null }
        charging = false
        more = listOf(fresh)
        s.rescan()
        waitFor("le nouveau attend") { s.hashing.value?.paused == true }
        clock += 100
        s.recheck(listOf(src.path))
        waitFor("vérifié") { s.files.value.single().known.checked == clock }
        assertEquals("le nouveau attend toujours le chargeur", 1, s.files.value.size)
    }

    @Test fun theChecksAskedForCanBeStopped() {
        val src = Counted(file("gros.bin", 40 * part))
        val s = sharing(src)
        waitFor("haché") { s.files.value.size == 1 && s.hashing.value == null }
        val before = s.files.value.single().known.checked
        clock += 100
        s.recheck(listOf(src.path))
        waitFor("en cours") { s.hashing.value?.stoppable == true }
        s.stopRecheck()
        waitFor("arrêté") { s.hashing.value == null }
        assertEquals(before, s.files.value.single().known.checked)
        assertTrue(s.damaged.value.isEmpty())
    }

    @Test fun filesSharedBeforeAreSpreadOverTheDaysToCome() {
        val now = clock
        val dates = (1..300).map { i ->
            val k = KnownFile("/$i", "$i", 1, 1, kotlin.random.Random(i).nextBytes(16), emptyList(), null)
            ShareRecheck.firstDate(k, 30, now).also { assertFalse(ShareRecheck.due(k.copy(checked = it), 30, now)) }
        }
        assertTrue("jamais pris pour une vraie vérification", dates.all { it < 0 })
        assertTrue("étalés : ${dates.distinct().size} jours", dates.distinct().size > 20)
    }

    @Test fun theCheckIsKeptInKnownMet() {
        val k = KnownFile("/a", "a", 10, 1000, ByteArray(16), emptyList(), null, checked = -1_800_000_000, badParts = 3)
        assertEquals(k, KnownMet.read(KnownMet.write(listOf(k))).single())
        assertEquals(0L, KnownMet.read(KnownMet.write(listOf(k.copy(checked = 0)))).single().checked)
    }
}
