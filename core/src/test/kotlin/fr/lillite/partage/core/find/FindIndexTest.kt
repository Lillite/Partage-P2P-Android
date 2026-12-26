package fr.lillite.partage.core.find

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Cahier OA, lot 4: the engine of the universal search (OA-32, OA-33, OA-35). */
class FindIndexTest {
    @get:Rule val tmp = TemporaryFolder()

    private val port = FindEntry("emule:tcpPort", FindKind.SETTING, "Port TCP", listOf("eMule", "Réglages", "Connexion", "Ports"), "Reçu par les autres clients")
    private val vpn = FindEntry("vpn", FindKind.PAGE, "VPN et coupure", listOf("Réglages", "Protection"))
    private val rates = FindEntry("rates", FindKind.SETTING, "Limite de réception en Wi-Fi", listOf("eMule", "Réglages", "Débits"))
    private val lowId = FindEntry("lowid", FindKind.SETTING, "Pare-feu IPv6", listOf("Tous les réseaux"))
    private val film = FindEntry("t:1", FindKind.TRANSFER, "Un film.mkv", listOf("BitTorrent"), "45 %")
    private val synonyms = FindSynonyms.parse(
        """
        # comment
        port, nat, upnp
        vpn, tunnel
        limite, débit, vitesse, speed
        id basse, pare-feu, low id
        """.trimIndent(),
    )
    private val index = FindIndex.EMPTY.withSynonyms(synonyms)
        .withPart("settings", listOf(port, rates, lowId))
        .withPart("pages", listOf(vpn))
        .withPart("transfers", listOf(film))

    private fun ids(q: String, groups: Set<FindGroup> = emptySet()) = index.search(q, groups).map { it.entry.id }

    @Test fun oa32AccentsCasePluralsAndWordsInAnyOrder() {
        assertEquals(listOf("emule:tcpPort"), ids("PORTS tcp"))
        assertEquals(listOf("emule:tcpPort"), ids("tcp port"))
        assertEquals(listOf("rates"), ids("reception wifi"))
        assertEquals(listOf("rates"), ids("Réception Wi-Fi"))
        // a word typed in part, as the user types
        assertEquals(listOf("emule:tcpPort"), ids("port tc"))
        // every word must be found
        assertTrue(ids("port inexistant").isEmpty())
    }

    @Test fun oa32OneLetterWrongPerWord() {
        assertEquals(listOf("rates"), ids("recpetion"))
        assertEquals(listOf("rates"), ids("receptiom wifi"))
        assertEquals(listOf("rates"), ids("rception"))
        // two letters wrong: not found
        assertTrue(ids("recpetiom").isEmpty())
        // a letter wrong in the start of a longer word is not a typo (« port » is not « prot|ection »)
        assertEquals(listOf("emule:tcpPort"), ids("port"))
        // a short word must be right (vpn, tcp…)
        assertTrue(ids("vpm").isEmpty())
        assertTrue(FindText.oneEdit("connexion", "conexion"))
        assertTrue(FindText.oneEdit("connexion", "connxeion"))
        assertFalse(FindText.oneEdit("connexion", "conneion x"))
    }

    @Test fun oa32SynonymsInFrenchAndEnglish() {
        assertEquals(listOf("emule:tcpPort"), ids("nat"))
        assertEquals(listOf("emule:tcpPort"), ids("UPnP tcp"))
        assertEquals(listOf("vpn"), ids("tunnel"))
        assertEquals(listOf("rates"), ids("vitesse wifi"))
        assertEquals(listOf("rates"), ids("speed"))
        // a member of several words
        assertEquals(listOf("lowid"), ids("id basse"))
        assertEquals(listOf("lowid"), ids("low id"))
        // the word typed ranks above its synonym
        val both = FindIndex.EMPTY.withSynonyms(synonyms).withPart("p", listOf(
            FindEntry("a", FindKind.SETTING, "Vitesse"), FindEntry("b", FindKind.SETTING, "Limite"),
        ))
        assertEquals(listOf("b", "a"), both.search("limite").map { it.entry.id })
    }

    @Test fun oa32AFileIsFoundByAPieceInTheMiddleOfItsName() {
        val index = FindIndex.EMPTY.withPart("p", listOf(
            FindEntry("f", FindKind.FILE, "Show.S01E02.mkv"),
            FindEntry("s", FindKind.SETTING, "Débit maximal"),
        ))
        assertEquals(listOf("f"), index.search("e02").map { it.entry.id })
        // not for a setting or a page: « bit » does not find « Débit »
        assertTrue(index.search("bit").isEmpty())
    }

    @Test fun oa33RecentSearchesInTheirOwnFile() {
        val f = java.io.File(tmp.root, "recherches-partout.txt")
        val list = FindRecentList(f)
        list.add("port")
        list.add("vpn\nlimite")
        assertEquals(listOf("vpn limite", "port"), FindRecentList(f).items.value)
        list.clear()
        assertTrue(FindRecentList(f).items.value.isEmpty())
    }

    @Test fun oa33GroupedPagesAndSettingsFirstAndFiltered() {
        val all = FindIndex.EMPTY.withPart("x", listOf(
            FindEntry("t", FindKind.TRANSFER, "Réseau lent.iso"),
            FindEntry("s", FindKind.SETTING, "Réseau utilisé"),
            FindEntry("h", FindKind.GLOSSARY, "Réseau"),
            FindEntry("p", FindKind.PAGE, "Tous les réseaux"),
        ))
        assertEquals(listOf("p", "s", "t", "h"), all.search("reseau").map { it.entry.id })
        assertEquals(listOf("t"), all.search("reseau", setOf(FindGroup.TRANSFERS)).map { it.entry.id })
        assertEquals(listOf("p", "h"), all.search("reseau", setOf(FindGroup.PAGES, FindGroup.HELP)).map { it.entry.id })
        // a word of the title before a word of the place
        val ranked = FindIndex.EMPTY.withPart("x", listOf(
            FindEntry("place", FindKind.SETTING, "Port TCP", listOf("Connexion")),
            FindEntry("title", FindKind.SETTING, "Connexion avancée"),
        ))
        assertEquals(listOf("title", "place"), ranked.search("connexion").map { it.entry.id })
    }

    @Test fun oa33RecentSearchesNewestFirstWithoutRepeats() {
        var r = emptyList<String>()
        r = FindRecent.add(r, "port")
        r = FindRecent.add(r, "vpn")
        r = FindRecent.add(r, " Port ")
        assertEquals(listOf("Port", "vpn"), r)
        assertEquals(r, FindRecent.add(r, "  "))
        repeat(20) { r = FindRecent.add(r, "mot $it") }
        assertEquals(FindRecent.MAX, r.size)
        assertEquals("mot 19", r.first())
    }

    @Test fun oa35PartsAreReplacedAlone() {
        val next = index.withPart("transfers", listOf(FindEntry("t:2", FindKind.TRANSFER, "Une série.mkv")))
        assertTrue(next.search("film").isEmpty())
        assertEquals(listOf("t:2"), next.search("serie").map { it.entry.id })
        assertEquals(listOf("emule:tcpPort"), next.search("port tcp").map { it.entry.id })
        // the index searched before stays as it was (immutable, swapped whole)
        assertEquals(listOf("t:1"), index.search("film").map { it.entry.id })
        assertEquals(5, index.size)
    }

    @Test fun oa35UnderHundredMillisecondsPerKeystrokeOnTenThousandEntries() {
        val words = listOf("connexion", "port", "débit", "limite", "serveur", "kad", "partage", "fichier", "téléchargement", "sécurité", "vpn", "batterie", "réseau")
        val big = FindIndex.EMPTY.withSynonyms(synonyms).withPart("big", List(10_000) { i ->
            FindEntry("e$i", FindKind.entries[i % FindKind.entries.size], "${words[i % words.size]} ${words[(i / 7) % words.size]} n$i",
                listOf("Réglages", words[(i / 3) % words.size]), "résumé ${words[(i / 11) % words.size]} $i",
            )
        })
        // each prefix of a query typed letter by letter, the slowest counted (after a warm-up)
        val typed = "limite debit wi"
        repeat(3) { typed.indices.forEach { big.search(typed.substring(0, it + 1)) } }
        var slowest = 0L
        typed.indices.forEach {
            val t0 = System.nanoTime()
            big.search(typed.substring(0, it + 1))
            slowest = maxOf(slowest, (System.nanoTime() - t0) / 1_000_000)
        }
        assertTrue("frappe la plus lente : $slowest ms", slowest < 100)
    }

    @Test fun theLittleWordsOfAQueryAreNotAskedOfTheLine() {
        val idx = FindIndex.EMPTY.withPart("p", listOf(FindEntry("route:diagnostic", FindKind.PAGE, "Journal, plantages et rapports")))
            .withSynonyms(FindSynonyms.parse("mot de passe, password"))
        // « des », « un », « de », « l' » need not be in the line
        assertEquals(listOf("route:diagnostic"), idx.search("journal des plantages").map { it.entry.id })
        assertEquals(listOf("route:diagnostic"), idx.search("le journal").map { it.entry.id })
        assertEquals(listOf("route:diagnostic"), idx.search("un rapport").map { it.entry.id })
        // a query of little words only is still searched; a synonym of several words keeps its little word
        val pass = FindIndex.EMPTY.withPart("p", listOf(FindEntry("a", FindKind.PAGE, "Password"), FindEntry("b", FindKind.PAGE, "Les deux")))
            .withSynonyms(FindSynonyms.parse("mot de passe, password"))
        assertEquals(listOf("a"), pass.search("mot de passe").map { it.entry.id })
        assertEquals(listOf("b"), pass.search("les").map { it.entry.id })
    }
}
