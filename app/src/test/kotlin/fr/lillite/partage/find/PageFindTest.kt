package fr.lillite.partage.find

import fr.lillite.partage.core.find.FindEntry
import fr.lillite.partage.core.find.FindGroup
import fr.lillite.partage.core.find.FindIndex
import fr.lillite.partage.core.find.FindKind
import fr.lillite.partage.core.find.FindSynonyms
import fr.lillite.partage.nav.PageRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every page of the register is found with the words an ordinary user types (« journal »,
 * « plantage », « log », « bug », « crash »…), with or without accents, in the plural, with one
 * letter wrong: the search of the app never answers « Rien trouvé » for a page that exists.
 */
class PageFindTest {
    private val synonyms = listOf(File("src/main/assets/synonymes-recherche.txt"), File("app/src/main/assets/synonymes-recherche.txt"))
        .first { it.exists() }.readText()

    /** The pages as « Rechercher partout » indexes them (the same lines as [AppFind.pages]). */
    private val index: FindIndex = FindIndex.EMPTY.withSynonyms(FindSynonyms.parse(synonyms)).withPart("pages", pages())

    private fun pages(): List<FindEntry> = PageRegistry.searchable().map { p ->
        val place = p.target.toString().split(" › ")
        FindEntry("route:" + p.id, if ("Outils" in place) FindKind.TOOL else FindKind.PAGE, p.title, place, words = p.keywords + p.aliases)
    }

    private fun found(q: String, max: Int = PageFind.MAX): List<String> =
        index.search(q, setOf(FindGroup.PAGES), max).map { it.entry.id.removePrefix("route:") }

    private fun plain(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    /** The same word with one letter changed in its first part (a slip of the finger; the plural ending stays readable). */
    private fun slip(w: String): String {
        val i = w.length / 3
        val c = if (w[i] == 'z') 'y' else 'z'
        return w.substring(0, i) + c + w.substring(i + 1)
    }

    @Test fun everyPageIsFoundByItsTitleWithOrWithoutAccentsAndOneLetterWrong() {
        val missed = PageRegistry.searchable().flatMap { p ->
            val longest = plain(p.title).lowercase().split(Regex("[^\\p{L}]+")).maxBy { it.length }
            // the other number of the word: « plantages » -> « plantage », « débit » -> « debits »
            val other = if (longest.endsWith("s") || longest.endsWith("x")) longest.dropLast(1) else longest + "s"
            buildList {
                if (p.id !in found(p.title, 3)) add("${p.id}: titre « ${p.title} »")
                if (p.id !in found(plain(p.title).uppercase())) add("${p.id}: sans accents « ${plain(p.title)} »")
                if (longest.length >= 5 && p.id !in found(slip(longest), 40)) add("${p.id}: une faute « ${slip(longest)} »")
                if (longest.length >= 5 && p.id !in found(other, 40)) add("${p.id}: singulier ou pluriel « $other »")
            }
        }
        assertTrue("Pages introuvables :\n" + missed.joinToString("\n"), missed.isEmpty())
    }

    @Test fun everyPageIsFoundByEachOfItsWords() {
        // a word shared by many pages (« bittorrent ») finds them all, beyond the lines of one field
        val shared = PageRegistry.searchable().flatMap { it.keywords }.groupingBy { it }.eachCount()
        val missed = PageRegistry.searchable().flatMap { p ->
            p.keywords.filter { k -> p.id !in found(k, if ((shared[k] ?: 0) > 3) 80 else PageFind.MAX) }.map { "${p.id}: « $it »" }
        }
        assertTrue("Mots qui ne trouvent pas leur page :\n" + missed.joinToString("\n"), missed.isEmpty())
    }

    /** The words of everyday, with the page each one must show among the first lines. */
    private val everyday = listOf(
        "journal" to "diagnostic", "journaux" to "diagnostic", "log" to "diagnostic", "logs" to "diagnostic",
        "plantage" to "diagnostic", "plantages" to "diagnostic", "crash" to "diagnostic", "bug" to "diagnostic",
        "bugs" to "diagnostic", "erreur" to "diagnostic", "rapport de plantage" to "diagnostic", "jounral" to "diagnostic",
        "plantge" to "diagnostic", "Journal des plantages" to "diagnostic", "signaler un bug" to "diagnostic", "debug" to "diagnostic", "logcat" to "diagnostic",
        "langue" to "display", "anglais" to "display", "thème sombre" to "display", "police" to "display",
        "mot de passe" to "protection", "code pin" to "protection", "verrou" to "protection",
        "mise à jour" to "update", "mises a jour" to "update", "nouvelle version" to "update",
        "corbeille" to "trash", "poubelle" to "trash", "espace" to "space", "stockage" to "space",
        "aide" to "help", "glossaire" to "help", "sauvegarde" to "backup", "batterie" to "app",
        "arrière-plan" to "keepalive", "statistiques" to "stats", "stats" to "stats", "ratio" to "stats",
        "proxy" to "SECURITY", "chiffrement" to "SECURITY", "dht" to "DISCOVERY", "port" to "ports-tous-les-reseaux",
        "upnp" to "ports-tous-les-reseaux", "vitesse" to "RATES", "limite de vitesse" to "RATES",
        "créer un torrent" to "create", "creer torrent" to "create", "filtre ip" to "ipfilter", "rss" to "rss",
        "flux rss" to "rss", "souhaits" to "wishes", "trackers privés" to "privatetrackers", "passkey" to "privatetrackers",
        "serveurs emule" to "emule", "kad" to "emule", "mes fichiers" to "library", "téléchargements" to "transfers",
        "plan" to "plan", "licences" to "origins", "nouveautés" to "news", "quoi de neuf" to "news",
        "santé" to "sante", "ça marche pas" to "sante", "réparer" to "sante", "i2p" to "allnetworks",
        "tous les réseaux" to "allnetworks", "seedbox" to "seedbox", "interface web" to "webui", "lecteur" to "player-settings",
        "sous-titres" to "player-settings", "telegram" to "remote-notify",
    )

    @Test fun theWordsOfEverydayFindTheirPageAmongTheFirstLines() {
        val missed = everyday.filter { (w, page) -> page !in found(w, 5) }.map { (w, page) -> "« $w » -> $page, trouvé : ${found(w, 5)}" }
        assertTrue("Mots courants sans leur page :\n" + missed.joinToString("\n"), missed.isEmpty())
        // and the words of the journal lead to it, not to an unrelated page
        listOf("journal", "crash", "plantage", "erreur", "debug").forEach { w -> assertTrue("« $w » : ${found(w, 5)}", "update" !in found(w, 5) && found(w, 5).first() == "diagnostic") }
    }

    @Test fun theOtherSearchFieldsFindThePagesToo() {
        val main = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
        val settings = File(main, "fr/lillite/partage/ui/SettingsScreen.kt").readText()
        // Réglages and BitTorrent › Réglages list the pages found by the same index, at their single place
        assertTrue(settings.substringAfter("private fun Home(").substringBefore("\n}\n").contains("fr.lillite.partage.find.PageFind.search(it, query)") &&
            settings.substringAfter("private fun Home(").substringBefore("\n}\n").contains("val otherPages = pagesFound.filter"))
        assertTrue(settings.substringAfter("fun BtSettingsHome(").substringBefore("\n}\n").contains("fr.lillite.partage.find.PageFind.search(it, typed)") &&
            settings.substringAfter("fun BtSettingsHome(").substringBefore("\n}\n").contains("val toolPages = pagesFound"))
        val search = File(main, "fr/lillite/partage/ui/UniversalSearch.kt").readText()
        // « Rien trouvé » only once all was searched; the pages never wait for the Flux
        assertTrue(search.contains("searching -> R.string.find_searching"))
        assertTrue(search.indexOf("quickFind(index, typed") < search.indexOf("askedSlow(vm, typed"))
        // a setting saved or the state of the networks read does not start the search again
        assertTrue(search.contains("LaunchedEffect(typed, groups, index, messagesLocked, limited)"))
        assertTrue(search.contains("produceState(emptyList<Shown>(), found, settings, net, messagesLocked)"))
        // fast typing reads the messages and the Flux once, for the last letter, one reading at a time
        assertTrue(search.contains("delay(SLOW_PAUSE_MS)") && search.contains("SLOW_GATE.withLock { askedSlow("))
        // limited to a network and nothing there: the rest of the app below
        assertTrue(search.contains("R.string.find_elsewhere"))
    }
}
