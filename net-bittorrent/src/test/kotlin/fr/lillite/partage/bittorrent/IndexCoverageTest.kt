package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import kotlin.random.Random

/** Lot 13 of the RS specification (coverage of the index), one test per behaviour, on the engine. */
class IndexCoverageTest {
    private val root = Files.createTempDirectory("rs13").toFile()
    private val engines = ArrayList<TorrentEngine>()

    private fun engine(s: BtSettings = BtSettings(dhtIndexer = true)): TorrentEngine =
        TorrentEngine(File(root, "data${engines.size}"), File(root, "dl${engines.size}"), s.copy(listenPort = TestPorts.free(), upnp = false, natpmp = false, lsd = false))
            .also { engines += it }

    @After fun tearDown() {
        engines.forEach { it.close() }
        root.deleteTree()
    }

    /**
     * A realistic hash for [i]: info-hashes are random, and the queue's memory of tried hashes
     * (RecentHashes, a Bloom filter) reads its positions from their first 32 hex digits, which
     * "%040x" leaves at zero for every small number (all of them would look already tried).
     */
    private fun h(i: Int) = java.security.MessageDigest.getInstance("SHA-1").digest("rs13-$i".toByteArray()).joinToString("") { "%02x".format(it) }

    /** RS-56: a public torrent seen elsewhere is queued once; never when the option or the index is off, never an invalid hash. */
    @Test fun rs56TorrentsSeenElsewhereAreQueuedOnce() {
        val e = engine()
        assertTrue(e.noteSeen(h(1).uppercase(), "Debian 13", 700))
        assertFalse("déjà en file : un point de plus, pas un second essai", e.noteSeen(h(1)))
        assertFalse("empreinte invalide", e.noteSeen("zz" + h(2).drop(2)))
        e.dhtIndex.add(DhtEntry(h(3), "Déjà là", 1, 1))
        assertFalse("déjà dans l'index avec sa liste de fichiers", e.noteSeen(h(3)))
        assertEquals(1L, e.funnel.snapshot().seenElsewhere)
        assertEquals(2, e.noteSeen(listOf(Triple(h(4), "a", 1L), Triple(h(5), null, 0L), Triple(h(4), "a", 1L))))
        assertFalse(engine(BtSettings(dhtIndexer = true, indexEverything = false)).noteSeen(h(6)))
        assertFalse(engine(BtSettings(dhtIndexer = false)).noteSeen(h(7)))
    }

    /** RS-58: when the metadata cannot be read, the torrent is kept by the name given for it; it is never shared with others. */
    @Test fun rs58ATorrentWhoseMetadataFailsIsKeptByItsName() {
        val e = engine()
        assertTrue(e.noteSeen(h(10), "Sintel 4K", 0))
        e.keepByName(h(10)) // what a failed read does
        val kept = e.dhtIndex.get(h(10))
        assertEquals("Sintel 4K", kept?.name)
        assertEquals(0, kept?.files)
        assertTrue(e.dhtIndex.search("sintel").single().toHit("x")!!.title.endsWith(NAME_ONLY))
        assertTrue("rien de vérifié : jamais donné aux autres", e.dhtIndex.shared("sintel", 10, 0).isEmpty())
        assertFalse("la liste des fichiers reste voulue", e.dhtIndex.known(h(10)))
        assertEquals(1L, e.funnel.snapshot().nameOnly)
        e.keepByName(h(10))
        assertEquals("un nom ne sert qu'une fois", 1L, e.funnel.snapshot().nameOnly)
        val off = engine(BtSettings(dhtIndexer = true, dhtNames = false))
        assertTrue(off.noteSeen(h(11), "Nom", 0))
        off.keepByName(h(11))
        assertNull("réglage coupé : pas d'entrée par le nom", off.dhtIndex.get(h(11)))
    }

    /** RS-79 and RS-80: a torrent kept by its name reaches the live feed, and says it was seen outside the DHT. */
    @Test fun rs79rs80NameOnlyReachesTheFeedWithItsOrigin() {
        val e = engine()
        val found = ArrayList<DhtEntry>()
        e.onDhtFound = { found += it }
        assertTrue(e.noteSeen(h(20), "Big Buck Bunny", 700_000_000))
        assertTrue(e.foundElsewhere(h(20).uppercase()))
        assertFalse("jamais vu ailleurs", e.foundElsewhere(h(21)))
        e.keepByName(h(20))
        assertEquals(listOf(h(20)), found.map { it.hash })
        assertTrue("taille connue, liste des fichiers absente : la mention reste", found.single().toHit("DHT")!!.title.endsWith(NAME_ONLY))
        // a site that sees it again later: not a second feed entry
        assertFalse(e.noteSeen(h(20), "Big Buck Bunny", 700_000_000))
        e.keepByName(h(20))
        assertEquals("une seule fois", 1, found.size)
        // the full entry replaces it in the index and reaches the feed (indexHash adds it the same way)
        assertTrue(e.dhtIndex.add(DhtEntry(h(20), "Big Buck Bunny", 700_000_000, 2, listOf("bbb.mkv", "bbb.srt"))))
        assertFalse(e.dhtIndex.get(h(20))!!.toHit("DHT")!!.title.endsWith(NAME_ONLY))
    }

    private fun torrent(name: String, private: Boolean): ByteArray {
        val src = File(root, "src-$name").apply { mkdirs() }
        val file = File(src, "$name.bin").apply { writeBytes(Random(name.hashCode()).nextBytes(256 * 1024)) }
        return TorrentBuilder().path(file).setPrivate(private).generate().entry().bencode()
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) {
            if (ok()) return
            Thread.sleep(100)
        }
        throw AssertionError("délai dépassé : $what")
    }

    /** RS-56: the user's own public torrents join the index with their files; private ones never. */
    @Test fun rs56OwnPublicTorrentsJoinTheIndexPrivateOnesNever() = runBlocking {
        val e = engine(BtSettings(dhtIndexer = true, dht = false))
        e.start()
        val pub = torrent("Mon film public", private = false)
        val priv = torrent("Mon film prive", private = true)
        val pubV1 = e.preview(pub).v1Hash!!
        val privV1 = e.preview(priv).v1Hash!!
        e.addTorrentBytes(pub)
        e.addTorrentBytes(priv)
        waitFor("torrent public indexé") { e.dhtIndex.known(pubV1) }
        Thread.sleep(1_000)
        assertEquals(1, e.dhtIndex.get(pubV1)!!.files)
        assertFalse("un torrent privé n'entre jamais dans l'index", privV1 in e.dhtIndex)
        assertEquals(1L, e.funnel.snapshot().ownTorrents)
    }

    /** RS-57: a full scrape's torrent is queued with a head start by its sources, once. */
    @Test fun rs57FullScrapeTorrentsAreQueuedOnce() {
        val e = engine()
        assertTrue(e.queueScraped(FullScrape.Torrent(h(20), seeds = 1000, peers = 3)))
        assertFalse(e.queueScraped(FullScrape.Torrent(h(20), seeds = 1000, peers = 3)))
        e.dhtIndex.add(DhtEntry(h(21), "Connu", 1, 1))
        assertFalse(e.queueScraped(FullScrape.Torrent(h(21), seeds = 5, peers = 0)))
        assertEquals(1L, e.funnel.snapshot().fromFullScrape)
    }

    /** RS-57: the full scrape's torrents wait in a backlog and enter the queue only while it has room. */
    @Test fun rs57TheBacklogNeverFloodsTheQueue() {
        val e = engine()
        repeat(META_QUEUE_MAX) { i -> assertTrue(e.keepScraped(FullScrape.Torrent(h(1000 + i), seeds = i + 1, peers = 0))) }
        assertEquals(META_QUEUE_MAX / 2, e.drainScrapeBacklog())
        assertEquals("rien de plus tant que la file est à moitié pleine", 0, e.drainScrapeBacklog())
        assertTrue(e.noteSeen(h(999_999)))
    }

    /** RS-57: never on mobile data, never with the option off. */
    @Test fun rs57NoFullScrapeOnMobileDataOrWhenOff() {
        val e = engine()
        e.onMetered = { true }
        assertEquals(0, e.fullScrapeRound())
        val off = engine(BtSettings(dhtIndexer = true, trackerFullScrape = false))
        off.onMetered = { false }
        assertEquals(0, off.fullScrapeRound())
    }

    /** RS-30: a gzipped torrents-csv file is read into the index; an unknown file is refused with a clear message. */
    @Test fun rs30ADataSetIsImportedEvenGzipped() {
        val e = engine()
        val csv = buildString {
            appendLine("infohash;name;size_bytes;created_unix;seeders;leechers;completed;scraped_date;published")
            appendLine("${h(30)};Big Buck Bunny;1000;1700000000;12;3;99;1700000100;")
            appendLine("${h(31)};pthc chose;1000;1700000000;1;0;0;1700000100;")
        }
        val gz = java.io.ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(csv.toByteArray()) } }.toByteArray()
        assertEquals(1, e.importDataSet(gz.inputStream(), File(root, "scratch.db")))
        assertEquals(12, e.dhtIndex.get(h(30))!!.seeds)
        assertNull("noms interdits écartés", e.dhtIndex.get(h(31)))
        val refused = runCatching { e.importDataSet("bonjour\n".byteInputStream(), File(root, "s.db")) }
        assertTrue(refused.exceptionOrNull()!!.message!!.startsWith("Format inconnu"))
    }

    /**
     * RS-94, RS-95: a gzipped zip holding magnet links and a JSON export is read in one go; a private
     * torrent stays out and is counted; a 7z archive is refused with its own reason.
     */
    @Test fun rs94rs95ArchivesOfEveryFormatAreImported() {
        val e = engine()
        val magnets = "magnet:?xt=urn:btih:${h(40)}&dn=Lien+un\nmagnet:?xt=urn:btih:${h(41)}&dn=Lien+deux\n".toByteArray()
        val json = """{"infoHash":"${h(42)}","name":"Export","size":5}
{"infoHash":"${h(43)}","name":"Prive","size":5,"private":true}
""".toByteArray()
        val zip = java.io.ByteArrayOutputStream().also { o ->
            java.util.zip.ZipOutputStream(o).use { z ->
                for ((n, b) in listOf("liens.txt" to magnets, "export.jsonl" to json)) {
                    z.putNextEntry(java.util.zip.ZipEntry(n))
                    z.write(b)
                    z.closeEntry()
                }
            }
        }.toByteArray()
        val gz = java.io.ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(zip) } }.toByteArray()
        assertEquals(3, e.importDataSet(gz.inputStream(), File(root, "scratch.db")))
        assertEquals("Lien un", e.dhtIndex.get(h(40))!!.name)
        assertNull("torrent privé jamais dans l'index public", e.dhtIndex.get(h(43)))
        assertEquals(1, e.lastImport!!.privates)
        val sevenZ = byteArrayOf('7'.code.toByte(), 'z'.code.toByte(), 0xbc.toByte(), 0xaf.toByte(), 0x27, 0x1c, 0, 4)
        val refused = runCatching { e.importDataSet(sevenZ.inputStream(), File(root, "z.db")) }.exceptionOrNull()
        assertTrue(refused is fr.lillite.partage.core.index.DataSetArchive.Unsupported)
    }

    /** RS-94: a file cut short tells it (with what was added), instead of « 0 torrents » or « Format inconnu ». */
    @Test fun rs94ATruncatedDataSetSaysSo() {
        val e = engine()
        val csv = buildString {
            appendLine("infohash;name;size_bytes")
            for (i in 50 until 3050) appendLine("${h(i)};Fichier $i;1000")
        }
        val gz = java.io.ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(csv.toByteArray()) } }.toByteArray()
        val cut = gz.copyOf(gz.size / 2)
        val failed = runCatching { e.importDataSet(cut.inputStream(), File(root, "t.db")) }.exceptionOrNull()
        assertTrue(failed!!.message!!, failed.message!!.startsWith("Import interrompu après"))
        assertTrue("les fichiers de travail sont effacés", root.listFiles()!!.none { it.name.startsWith("t.db") })
    }
}
