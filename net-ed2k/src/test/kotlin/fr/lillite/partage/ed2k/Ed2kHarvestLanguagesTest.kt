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

    @Test fun rs167TheTableHas35LanguagesAndEveryWordIsAKadKeywordAndEveryMarkIsNormalised() {
        assertEquals(35, table.size)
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

    @Test fun rs168EveryLanguageIsAskedInATurnOneWordInThreeOverTheWholeTurn() {
        val w = HarvestWords({ (1..200).map { "mot$it" } }, 2026)
        val turn = w.turn()
        table.forEach { l -> assertTrue(l.code, turn.any { t -> l.ask.any { it.lowercase() == t } }) }
        val fromTable = table.flatMap { l -> l.ask.map { it.lowercase() } }.toSet()
        // every third word is a language word, past the first round of the 35 languages too
        (0 until 60).forEach { i -> assertTrue("${i * 3 + 2} ${turn[i * 3 + 2]}", turn[i * 3 + 2] in fromTable) }
        assertEquals(4, turn.take(6).count { it.startsWith("mot") })
        // never the same word twice in a turn
        assertEquals(turn.size, turn.toSet().size)
    }

    @Test fun rs168AShortTurnStillHasEveryLanguage() {
        val w = HarvestWords({ listOf("aaa") }, 2026).apply { varied = false }
        val turn = w.turn()
        table.forEach { l -> assertTrue(l.code, turn.any { t -> l.ask.any { it.lowercase() == t } || t in HarvestWords.FIXED }) }
    }

    @Test fun rs168EachTurnTakesTheNextWordOfEachLanguageAndSkipsTheWordsAlreadyInTheTurn() {
        // 40 languages of 3 words, more than the turn has places: each comes once a turn, with its next word
        val many = (0 until 40).map { n -> fr.lillite.partage.core.lang.HarvestLanguage("l$n", ask = listOf("l${n}a", "l${n}b", "l${n}c")) }
        val w = HarvestWords({ listOf("aaa") }, 2026, languages = many).apply { varied = false }
        val first = w.turn()
        val second = w.turn()
        many.forEach { l ->
            assertEquals(l.code, 1, first.count { it.startsWith(l.code) && it.length == l.code.length + 1 })
            assertTrue(l.code, "${l.code}a" in first && "${l.code}b" in second)
        }
        // a word of the table already in the turn (« german » is a fixed word) is not asked a second time
        val de = listOf(fr.lillite.partage.core.lang.HarvestLanguage("de", ask = listOf("german", "deutsch")))
        val t = HarvestWords({ listOf("aaa") }, 2026, languages = de).turn()
        assertEquals(1, t.count { it == "german" })
        assertEquals(1, t.count { it == "deutsch" })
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
        fun searchesIn10Minutes(tour: Boolean): Triple<Int, Int, Int> {
            var now = 0L
            val asked = mutableListOf<String>()
            val tcp = mutableListOf<String>()
            val udp = mutableListOf<String>()
            val h = Ed2kHarvest(
                config = { HarvestConfig(languageTour = tour) },
                words = HarvestWords({ listOf("aaa", "bbb") }, 2026),
                kadSearch = { word ->
                    asked += word
                    emptyList()
                },
                notesName = { _, _ -> null },
                serverSearch = { word ->
                    tcp += word
                    emptyList()
                },
                globalSearch = { word ->
                    udp += word
                    emptyList()
                },
                serverMessages = { emptyList() },
                connectedServer = { "1.2.3.4:4661" },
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
            return Triple(asked.size, tcp.size, udp.size)
        }
        val (kad, tcp, udp) = searchesIn10Minutes(true)
        assertEquals(searchesIn10Minutes(false), Triple(kad, tcp, udp))
        // eMule's limits: 3 Kad keyword searches a minute, one TCP search a minute, one UDP round in 3 min
        assertTrue(kad <= 10 * 3 && tcp <= 10 && udp <= 4)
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
        val w = HarvestWords({ listOf("plain") }, 2026, balanced = {
            shares += it
            listOf("balanced")
        })
        w.languageTour = false
        assertEquals("balanced", w.next())
        assertEquals(listOf(HarvestWords.LANGUAGE_SHARE), shares)
        val off = HarvestWords({ listOf("plain") }, 2026, balanced = { listOf("balanced") }).apply {
            languageTour = false
            languageBrake = false
        }
        assertEquals("plain", off.next())
    }

    @Test fun rs169ChineseJapaneseAndKoreanWordsOfTwoLettersAreKadKeywordsToo() {
        // 电影 is 6 bytes: a Kad keyword (3 bytes at least), no longer left out as « shorter than 3 letters »
        listOf("电影", "映画", "영화").forEach { assertTrue(it, it in weightedWords((1..10).map { n -> "$it $n" }, 1.0, 5)) }
        // but not the short words of the other alphabets, nor one CJK letter (« на », « の », « là »: they say nothing)
        listOf("ab", "на", "το", "في", "の", "的", "là").forEach { assertTrue(it, it !in weightedWords((1..10).map { n -> "$it $n" }, 1.0, 5)) }
    }

    @Test fun rs161TheLanguageOfANameFromItsLettersThenItsWords() {
        val cases = mapOf(
            "流浪地球2" to "zh", "君の名は" to "ja", "기생충" to "ko", "Брат 2" to "ru", "Тіні забутих предків" to "uk",
            "ταινία" to "el", "ภาพยนตร์" to "th", "फिल्म" to "hi", "தமிழ் படம்" to "ta", "فيلم عربي" to "ar", "فیلم دوبله" to "fa",
            "סרט ישראלי" to "he", "Film.FRENCH.720p" to "fr", "Der.Film.German.DL" to "de", "Pelicula Castellano" to "es",
            "Serie.Dublado.1080p" to "pt", "Film Lektor PL" to "pl", "Dizi Turkce Dublaj" to "tr",
            "Film Hrvatski Prijevod" to "hr", "Filem Sarikata Melayu" to "ms", "Film Srpski Titlovi" to "sr",
        )
        cases.forEach { (name, code) -> assertEquals(name, code, HarvestLanguages.languageOf(name)) }
        assertNull(HarvestLanguages.languageOf("Matrix 1999 1080p"))
        // words that say nothing of a language are not marks
        listOf("WWE.Raw.2024", "Dual Audio 1080p", "Spa Music").forEach { assertNull(it, HarvestLanguages.languageOf(it)) }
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
