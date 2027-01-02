package fr.lillite.partage.core.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random

/**
 * PF-E7: the Flux in SQLite ([FeedDb]) gives the same answers as the Flux in memory ([FeedLog]) to
 * the same calls, ties included: every filter, every sort, every limit, the words searched, the
 * counts, and the changes (read, masked, favourites, purge, forgotten sources). The log of an
 * earlier version is converted without loss.
 */
class FluxPariteTest {
    @get:Rule val dir = TemporaryFolder()

    private var now = 1_766_000_000_000L
    private val clock = { now }
    private val lenient = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    private val words = listOf(
        "Matrix", "Amélie", "Été", "東京", "Café", "1080p", "720p", "x264", "FRENCH", "MULTi", "Linux", "Album", "FLAC",
        "S01E02", "Complete", "Mátrix", "Dune", "Ocean's", "naïve", "STRASSE", "straße", "ﬁ", "Ω",
    )
    private val sources = listOf("rss:a", "rss:b", "direct:dht", "direct:kad", "site:c", "rss:d")
    private val categories = listOf("", " ", "Films", "Séries", "films", "Musique", "Logiciels")

    private fun items(r: Random, n: Int): List<FeedItem> = List(n) { i ->
        // some titles and sizes repeat, so that sorts have ties and releases have several sources
        val title = (1..(1 + r.nextInt(5))).joinToString(listOf(".", " ", "_")[r.nextInt(3)]) { words[r.nextInt(words.size)] } +
            if (r.nextInt(4) == 0) "" else "-G${r.nextInt(n / 3 + 1)}"
        val hash = if (r.nextInt(3) == 0) null else "%040x".format(r.nextInt(n / 2 + 1).toLong())
        val size = listOf(-1L, 0L, 700L, 1_000_000L, r.nextInt(1 shl 30).toLong())[r.nextInt(5)]
        val seen = List(r.nextInt(3)) { sources[r.nextInt(sources.size)] }.map { FeedSeen(it, "Flux ${it.uppercase()}", now - i) }
        FeedItem(
            key = FeedItem.keyOf(title, size, infoHash = hash), network = FeedNetwork.entries[r.nextInt(FeedNetwork.entries.size)],
            title = title, size = size, published = now - r.nextInt(30) * 3_600_000L, category = categories[r.nextInt(categories.size)],
            description = if (r.nextInt(5) == 0) words[r.nextInt(words.size)] else "",
            magnet = hash?.let { "magnet:?xt=urn:btih:$it" }, infoHash = hash, seeders = r.nextInt(6) - 1, peers = r.nextInt(6) - 1,
            files = r.nextInt(4) - 1, attrs = if (r.nextInt(6) == 0) mapOf("group" to words[r.nextInt(words.size)]) else emptyMap(),
            seen = seen,
        )
    }

    private fun filters(r: Random): List<FeedFilter> {
        val texts = listOf("", "matrix", "amelie", "ete", "東京", "cafe", "-matrix", "\"matrix 1080p\"", "mat*", "1080p -french", "dune OR linux", "strasse", "fi")
        val out = mutableListOf(FeedFilter(), FeedFilter(withHidden = true))
        repeat(120) {
            out += FeedFilter(
                text = texts[r.nextInt(texts.size)],
                networks = if (r.nextInt(4) == 0) setOf(FeedNetwork.entries[r.nextInt(FeedNetwork.entries.size)]) else emptySet(),
                sources = if (r.nextInt(4) == 0) setOf(sources[r.nextInt(sources.size)]) else emptySet(),
                categories = if (r.nextInt(5) == 0) setOf(categories[r.nextInt(categories.size)]) else emptySet(),
                minSize = if (r.nextInt(6) == 0) 700 else 0,
                maxSize = if (r.nextInt(6) == 0) 1_000_000 else 0,
                since = if (r.nextInt(6) == 0) now - 2 else 0,
                unreadOnly = r.nextInt(4) == 0, favoritesOnly = r.nextInt(8) == 0, laterOnly = r.nextInt(8) == 0,
                withHidden = r.nextInt(3) == 0,
            )
        }
        return out
    }

    private fun assertSame(log: FeedBackend, db: FeedBackend, r: Random, step: String) {
        assertEquals("$step : taille", log.size, db.size)
        assertEquals("$step : tout, dans l'ordre", log.all(), db.all())
        for (f in filters(r)) {
            for (sort in FeedSort.entries) {
                val limit = listOf(Int.MAX_VALUE, 1, 40, 299)[r.nextInt(4)]
                assertEquals("$step : $f $sort $limit", log.query(f, sort, limit), db.query(f, sort, limit))
            }
        }
        for (muted in listOf(emptySet(), setOf("rss:a"), setOf("rss:a", "direct:dht", "site:c"))) {
            assertEquals("$step : badge $muted", log.unread(muted), db.unread(muted))
        }
        assertEquals("$step : par flux", log.unreadBySource(), db.unreadBySource())
        assertEquals("$step : catégories", log.categories(), db.categories())
        assertEquals("$step : complétude", log.completeness(), db.completeness())
        // the list of the screen, read by pages, by feed or not, with masked sources
        for (f in filters(r).take(12)) {
            val sort = FeedSort.entries[r.nextInt(FeedSort.entries.size)]
            val muted = if (r.nextBoolean()) emptySet() else setOf("rss:a", "site:c")
            for (bySource in listOf(false, true)) {
                val a = log.rows(f, sort, muted, bySource)
                val b = db.rows(f, sort, muted, bySource)
                assertEquals("$step : lignes $f $sort $bySource", a.items(7).toList(), b.items(7).toList())
                assertEquals(a.size, (0 until b.size).map { b.key(it) }.toSet().size)
            }
        }
        val some = log.all().shuffled(r).take(20)
        some.forEach { assertEquals("$step : get", it, db.get(it.key)) }
    }

    /** The same calls on both. */
    private fun both(log: FeedBackend, db: FeedBackend, f: (FeedBackend) -> Any?) {
        val a = f(log)
        val b = f(db)
        assertEquals(a, b)
    }

    @Test fun theBaseAnswersAsTheLog() {
        val r = Random(7)
        val log = FeedLog(File(dir.root, "journal.jsonl"), clock)
        val db = FeedDb.open(File(dir.root, "flux.jsonl"), clock)!!
        val all = items(r, 4_000)
        // in batches, some releases coming back from other sources (merged), the clock moving
        all.chunked(250).forEach { part ->
            now += 1
            val batch = part + part.shuffled(r).take(20).map { i -> i.copy(seen = listOf(FeedSeen("rss:b", "Flux B", now)), seeders = 9) }
            both(log, db) { it.add(batch) }
        }
        assertSame(log, db, r, "après l'arrivée")

        val keys = log.all().map { it.key }
        val read = keys.shuffled(r).take(900)
        both(log, db) { it.markRead(read, true) }
        val masked = keys.shuffled(r).take(300)
        both(log, db) { it.setHidden(masked, true) }
        val liked = keys.shuffled(r).take(200)
        both(log, db) { it.change(liked) { i -> i.copy(favorite = true) } }
        val later = keys.shuffled(r).take(200)
        both(log, db) { it.change(later) { i -> i.copy(later = true, files = 3) } }
        both(log, db) { it.markAllRead(FeedFilter(text = "matrix"), 0, setOf("rss:a")) }
        both(log, db) { it.markAllRead(FeedFilter(networks = setOf(FeedNetwork.TORRENT)), now - 5 * 3_600_000L, emptySet()) }
        assertSame(log, db, r, "après les changements")

        now += 20 * FeedStore.DAY_MS
        val more = items(r, 300)
        both(log, db) { it.add(more) }
        both(log, db) { it.purge(10) }
        // RS-177: the part of each source, the oldest leaving first, the same on both
        both(log, db) { it.trimSources(150) }
        both(log, db) { it.forgetSource("rss:d") }
        both(log, db) { it.remove(keys[17]) }
        assertSame(log, db, r, "après la purge")

        // a release purged comes back in the list, but is not new (no second alert)
        both(log, db) { it.add(all.take(50)) }
        both(log, db) { it.clear() }
        both(log, db) { it.add(all.take(50)) }
        assertSame(log, db, r, "après l'effacement")
    }

    @Test fun theBaseReadAgainIsTheSame() {
        val r = Random(11)
        val file = File(dir.root, "flux.jsonl")
        val first = FeedDb.open(file, clock)!!
        first.add(items(r, 2_000))
        first.markRead(first.all().map { it.key }.take(300), true)
        val before = first.all()
        val again = FeedDb.open(file, clock)!!
        assertEquals(before, again.all())
        assertEquals(before.size, again.size)
    }

    @Test fun theLogOfAnEarlierVersionIsConvertedWithoutLoss() {
        val r = Random(3)
        val file = File(dir.root, "flux.jsonl")
        // the log as an earlier version left it: items, changes appended, releases purged since
        val log = FeedLog(file, clock)
        val all = items(r, 3_000)
        log.add(all)
        log.markRead(log.all().map { it.key }.shuffled(r).take(500), true)
        log.change(log.all().map { it.key }.shuffled(r).take(100)) { it.copy(favorite = true, description = "vu") }
        now += 40 * FeedStore.DAY_MS
        log.purge(30)
        log.add(items(r, 200))
        val expected = FeedLog(file, clock).all()
        assertTrue(file.exists())

        val db = FeedDb.open(file, clock)!!
        assertEquals("chaque élément, dans l'ordre", expected, db.all())
        // the releases ever received are known: one purged that comes back is listed, not new
        val back = db.add(all.take(10))
        assertEquals(emptyList<FeedItem>(), back)
        // the log stays for an earlier version installed over this one, then goes after 7 days
        assertTrue(file.exists())
        now += 8 * FeedStore.DAY_MS
        FeedDb.open(file, clock)!!
        assertTrue("journal effacé après 7 jours", !file.exists())
    }

    @Test fun aLogWrittenAgainByAnEarlierVersionIsConvertedAgain() {
        val r = Random(5)
        val file = File(dir.root, "flux.jsonl")
        FeedLog(file, clock).add(items(r, 500))
        FeedDb.open(file, clock)!!
        // an earlier version installed over this one keeps writing its log
        Thread.sleep(1_100)
        val log = FeedLog(file, clock)
        log.add(items(r, 100))
        log.markRead(log.all().map { it.key }.take(50), true)
        val expected = FeedLog(file, clock).all()
        assertEquals(expected, FeedDb.open(file, clock)!!.all())
    }

    @Test fun aConversionCutHalfwayIsDoneAgain() {
        val r = Random(9)
        val file = File(dir.root, "flux.jsonl")
        FeedLog(file, clock).add(items(r, 1_000))
        // what a conversion cut halfway leaves: a part of a base, never put in place
        File(dir.root, "flux.db.tmp").writeText("pas une base")
        val expected = FeedLog(file, clock).all()
        assertEquals(expected, FeedDb.open(file, clock)!!.all())
        assertTrue(!File(dir.root, "flux.db.tmp").exists())
    }

    @Test fun aBackupOfTheBaseIsPutBackWithoutLoss() {
        val r = Random(13)
        val store = FeedStore(File(dir.newFolder("telephone"), "flux.jsonl"), clock)
        assertTrue(store.onDisk)
        val all = items(r, 1_500)
        store.add(all)
        store.markRead(store.all().map { it.key }.take(200))
        store.setFavorite(store.all()[7].key, true)
        now += 40 * FeedStore.DAY_MS
        store.purge(30)
        store.add(items(r, 100))
        val expected = store.all()
        // put back on a new phone: the same Flux
        val fresh = File(dir.newFolder("neuf"), "flux.jsonl")
        assertTrue(store.exportLog(fresh, Long.MAX_VALUE))
        assertEquals("chaque élément, dans l'ordre", expected, FeedStore(fresh, clock).all())
        // put back on a phone with its own Flux: merged, nothing of either lost
        val restored = File(dir.newFolder("autre"), "flux.jsonl")
        val own = FeedStore(restored, clock).also { it.add(items(r, 50)) }.all()
        assertTrue(store.exportLog(restored, Long.MAX_VALUE))
        val back = FeedStore(restored, clock)
        assertTrue(back.onDisk)
        val byKey = back.all().associateBy { it.key }
        val ownKeys = own.map { it.key }.toSet()
        // an item only in the backup comes back as it was; one on both sides is merged (FluxPariteTest above)
        expected.filter { it.key !in ownKeys }.forEach { assertEquals(it, byKey[it.key]) }
        assertEquals(expected.map { it.key }.toSet() + ownKeys, byKey.keys)
        // the releases purged before the backup are still known: listed again, never new
        assertEquals(emptyList<FeedItem>(), back.add(all.take(10)))
    }

    @Test fun aBackupTooBigLeavesNothing() {
        val store = FeedStore(File(dir.newFolder("telephone"), "flux.jsonl"), clock)
        store.add(items(Random(17), 300))
        val out = File(dir.newFolder("sauvegarde"), "flux.jsonl")
        assertTrue(!store.exportLog(out, 1_000))
        assertTrue(!out.exists())
        assertTrue(!File(out.path + FeedStore.KNOWN_SUFFIX).exists())
    }

    @Test fun aLogWrittenAgainIsMergedAndTheBaseKeepsWhatCameSince() {
        val r = Random(19)
        val file = File(dir.root, "flux.jsonl")
        FeedLog(file, clock).add(items(r, 400))
        val first = FeedStore(file, clock)
        // received by this version after the conversion
        val since = items(r, 120)
        first.add(since)
        first.markRead(since.take(30).map { it.key })
        // an earlier version installed over this one: adds to its log and changes some items
        Thread.sleep(1_100)
        val was = file.length()
        val older = FeedLog(file, clock)
        val its = items(r, 80)
        older.add(its)
        val marked = older.all().take(10).map { it.key }
        older.markRead(marked, true)
        val olderState = FeedLog(file, clock).all().associateBy { it.key }
        val ours = first.all().associateBy { it.key }
        val merged = FeedStore(file, clock).all().associateBy { it.key }
        val written = String(file.readBytes().copyOfRange(was.toInt(), file.length().toInt())).lines().filter { it.isNotBlank() }
            .map { lenient.decodeFromString(FeedItem.serializer(), it).key }.toSet()
        assertTrue(written.containsAll(marked))
        assertEquals("rien perdu, ni d'un côté ni de l'autre", ours.keys + olderState.keys, merged.keys)
        for ((key, m) in merged) {
            val a = ours[key]
            val b = olderState[key]?.takeIf { key in written }
            when {
                b == null -> assertEquals("gardé par la base", a, m)

                a == null -> assertEquals("écrit par la version précédente", b, m)

                else -> {
                    // on both sides: nothing of either lost
                    assertEquals(a.read || b.read, m.read)
                    assertEquals(a.favorite || b.favorite, m.favorite)
                    assertEquals(minOf(a.received, b.received), m.received)
                    assertEquals((a.seen + b.seen).map { it.sourceId }.toSet(), m.seen.map { it.sourceId }.toSet())
                }
            }
        }
    }

    @Test fun aMergeKeepsWhatTheBaseKnewOfAnItem() {
        val file = File(dir.root, "flux.jsonl")
        val store = FeedStore(file, clock)
        val item = items(Random(41), 1).single()
        store.add(listOf(item.copy(seen = listOf(FeedSeen("rss:a", "A", now)))))
        store.setFavorite(item.key, true)
        store.markRead(listOf(item.key))
        val first = store.get(item.key)!!
        // the same release came again while the base did not open: from another feed, later
        now += 3_600_000L
        FeedLog(FeedDb.fallbackOf(file), clock).add(listOf(item.copy(seen = listOf(FeedSeen("rss:b", "B", now)))))
        val back = FeedStore(file, clock).get(item.key)!!
        assertTrue(back.favorite && back.read)
        assertEquals(first.received, back.received)
        assertEquals(setOf("rss:a", "rss:b"), back.seen.map { it.sourceId }.toSet())
    }

    @Test fun aLogOnlyTouchedIsNotMergedAgain() {
        val file = File(dir.root, "flux.jsonl")
        FeedLog(file, clock).add(items(Random(43), 50))
        val store = FeedStore(file, clock)
        val key = store.all()[3].key
        store.markRead(listOf(key))
        store.markRead(listOf(key), false)
        val before = store.all()
        assertTrue(file.setLastModified(file.lastModified() + 5_000))
        assertEquals(before, FeedStore(file, clock).all())
    }

    @Test fun aBaseThatDoesNotOpenIsKeptAndWhatComesGoesElsewhere() {
        val file = File(dir.root, "flux.jsonl")
        val base = FeedDb.baseOf(file)
        // ni abîmée ni absente : elle ne s'ouvre pas pour l'instant (PN-6 répare une base abîmée)
        assertTrue(base.mkdirs())
        val store = FeedStore(file, clock)
        assertTrue(!store.onDisk)
        store.add(items(Random(23), 40))
        assertEquals("la base n'est pas touchée", true, base.isDirectory)
        assertTrue("l'ancien journal n'est pas écrit", !file.exists())
        assertTrue(FeedDb.fallbackOf(file).exists())
    }

    @Test fun theFallbackLogIsMergedAtTheNextStart() {
        val r = Random(29)
        val file = File(dir.root, "flux.jsonl")
        val store = FeedStore(file, clock)
        store.add(items(r, 200))
        val inBase = store.all()
        // what came while the base did not open
        val fallback = FeedLog(FeedDb.fallbackOf(file), clock)
        fallback.add(items(r, 60))
        val meanwhile = fallback.all()
        val back = FeedStore(file, clock).all().associateBy { it.key }
        (inBase + meanwhile).forEach { assertTrue(it.key in back) }
        val inBaseKeys = inBase.map { it.key }.toSet()
        meanwhile.filter { it.key !in inBaseKeys }.forEach { assertEquals(it, back[it.key]) }
        assertTrue("journal de repli effacé", !FeedDb.fallbackOf(file).exists())
    }

    @Test fun theValuesWorkedOutOfAnItemAreRebuiltWhenOlder() {
        val r = Random(31)
        val file = File(dir.root, "flux.jsonl")
        val store = FeedStore(file, clock)
        store.add(items(r, 500))
        val f = FeedFilter(text = "matrix")
        val expected = store.query(f, FeedSort.NAME, Int.MAX_VALUE)
        assertTrue(expected.isNotEmpty())
        // a base written by a version that worked them out otherwise
        val raw = androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(FeedDb.baseOf(file).path)
        raw.prepare("UPDATE items SET search = '', title_key = x''").use { it.step() }
        raw.prepare("PRAGMA user_version = 0").use { it.step() }
        raw.close()
        assertEquals(expected, FeedStore(file, clock).query(f, FeedSort.NAME, Int.MAX_VALUE))
    }

    @Test fun aFailedFirstConversionLeavesNothingAndIsNotTriedAgainAtOnce() {
        val file = File(dir.root, "flux.jsonl")
        FeedLog(file, clock).add(items(Random(37), 100))
        // a line the base cannot take would make the check fail: here, the base is made impossible
        val base = FeedDb.baseOf(file)
        File(base.path + ".tmp").mkdirs()
        File(base.path + ".tmp", "x").writeText("un dossier à la place de la base")
        val store = FeedStore(file, clock)
        assertTrue(!store.onDisk)
        assertTrue(!base.exists())
        assertTrue(File(base.path + ".echec").exists())
        assertEquals(FeedLog(file, clock).size, store.size)
    }
}
