package fr.lillite.partage.find

import fr.lillite.partage.WhatsNew
import fr.lillite.partage.bittorrent.BtSettingsCatalog
import fr.lillite.partage.core.PrivateTrackers
import fr.lillite.partage.core.find.FindEntry
import fr.lillite.partage.core.find.FindIndex
import fr.lillite.partage.core.find.FindKind
import fr.lillite.partage.core.find.FindSynonyms
import fr.lillite.partage.nav.PageRegistry
import fr.lillite.partage.networks.NetworkCatalog
import fr.lillite.partage.ui.Glossary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Cahier OA, lot 4: what « Rechercher partout » finds, and where it says it is (OA-30 to OA-35). */
class AppFindTest {
    private val main = File("src/main/kotlin/fr/lillite/partage")
    private fun src(name: String) = File(main, name).readText()
    private val assets = File("src/main/assets")

    @Test fun oa30EveryStaticSourceIsInTheIndex() {
        // every page of the register, a tool when it is in an Outils sub-tab
        val pages = AppFind.pages()
        assertEquals(PageRegistry.searchable().size, pages.size)
        assertEquals(FindKind.TOOL, pages.single { it.id == "route:create" }.kind)
        assertEquals(listOf("BitTorrent", "Outils"), pages.single { it.id == "route:create" }.path)
        // every BitTorrent setting, in its family and its section
        val bt = AppFind.btSettings()
        assertEquals(BtSettingsCatalog.items.size, bt.size)
        bt.forEach { e ->
            assertEquals(e.id, listOf("BitTorrent", "Réglages"), e.path.take(2))
            assertTrue(e.id + " " + e.path, e.path[2] in PageRegistry.FAMILIES)
        }
        // every line of « Tous les réseaux », every word of the glossary, every line of the Nouveautés
        assertEquals(NetworkCatalog.items.size, AppFind.networks().size)
        assertEquals(Glossary.terms.size, AppFind.glossary().size)
        val sections = WhatsNew.parse(WhatsNew.assembled(assets))
        assertEquals(sections.sumOf { it.lines.size }, AppFind.news(sections).size)
        // the parts that follow the app: transfers, history, Mes fichiers, shared files, friends, conversations, rules, wishes, saved searches
        val model = src("find/FindModel.kt")
        listOf(
            "follow(vm.transfers, \"transfers\")", "follow(vm.btHistory, \"history\")", "follow(vm.sharedFiles, \"shared\")",
            "follow(vm.friends, \"friends\")", "follow(vm.conversations, \"conversations\")", "follow(vm.wishes, \"wishes\")",
            "follow(vm.savedSearches, \"saved\")", "put(\"rules\"", "put(\"files\"",
        ).forEach { assertTrue(it, model.contains(it)) }
        // and, asked at each search, the messages and the items of the Flux
        val ui = src("ui/UniversalSearch.kt")
        assertTrue(ui.contains("vm.searchMessages(typed)") && ui.contains("vm.engines.flux.store.query("))
    }

    @Test fun lotL3AnEnglishSettingKeepsItsFamilyItsIdAndItsValue() {
        fun row(vararg c: String) = c.joinToString("\t")
        val french = AppFind.parseSettings(row("emule", "Ports", "Port TCP", "reçu par les autres clients", "Ports", "Port TCP"))
        val english = AppFind.parseSettings(row("emule", "Ports", "TCP port", "received by the other clients", "Ports", "Port TCP"))
        // an index of before lot L3 (4 columns) reads as before
        assertEquals(AppFind.IndexedSetting("emule", "Ports", "Port TCP", "x"), AppFind.parseSettings(row("emule", "Ports", "Port TCP", "x")).single())
        val a = AppFind.settings(french).single()
        val b = AppFind.settings(english).single()
        assertEquals("TCP port", b.title)
        assertEquals("the same place in both languages", a.path, b.path)
        assertEquals(listOf("eMule", "Réglages", "Connexion", "Ports"), b.path)
        assertEquals("the same id in both languages", a.id, b.id)
        // the value is read by the French title the catalogue of eMule knows
        assertEquals("Port TCP", frenchTitleOf(b))
        assertEquals(AppFind.emuleValue("Port TCP", fr.lillite.partage.EmuleSettings()), AppFind.emuleValue(frenchTitleOf(b), fr.lillite.partage.EmuleSettings()))
        assertTrue(AppFind.emuleValue(frenchTitleOf(b), fr.lillite.partage.EmuleSettings()) != null)
    }

    @Test fun oa31EachSettingSaysItsFullPlace() {
        val found = AppFind.settings(listOf(
            AppFind.IndexedSetting("emule", "Ports", "Port TCP", "reçu par les autres clients"),
            AppFind.IndexedSetting("emule", "Chat IRC", "Serveur IRC", ""),
            AppFind.IndexedSetting("display", "Texte", "Taille du texte", ""),
            // a line of the main list that is a page is found as the page itself
            AppFind.IndexedSetting("app", "", "Tous les réseaux", "BitTorrent, eMule…"),
        ))
        assertEquals(listOf("eMule", "Réglages", "Connexion", "Ports"), found[0].path)
        assertEquals(listOf("eMule", "Réglages", "Automatisation", "Chat IRC"), found[1].path)
        assertEquals((AppFind.placeOf("display") + "Apparence et affichage" + "Texte").distinct(), found[2].path)
        assertEquals("Apparence et affichage", found[2].path[found[2].path.size - 2])
        assertEquals(3, found.size)
        // two lines of the same title on one page are both found
        val twice = AppFind.settings(listOf(
            AppFind.IndexedSetting("emule", "Envoi", "Filtre IP", ""),
            AppFind.IndexedSetting("emule", "Sécurité", "Filtre IP", ""),
        ))
        assertEquals(2, twice.size)
        // values: a BitTorrent setting shows its value, a secret one never
        val s = fr.lillite.partage.bittorrent.BtSettings()
        val shown = BtSettingsCatalog.items.first { it !is fr.lillite.partage.bittorrent.SettingItem.Text }
        assertEquals(shown.display(s).ifBlank { null }, AppFind.btValue(shown.key, s))
        BtSettingsCatalog.items.filter { it is fr.lillite.partage.bittorrent.SettingItem.Text && it.secret }.forEach {
            assertEquals(it.key, null, AppFind.btValue(it.key, s))
        }
        // the line shows its place and its value or state (eMule, BitTorrent, Tous les réseaux)
        val ui = src("ui/UniversalSearch.kt")
        listOf("AppFind.btValue(", "AppFind.emuleValue(", "NetworkStates.all(", "r.entry.path.joinToString(\" › \")").forEach { assertTrue(it, ui.contains(it)) }
    }

    @Test fun oa32TheSynonymsOfTheCahierInFrenchAndEnglish() {
        val syn = FindSynonyms.parse(File(assets, FindModel.SYNONYMS).readText())
        val index = FindIndex.EMPTY.withSynonyms(syn).withPart("p", listOf(
            FindEntry("port", FindKind.SETTING, "Port TCP"),
            FindEntry("vpn", FindKind.PAGE, "Coupure si le VPN tombe"),
            FindEntry("rate", FindKind.SETTING, "Limite d'envoi en Wi-Fi"),
            FindEntry("fw", FindKind.SETTING, "Pare-feu IPv6"),
        ))
        fun ids(q: String) = index.search(q).map { it.entry.id }
        assertEquals(listOf("port"), ids("upnp"))
        assertEquals(listOf("port"), ids("NAT"))
        assertEquals(listOf("vpn"), ids("tunnel"))
        assertEquals(listOf("rate"), ids("vitesse"))
        assertEquals(listOf("rate"), ids("speed wifi"))
        assertEquals(listOf("fw"), ids("id basse"))
        assertEquals(listOf("fw"), ids("firewall"))
    }

    @Test fun oa33GroupsFiltersAndRecentSearches() {
        val ui = src("ui/UniversalSearch.kt")
        // a quick filter per group, a title per group, the recent searches erasable and switched off
        assertTrue(ui.contains("FindGroup.entries.forEach { g ->") && ui.contains("testTag(\"partout-filtre-\" + g.name.lowercase())"))
        assertTrue(ui.contains("vm::clearFindRecent") && ui.contains("vm.setFindRecentOff(!it)") && ui.contains("vm.addFindRecent(typed)"))
        val vm = src("MainViewModel.kt")
        assertTrue(vm.contains("if (!settings.value.findRecentOff) engines.findRecent.add(q)"))
        // OA-34: kept in their own private file, never in the settings (diagnostic, backup, history of the settings)
        assertTrue(src("Engines.kt").contains("""FindRecentList(File(context.filesDir, "recherches-partout.txt"))"""))
        assertTrue(vm.substringAfter("fun wipeTraces(").substringBefore("var moved").contains("engines.findRecent.clear()"))
        assertFalse(fr.lillite.partage.UserSettings::class.java.declaredFields.any { it.name == "findRecent" })
        assertFalse(fr.lillite.partage.UserSettings().findRecentOff)
    }

    @Test fun oa34LockedMessagesAndPrivateCommunitiesStayOut() {
        val ui = src("ui/UniversalSearch.kt")
        assertTrue(ui.contains("if (wanted(groups, FindKind.MESSAGE) && !messagesLocked)"))
        assertTrue(ui.contains("en.id.startsWith(\"conv:\") && messagesLocked -> null"))
        // the conversations are indexed by their names only
        assertTrue(src("find/FindModel.kt").contains("""FindEntry("conv:" + c.key, FindKind.CONVERSATION, c.name, listOf("eMule", "Messagerie"))"""))
        // no private tracker in what the app carries for the search (the user's own accounts are not indexed either)
        val carried = (AppFind.pages() + AppFind.btSettings() + AppFind.networks() + AppFind.glossary()).joinToString("\n") {
            (listOf(it.title, it.detail) + it.path + it.words).joinToString(" ")
        }.lowercase() + File(assets, FindModel.SYNONYMS).readText().lowercase()
        PrivateTrackers.domains.forEach { d -> assertFalse(d, carried.contains(d)) }
        assertFalse(src("find/AppFind.kt").contains("siteCatalog"))
    }

    @Test fun oa35BuiltOnceOffTheMainThreadAndSearchedThere() {
        val model = src("find/FindModel.kt")
        assertTrue(model.contains("if (!started)") && model.contains("viewModelScope.launch(Dispatchers.Default)"))
        assertTrue(model.contains("_index.update { it.withPart(part, entries) }"))
        val ui = src("ui/UniversalSearch.kt")
        assertTrue(ui.contains("withContext(Dispatchers.Default) { quickFind(index, typed, groups, "))
        // the messages and the Flux, which read files, off the main thread too
        assertTrue(ui.contains("withContext(Dispatchers.IO) { SLOW_GATE.withLock { askedSlow(vm, typed, groups, messagesLocked) } }"))
    }
}
