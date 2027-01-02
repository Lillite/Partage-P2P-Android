package fr.lillite.partage.core.sql

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import fr.lillite.partage.core.feed.FeedItem
import fr.lillite.partage.core.feed.FeedNetwork
import fr.lillite.partage.core.feed.FeedStore
import fr.lillite.partage.core.index.IndexedTorrent
import fr.lillite.partage.core.index.SqliteTorrentStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.lang.reflect.Proxy

/** PN-6 : une base du Flux ou de l'index abîmée par le stockage est réparée, au lieu de rester fermée pour toujours. */
class PannesBasesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun item(n: Int) = FeedItem("k$n", FeedNetwork.TORRENT, "Titre $n " + "x".repeat(300), published = n.toLong())

    private fun torrent(n: Int) = IndexedTorrent("%040x".format(n), "Distribution $n " + "y".repeat(200), 1000L + n, 1, seen = n.toLong())

    /** Les fichiers de [from] dans un nouveau dossier, comme après un arrêt brutal (rien n'est fermé). */
    private fun copyOf(from: File): File = tmp.newFolder().also { from.copyRecursively(it, overwrite = true) }

    private fun flux(count: Int): File {
        val dir = tmp.newFolder()
        val s = FeedStore(File(dir, "flux.jsonl"))
        s.add((1..count).map(::item))
        s.setFavorite("k3", true)
        // le journal de la base rejoint la base
        androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(File(dir, "flux.db").path).use { db ->
            db.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { it.step() }
        }
        return copyOf(dir)
    }

    private fun damage(base: File, from: Double, bytes: Int) = RandomAccessFile(base, "rw").use { f ->
        f.seek((f.length() * from).toLong() / PAGE * PAGE)
        f.write(ByteArray(bytes) { 0x5a })
    }

    private fun kept(dir: File, name: String) = dir.listFiles().orEmpty().filter { it.name.startsWith("$name.illisible-") && !it.name.endsWith("-wal") }

    @Test fun aFluxWhoseHeaderIsDamagedWorksAgainAndIsKeptAside() {
        val dir = flux(50)
        damage(File(dir, "flux.db"), 0.0, 100)
        val s = FeedStore(File(dir, "flux.jsonl"))
        assertTrue("le Flux est de nouveau dans sa base", s.onDisk)
        s.add(listOf(item(900)))
        assertEquals("k900", s.get("k900")?.key)
        assertEquals(1, kept(dir, "flux.db").size)
    }

    @Test fun whatStillReadsOfADamagedFluxIsTakenBack() {
        val dir = flux(3_000)
        val file = File(dir, "flux.jsonl")
        damage(File(dir, "flux.db"), 0.4, 3 * PAGE)
        // la lecture qui rencontre le dégât échoue, puis l'ouverture suivante répare
        runCatching { FeedStore(file).all() }
        val s = FeedStore(copyOf(dir).let { File(it, "flux.jsonl") })
        assertTrue(s.onDisk)
        val all = s.all()
        assertTrue("${all.size} publications reprises", all.size in 2_900..3_000)
        assertEquals("dans leur ordre", all.map { it.key.drop(1).toInt() }.sorted(), all.map { it.key.drop(1).toInt() })
        assertTrue("les favoris restent", s.get("k3")!!.favorite)
        assertTrue("une publication reprise n'est pas annoncée une seconde fois", s.add(listOf(all.last())).isEmpty())
    }

    @Test fun aHealthyFluxIsLeftAsItIs() {
        val dir = flux(20)
        assertEquals(20, FeedStore(File(dir, "flux.jsonl")).size)
        assertTrue(dir.listFiles().orEmpty().none { "illisible" in it.name || "abimee" in it.name || "reparer" in it.name })
    }

    /** PN-28 : le contrôle régulier voit le dégât avant l'utilisateur, pendant que la base sert ; l'ouverture suivante répare. */
    @Test fun theRegularCheckFindsADamageNobodyHasMetYet() {
        val good = File(tmp.newFolder(), "i.db")
        val store = SqliteTorrentStore.open(good)!!.apply { putAll((1..4_000).asSequence().map(::torrent)) }
        assertEquals("pendant qu'elle sert", BaseCheck.Result.GOOD, BaseCheck.check(good))
        assertTrue(store.put(torrent(5_000)))
        assertEquals(emptyList<String>(), BaseCheck.noted(listOf(good)))
        assertEquals(BaseCheck.Result.STOPPED, BaseCheck.check(good) { true })
        store.close()
        assertEquals(BaseCheck.Result.GOOD, BaseCheck.check(good))

        for (at in listOf(0.0, 0.3, 0.6)) {
            val bad = File(tmp.newFolder(), "i.db").also { good.copyTo(it) }
            damage(bad, at, PAGE)
            assertEquals("$at", BaseCheck.Result.DAMAGED, BaseCheck.check(bad))
            assertEquals(listOf("i.db"), BaseCheck.noted(listOf(bad)))
            SqliteTorrentStore.open(bad)!!.close()
            assertEquals("réparée à l'ouverture", emptyList<String>(), BaseCheck.noted(listOf(bad)))
        }
        val none = File(tmp.newFolder(), "absente.db")
        assertEquals(BaseCheck.Result.UNKNOWN, BaseCheck.check(none))
        assertFalse(none.exists())
        val flux = File(flux(300), "flux.db")
        assertEquals(BaseCheck.Result.GOOD, BaseCheck.check(flux))
    }

    @Test fun aDamagedIndexIsRebuiltWithWhatStillReads() {
        val dir = tmp.newFolder()
        SqliteTorrentStore.open(File(dir, "i.db"))!!.apply { putAll((1..4_000).asSequence().map(::torrent)) }.close()
        val base = File(dir, "i.db")
        damage(base, 0.0, 100)
        val empty = SqliteTorrentStore.open(base)
        assertNotNull("l'index s'ouvre de nouveau", empty)
        assertTrue(empty!!.put(torrent(9_000)))
        assertTrue(torrent(9_000).hash in empty)
        empty.close()
    }

    @Test fun theTorrentsOfADamagedIndexComeBackInTheBackground() {
        val dir = tmp.newFolder()
        val base = File(dir, "i.db")
        SqliteTorrentStore.open(base)!!.apply { putAll((1..4_000).asSequence().map(::torrent)) }.close()
        damage(base, 0.3, 2 * PAGE)
        damage(base, 0.6, 2 * PAGE)
        SqliteTorrentStore.open(base)?.let { s ->
            runCatching { (1..4_000).forEach { s.get(torrent(it).hash) } }
            s.close()
        }
        val s = SqliteTorrentStore.open(base)!!
        val end = System.nanoTime() + 20_000_000_000
        while (kept(dir, "i.db").isEmpty() && System.nanoTime() < end) Thread.sleep(20)
        assertTrue("${s.size} torrents repris", s.size in 3_500..4_000)
        assertEquals("la base abîmée ne garde pas la place", 0L, kept(dir, "i.db").single().length())
        s.close()
    }

    @Test fun anIndexEmptiedByTheUserStaysEmpty() {
        val dir = tmp.newFolder()
        val base = File(dir, "i.db")
        SqliteTorrentStore.open(base)!!.apply { putAll((1..50).asSequence().map(::torrent)) }.close()
        base.copyTo(File(dir, "i.db.abimee"))
        base.delete()
        val s = SqliteTorrentStore.open(base)!!
        s.clear()
        Thread.sleep(300)
        assertEquals(0, s.size)
        assertFalse(File(dir, "i.db.abimee").exists())
        s.close()
    }

    /** Un second dégât avant la reprise du premier : aucune des deux bases n'est perdue. */
    @Test fun twoDamagedBasesAreBothTakenBack() {
        val dir = flux(40)
        val base = File(dir, "flux.db")
        File(flux(10), "flux.db").copyTo(File(dir, "flux.db.abimee"))
        damage(base, 0.0, 100)
        BaseRepair.putAside(base)
        assertEquals(2, BaseRepair.pending(base).size)
        val s = FeedStore(File(dir, "flux.jsonl"))
        assertEquals("celle qui se lit est reprise", 10, s.size)
        assertEquals("les deux restent à côté", 2, kept(dir, "flux.db").size)
        assertTrue(BaseRepair.pending(base).isEmpty())
    }

    /** Une page ancienne redonne des numéros déjà passés : la reprise avance toujours et finit. */
    @Test(timeout = 10_000)
    fun anOldPageNeverMakesTheRescueTurnForever() {
        val taken = ArrayList<Long>()
        val whole = RowRescue.each(Rows(listOf(1, 2, 7, 3, 4, 8), fail = null), "t", "x", { it.getLong(0) }) { taken += it }
        assertEquals(listOf(1L, 2L, 7L, 8L), taken)
        assertTrue(whole)
    }

    /** Une erreur passagère n'est pas une fin de base : elle remonte, et la reprise recommence plus tard. */
    @Test(timeout = 10_000)
    fun aPassingErrorIsNotTheEndOfTheBase() {
        val rows = Rows(listOf(1, 2), fail = "Error code: 7, message: out of memory")
        assertTrue(runCatching { RowRescue.each(rows, "t", "x", { it.getLong(0) }) {} }.isFailure)
        val unread = Rows(listOf(1, 2), fail = "Error code: 266, message: disk I/O error")
        val noTable = Rows(emptyList(), fail = "Error code: 1, message: no such table: t")
        assertTrue("rien à y reprendre : finie, pas relue à chaque démarrage", RowRescue.each(noTable, "t", "x", { it.getLong(0) }) {})
        assertFalse("une zone illisible : la base n'est pas jetée", RowRescue.each(unread, "t", "x", { it.getLong(0) }) {})
    }

    /** Effacer un Flux abîmé : ce qui est effacé ne revient pas au démarrage suivant, réparation comprise. */
    @Test fun aDamagedFluxEmptiedByTheUserStaysEmpty() {
        val dir = flux(3_000)
        val file = File(dir, "flux.jsonl")
        for (at in listOf(0.2, 0.5, 0.8)) damage(File(dir, "flux.db"), at, 3 * PAGE)
        assertFalse("trop abîmé pour être vidé maintenant", FeedStore(file).clear())
        repeat(2) { assertEquals(0, FeedStore(copyOf(dir).let { File(it, "flux.jsonl") }).size) }
        val s = FeedStore(file)
        assertEquals(0, s.size)
        assertTrue("une publication effacée n'est pas annoncée une seconde fois", s.add(listOf(item(1))).isEmpty())
        assertEquals("ce qui arrive ensuite reste", 1, FeedStore(copyOf(dir).let { File(it, "flux.jsonl") }).size)
    }

    /** L'appli arrêtée juste après avoir vidé une base dont la reprise attendait encore. */
    @Test fun anEmptyingCutInTheMiddleIsEndedAtTheNextStart() {
        val dir = flux(10)
        File(flux(20), "flux.db").copyTo(File(dir, "flux.db.abimee"))
        File(dir, "flux.db.a-vider").createNewFile()
        assertEquals(0, FeedStore(File(dir, "flux.jsonl")).size)
        assertTrue(dir.listFiles().orEmpty().none { "a-vider" in it.name || "abimee" in it.name })
    }

    /** Une partie que le stockage ne donne pas pour l'instant : redemandée à d'autres démarrages, pas sans fin. */
    @Test fun anUnreadPartIsAskedAgainAFewTimes() {
        val old = File(tmp.newFolder(), "i.db.abimee").apply { writeText("x") }
        assertEquals(listOf(true, true, false), List(3) { BaseRepair.again(old) })
    }

    /** Ce qui se lit entre deux dégâts proches est repris aussi. */
    @Test(timeout = 10_000)
    fun whatReadsBetweenTwoDamagesIsTakenBack() {
        val taken = ArrayList<Long>()
        RowRescue.each(Holes(1L..200L, listOf(101L..120L, 130L..135L)), "t", "x", { it.getLong(0) }) { taken += it }
        assertEquals((1L..100L) + (121L..129L) + (136L..200L), taken)
    }

    /** Une table dont les lignes de [holes] sont abîmées. */
    private class Holes(private val ids: LongRange, private val holes: List<LongRange>) : SQLiteConnection {
        override fun prepare(sql: String): SQLiteStatement {
            var at = 0L
            return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SQLiteStatement::class.java)) { _, m, args ->
                when (m.name) {
                    "bindLong" -> at = args[1] as Long

                    "step" -> {
                        at++
                        if (holes.any { at in it }) error("Error code: 11, message: database disk image is malformed")
                        at in ids
                    }

                    "getLong" -> at

                    else -> null
                }
            } as SQLiteStatement
        }

        override fun close() = Unit
    }

    /** Une table dont chaque lecture rend [ids], puis échoue ([fail]) ou finit. */
    private class Rows(private val ids: List<Int>, private val fail: String?) : SQLiteConnection {
        override fun prepare(sql: String): SQLiteStatement {
            var at = -1
            return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SQLiteStatement::class.java)) { _, m, _ ->
                when (m.name) {
                    "step" -> if (++at < ids.size) true else if (fail != null) error(fail) else false
                    "getLong" -> ids[at].toLong()
                    else -> null
                }
            } as SQLiteStatement
        }

        override fun close() = Unit
    }

    private companion object {
        const val PAGE = 4096
    }
}
