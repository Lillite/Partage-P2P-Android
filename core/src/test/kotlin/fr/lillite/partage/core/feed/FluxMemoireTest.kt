package fr.lillite.partage.core.feed

import fr.lillite.partage.core.normalize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * PF-E6: a Flux of 180 000 items, as on the maintainer's phone (181 406 kept), is read and used in
 * a memory limit. Before, each item took about 1 KB in memory: the Flux alone filled the 256 MB of
 * the app, the garbage collector ran in a loop (the screen stuttered) and the app ended out of memory.
 */
class FluxMemoireTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun aFluxOf180000ItemsFitsInALimitedMemory() {
        val file = File(dir.root, "flux.jsonl")
        FluxMemoireSonde.write(file, ITEMS)
        // a Java machine of its own, with a heap of [LIMIT_MB]: the Flux read again from the disk and used
        val java = File(System.getProperty("java.home"), "bin/java").path
        val log = File(dir.root, "sonde.txt")
        // one garbage collector whatever the machine's processors, the output in a file (read once it ended)
        val p = ProcessBuilder(
            java, "-Xmx${LIMIT_MB}m", "-XX:+UseSerialGC", "-cp", System.getProperty("java.class.path"), FluxMemoireSonde::class.java.name, file.path,
        ).redirectErrorStream(true).redirectOutput(log).start()
        val ended = p.waitFor(10, TimeUnit.MINUTES)
        if (!ended) p.destroyForcibly()
        val out = log.readText()
        assertTrue("sonde trop longue :\n$out", ended)
        assertEquals("limite $LIMIT_MB Mo :\n$out", 0, p.exitValue())
        assertTrue(out, out.contains("lus $ITEMS"))
    }

    @Test fun theSameItemsComeBackFromTheDisk() {
        val file = File(dir.root, "flux.jsonl")
        val written = FluxMemoireSonde.write(file, 2_000)
        val read = FeedStore(file).all()
        assertEquals(2_000, read.size)
        // the items as they were made (but the time the Flux received them), not as an other reading kept them
        val asMade = read.associateBy { it.key }
        assertEquals(2_000, written.size)
        for (w in written) assertEquals(w.copy(received = asMade.getValue(w.key).received), asMade[w.key])
        // the texts the items repeat are one copy, the items themselves are the same
        assertTrue(read.zipWithNext().all { (a, b) -> a.seen[0].sourceName === b.seen[0].sourceName })
    }

    @Test fun theFirstItemsAskedAreThoseOfTheWholeSort() {
        val file = File(dir.root, "flux.jsonl")
        FluxMemoireSonde.write(file, 3_000)
        val store = FeedStore(file)
        for (sort in FeedSort.entries) {
            val all = store.query(sort = sort)
            for (limit in listOf(1, 40, 299)) assertEquals("$sort $limit", all.take(limit), store.query(sort = sort, limit = limit))
        }
        val words = FeedFilter(text = "matrix")
        assertEquals(store.query(words).take(40), store.query(words, limit = 40))
    }

    @Test fun aSearchFindsTheSameItemsWithAccentsAndAfterAChange() {
        val file = File(dir.root, "flux.jsonl")
        val store = FeedStore(file)
        val titles = listOf("Amélie.Poulain.1080p", "AMELIE.2001", "Été.Indien", "東京.Story", "The.Matrix", "Café.Society", "Mátrix.Reloaded")
        store.add(titles.mapIndexed { i, t -> FeedItem(FeedItem.keyOf(t, i.toLong()), FeedNetwork.entries.first(), t, published = i.toLong()) })
        val expected = { text: String ->
            val expr = FeedSearch.parse(text)
            store.all().filter { FeedSearch.matches(expr, it) }.map { it.title }.toSet()
        }
        for (text in listOf("amelie", "été", "東京", "matrix", "cafe", "-amelie")) {
            assertEquals(text, expected(text), store.query(FeedFilter(text = text)).map { it.title }.toSet())
            // a second time, with the texts kept for the search
            assertEquals(text, expected(text), store.query(FeedFilter(text = text)).map { it.title }.toSet())
        }
        // an item changed: its new state is searched, never the text kept for the old one
        val amelie = store.all().first { it.title.startsWith("Amélie") }
        store.change(listOf(amelie.key)) { it.copy(title = "Rien.à.voir") }
        assertEquals(setOf("AMELIE.2001"), store.query(FeedFilter(text = "amelie")).map { it.title }.toSet())
        assertEquals(setOf("Rien.à.voir"), store.query(FeedFilter(text = "rien a voir")).map { it.title }.toSet())
    }

    @Test fun theFastNormalizationGivesTheSameText() {
        val slow = { s: String ->
            java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        }
        val r = java.util.Random(5)
        val alphabet = "aZ09 ._-[]()\t\n\u0000~!é"
        repeat(20_000) {
            val s = String(CharArray(r.nextInt(30)) { alphabet[r.nextInt(if (it % 7 == 0) alphabet.length else alphabet.length - 1)] })
            assertEquals("« $s »", slow(s), normalize(s))
        }
        for (s in listOf("", " ", "The.Matrix.1999.1080p", "  --A__b--  ", "Amélie Poulain", "ÉTÉ", "x264-GRP", "ﬁ ligature")) assertEquals(s, slow(s), normalize(s))
    }

    @Test fun theCountsPerFeedAndTheBadgeAreTheSameAsBefore() {
        val file = File(dir.root, "flux.jsonl")
        val store = FeedStore(file)
        val seen = { id: String -> FeedSeen(id, "Flux $id", 1) }
        store.add(
            listOf(
                FeedItem("a", FeedNetwork.entries.first(), "A", published = 1, seen = listOf(seen("x"), seen("y"), seen("x"))),
                FeedItem("b", FeedNetwork.entries.first(), "B", published = 2, seen = listOf(seen("y"))),
                FeedItem("c", FeedNetwork.entries.first(), "C", published = 3),
                FeedItem("d", FeedNetwork.entries.first(), "D", published = 4, seen = listOf(seen("z")), read = true),
            ),
        )
        assertEquals(mapOf("x" to 1, "y" to 2), store.unreadBySource())
        assertEquals(3, store.unread())
        // an item only from masked feeds is out of the badge; one without a feed stays
        assertEquals(2, store.unread(setOf("y")))
        assertEquals(3, store.unread(setOf("z")))
    }

    companion object {
        const val ITEMS = 180_000

        /** The heap of the probe: the 180 000 items took about 181 MB before, 126 MB after (measured on the JVM). */
        const val LIMIT_MB = 160
    }
}

/** PF-E6: writes a Flux like the live feed's (DHT names, magnets), and reads and uses it in its own Java machine. */
object FluxMemoireSonde {
    private val words = listOf(
        "The", "Matrix", "Reloaded", "1080p", "BluRay", "x264", "FRENCH", "MULTi", "WEB-DL", "720p", "HEVC", "AAC", "DTS",
        "Saison", "S01E02", "Complete", "VOSTFR", "2160p", "HDR", "Remux", "Linux", "ISO", "Album", "FLAC",
    )

    /** Up to this many, the items made are given back (to compare them with those read). */
    private const val KEPT_MADE = 10_000

    fun write(file: File, n: Int): List<FeedItem> {
        val r = java.util.Random(1)
        val made = ArrayList<FeedItem>(n)
        val store = FeedStore(file)
        val batch = ArrayList<FeedItem>()
        for (i in 0 until n) {
            val title = (1..(5 + r.nextInt(6))).joinToString(".") { words[r.nextInt(words.size)] } + "-GRP$i"
            val h = "%040x".format(i.toLong() * 7919)
            batch += FeedItem(
                key = FeedItem.keyOf(title, 1000L + i, infoHash = h), network = FeedNetwork.entries.first(), title = title,
                size = r.nextInt(1 shl 30).toLong(), published = 1_766_000_000_000 + i * 1000L,
                magnet = "magnet:?xt=urn:btih:$h&dn=" + java.net.URLEncoder.encode(title, "UTF-8"), infoHash = h, seeders = r.nextInt(100),
                seen = listOf(FeedSeen("direct:dht", "En direct : DHT", 1_766_000_000_000 + i * 1000L, null)),
            )
            if (n <= KEPT_MADE) made += batch.last()
            if (batch.size == 5_000) {
                store.add(batch)
                batch.clear()
            }
        }
        store.add(batch)
        return made
    }

    @JvmStatic fun main(args: Array<String>) {
        val store = FeedStore(File(args[0]))
        // what the app does with it: the list sorted, the badge, the counts per feed, a search, the widget
        val all = store.query()
        val unread = store.unread(setOf("ailleurs"))
        val perFeed = store.unreadBySource()
        val found = store.query(FeedFilter(text = "matrix 1080p"))
        val widget = store.query(limit = 40)
        val categories = store.categories()
        println("lus ${all.size} · non lus $unread · flux ${perFeed.size} · trouvés ${found.size} · widget ${widget.size} · catégories ${categories.size}")
    }
}
