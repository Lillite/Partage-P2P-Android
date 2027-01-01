package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.index.Ed2kStore
import fr.lillite.partage.core.lang.HarvestLanguages
import fr.lillite.partage.core.normalize
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-167 to RS-170: every language in the eMule harvest, without more searches. */
class Ed2kHarvestLanguagesTest {
    private val table = HarvestLanguages.ALL

    private fun HarvestWords.turn(): List<String> {
        val first = next()
        val out = mutableListOf(first)
        while (waiting > 0) out += next()
        return out
    }

    @Test fun rs167TheTableHas33LanguagesAndEveryWordIsAKadKeywordAndEveryMarkIsNormalised() {
        assertEquals(33, table.size)
        assertEquals(table.size, table.map { it.code }.toSet().size)
        table.forEach { l ->
            assertTrue(l.code, l.ask.isNotEmpty() && l.marks.isNotEmpty())
            l.ask.forEach { assertTrue("${l.code} $it", it.toByteArray(Charsets.UTF_8).size >= HarvestWords.MIN_BYTES) }
            l.marks.forEach { assertEquals("${l.code} $it", normalize(it), it) }
        }
        listOf("fr", "en", "de", "es", "it", "pt", "ru", "pl", "tr", "ar", "zh", "ja", "ko", "hi", "th").forEach { code ->
            assertTrue(code, table.any { it.code == code })
        }
    }

    @Test fun rs168EveryLanguageIsAskedInATurnOneWordInThreeFirst() {
        val w = HarvestWords({ (1..200).map { "mot$it" } }, 2026)
        val turn = w.turn()
        table.forEach { l -> assertTrue(l.code, turn.any { t -> l.ask.any { it.lowercase() == t } }) }
        // in the first words of the turn, every third one is a language word
        val fromTable = table.flatMap { l -> l.ask.map { it.lowercase() } }.toSet()
        (0 until table.size).forEach { i -> assertTrue(turn[i * 3 + 2], turn[i * 3 + 2] in fromTable) }
        assertTrue(turn.take(6).count { it.startsWith("mot") } == 4)
    }

    @Test fun rs168EachTurnTakesTheNextWordOfEachLanguage() {
        val w = HarvestWords({ listOf("aaa") }, 2026)
        val de = table.first { it.code == "de" }.ask.filter { it !in HarvestWords.FIXED }
        val first = w.turn().filter { it in de }
        val second = w.turn().filter { it in de }
        assertEquals(1, first.size)
        assertEquals(1, second.size)
        assertTrue(first != second)
    }

    @Test fun rs168OffAsksNoWordOfTheTable() {
        val w = HarvestWords({ listOf("aaa") }, 2026).apply { languageTour = false }
        val fromTable = table.flatMap { l -> l.ask.map { it.lowercase() } }.toSet() - HarvestWords.FIXED.toSet()
        assertTrue(w.turn().none { it in fromTable })
    }

    @Test fun rs168AForgottenWordOfTheTableIsNeverAsked() {
        val w = HarvestWords({ listOf("aaa") }, 2026)
        w.forget(setOf("staffel", "deutsch", "hoerbuch", "komplett"))
        repeat(3) { assertTrue(w.turn().none { it in setOf("staffel", "deutsch", "hoerbuch", "komplett") }) }
    }

    @Test fun rs168TheHarvestKeepsItsPaceWithTheLanguageTour() {
        fun searchesIn10Minutes(tour: Boolean): Int {
            var now = 0L
            val asked = mutableListOf<String>()
            val h = Ed2kHarvest(
                config = { HarvestConfig(servers = false, languageTour = tour) },
                words = HarvestWords({ listOf("aaa", "bbb") }, 2026),
                kadSearch = { word -> asked += word; emptyList() },
                notesName = { _, _ -> null },
                serverSearch = { emptyList() },
                globalSearch = { emptyList() },
                serverMessages = { emptyList() },
                connectedServer = { null },
                onKad = {},
                onServer = {},
                pace = HarvestPace { now },
                clock = { now },
            )
            runBlocking {
                while (now < 10 * 60_000L) {
                    h.step()
                    now += Ed2kHarvest.TICK_MS
                }
            }
            return asked.size
        }
        assertEquals(searchesIn10Minutes(false), searchesIn10Minutes(true))
    }

    @Test fun rs169TheUsersOwnLanguageNoLongerFillsTheList() {
        // 900 answers in French (56 %), 700 unmarked ones: « amour » ahead without the brake, behind with it
        val names = (1..900).map { "amour french $it" } + (1..700).map { "concert live $it" }
        val plain = weightedWords(names, 1.0, 10)
        val braked = weightedWords(names, HarvestWords.LANGUAGE_SHARE, 10)
        assertTrue(plain.indexOf("amour") < plain.indexOf("concert"))
        assertTrue(braked.indexOf("concert") < braked.indexOf("amour"))
        // a language under the share keeps its weight
        val few = (1..300).map { "amour french $it" } + (1..500).map { "concert live $it" }
        assertEquals(weightedWords(few, 1.0, 10), weightedWords(few, HarvestWords.LANGUAGE_SHARE, 10))
    }

    @Test fun rs169TheBrakeAsksTheBalancedListAndOffTheFrequentOne() {
        val shares = mutableListOf<Double>()
        val w = HarvestWords({ listOf("plain") }, 2026, balanced = { shares += it; listOf("balanced") })
        w.languageTour = false
        assertEquals("balanced", w.next())
        assertEquals(listOf(HarvestWords.LANGUAGE_SHARE), shares)
        val off = HarvestWords({ listOf("plain") }, 2026, balanced = { listOf("balanced") }).apply {
            languageTour = false
            languageBrake = false
        }
        assertEquals("plain", off.next())
    }

    @Test fun rs169ChineseWordsOfTwoLettersAreKadKeywordsToo() {
        // 电影 is 6 bytes: a Kad keyword (3 bytes at least), no longer left out as « shorter than 3 letters »
        assertTrue("电影" in weightedWords((1..10).map { "电影 $it" }, 1.0, 5))
        assertTrue("ab" !in weightedWords((1..10).map { "ab $it" }, 1.0, 5))
    }

    @Test fun rs161TheLanguageOfANameFromItsLettersThenItsWords() {
        val cases = mapOf(
            "流浪地球2" to "zh", "君の名は" to "ja", "기생충" to "ko", "Брат 2" to "ru", "Тіні забутих предків" to "uk",
            "ταινία" to "el", "ภาพยนตร์" to "th", "फिल्म" to "hi", "தமிழ் படம்" to "ta", "فيلم عربي" to "ar", "فیلم دوبله" to "fa",
            "סרט ישראלי" to "he", "Film.FRENCH.720p" to "fr", "Der.Film.German.DL" to "de", "Pelicula Castellano" to "es",
            "Serie.Dublado.1080p" to "pt", "Film Lektor PL" to "pl", "Dizi Turkce Dublaj" to "tr",
        )
        cases.forEach { (name, code) -> assertEquals(name, code, HarvestLanguages.languageOf(name)) }
        assertNull(HarvestLanguages.languageOf("Matrix 1999 1080p"))
        // the index keeps names accent-free: the language is still told
        assertEquals("uk", HarvestLanguages.languageOf(Ed2kStore.normOf("Тіні забутих предків")))
        assertEquals("ja", HarvestLanguages.languageOf(Ed2kStore.normOf("ガンダム")))
    }

    @Test fun rs170TheLanguagesOfTheIndexAndOfTheDay() {
        val idx = Ed2kIndex(File(Files.createTempDirectory("rs170").toFile(), "index-emule.tsv"))
        val hit = { name: String, n: Int ->
            "%032x".format(n).let { md4 -> SearchHit(title = name, size = 1_000, link = "ed2k://|file|x|1000|$md4|/", network = NetworkId.ED2K, origin = "t", id = ContentId.Ed2kHash(md4)) }
        }
        (1..6).forEach { idx.harvested(hit("Film $it FRENCH.avi", it), Ed2kStore.Origin.KAD) }
        (7..9).forEach { idx.harvested(hit("Фильм $it.avi", it), Ed2kStore.Origin.SERVER) }
        idx.harvested(hit("Concert 10.mp3", 10), Ed2kStore.Origin.SERVER)
        val now = System.currentTimeMillis()
        val l = idx.languages(now)!!
        assertEquals(10, l.indexRead)
        assertEquals(listOf("fr" to 6, "ru" to 3, "" to 1), l.index)
        assertEquals(l.index, l.day)
        // read again only after 3 min
        idx.harvested(hit("Фильм 11.avi", 11), Ed2kStore.Origin.SERVER)
        assertEquals(10, idx.languages(now + 1_000)!!.indexRead)
        val later = idx.languages(now + 4 * 60_000L)!!
        assertEquals(11, later.indexRead)
        // a day later, nothing came in the day
        assertEquals(0, idx.languages(now + 25 * 3_600_000L)!!.dayRead)
    }

    @Test fun rs170NothingWhenTheIndexIsOff() {
        val idx = Ed2kIndex(File(Files.createTempDirectory("rs170off").toFile(), "index-emule.tsv")).apply { enabled = false }
        assertNull(idx.languages())
    }
}
