package fr.lillite.partage.i18n

import fr.lillite.partage.ui.pageTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** CF-62 (LG-2, LG-11): every French text of the app has its English translation, with the same values. */
class StringsTest {
    /** Every text of [folder]: strings.xml and the files of each part of the app (strings_flux.xml…, lot L3). */
    private fun texts(folder: String): Map<String, String> {
        val files = File("src/main/res/$folder").listFiles { f -> f.name.matches(Regex("""strings(_\w+)?\.xml""")) }.orEmpty().sortedBy { it.name }
        assertTrue("$folder : strings.xml", files.any { it.name == "strings.xml" })
        val all = mutableMapOf<String, String>()
        for (file in files) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }
                .filter { it.getAttribute("translatable") != "false" }
                .forEach { assertTrue("${file.name} : ${it.getAttribute("name")} en double", all.put(it.getAttribute("name"), it.textContent) == null) }
        }
        return all
    }

    private fun values(text: String): Set<String> = Regex("""%(\d+\$)?[sdf]""").findAll(text).map { it.value }.toSet()

    @Test
    fun englishHasEveryFrenchTextWithTheSameValues() {
        val fr = texts("values")
        val en = texts("values-en")
        assertTrue(fr.isNotEmpty())
        assertEquals("textes sans traduction anglaise, ou en trop", fr.keys, en.keys)
        for ((name, text) in fr) assertEquals("valeurs de $name", values(text), values(en.getValue(name)))
    }

    /** Lot L3a: every text a screen of the Flux names exists in French and in English, and no French sentence stays in its code. */
    @Test
    fun theFluxScreensAreTranslated() {
        assertTranslated("FeedScreen", "FeedRulesScreen", "RssScreen")
        val fr = texts("values")
        val en = texts("values-en")
        assertEquals("Règle « %1\$s »", fr["flux_regles_regle"])
        assertEquals("Rule « %1\$s »", en["flux_regles_regle"])
    }

    /** Lot L3b: the tools (create a torrent, IP filter, statistics, trackers), Mes fichiers and the automation pages. */
    @Test
    fun theToolsFilesAndAutomationScreensAreTranslated() {
        // "à la main" is the reason written in the journal when a profile is applied by hand (data)
        assertTranslated("ToolsScreens", "FilesScreens", "AutomationScreens", data = setOf(""""à la main""""))
        val en = texts("values-en")
        // the Tasker commands are data: the same words in both languages
        assertTrue(en.getValue("auto_ecran_tasker_action_envoyer").contains("commande:<pause | reprise | lien | profil | etat>"))
    }

    @Test
    fun theEmuleSettingsAreTranslated() {
        // the families stay the French words of the register (data: places, families of the search)
        assertTranslated("EmuleSettingsScreen", data = setOf(""""Envoi : fonctions des mods""""))
        val source = File("src/main/kotlin/fr/lillite/partage/ui/EmuleSettingsScreen.kt").readText()
        assertTrue(source.contains(""""Connexion" to listOf("Connexion", "Serveurs", "Kad""""))
    }

    @Test
    fun theAppearancePageIsTranslated() {
        // the French labels of Display.kt are the keys of CHOICE_LABELS (data), shown through their resources
        assertTranslated("AppearanceScreen", data = setOf(""""Comme le téléphone""""))
        // the language note still says the English translation is not complete
        assertTrue(texts("values-en").getValue("apparence_ecran_automatique_suit_langue").contains("in progress"))
    }

    @Test
    fun theEmuleToolsAreTranslated() {
        val source = File("src/main/kotlin/fr/lillite/partage/ui/NetworkPages.kt").readText().substringAfter("internal fun EmuleToolsTab(")
        val fr = texts("values")
        val en = texts("values-en")
        for (key in listOf("outils_emule_etat", "outils_emule_etat_resume", "outils_emule_assistant", "outils_emule_assistant_resume")) {
            assertTrue(key, "R.string.$key" in source && key in fr && key in en)
        }
        assertFalse("texte resté en français", """"État d'eMule"""" in source || """"Revoir l'assistant eMule"""" in source)
        assertEquals("""État d\'eMule""", fr.getValue("outils_emule_etat"))
    }

    @Test
    fun theDiagnosticScreensAreTranslated() {
        // the names of the anomalies are data (the journal and the advice read them); they are shown through their keys
        assertTranslated("DiagnosticHub", "Diagnostics", "ProtectionScreen", data = setOf("\"service sans transfert\"", "\"arrêt par le téléphone\"", "\"Créer le fichier\""))
        val fr = texts("values")
        val en = texts("values-en")
        for (name in listOf("KeepAlive", "DiagnosticCrashes", "HealthCenterScreen")) {
            val source = File("src/main/kotlin/fr/lillite/partage/ui/$name.kt").readText()
            val used = Regex("""R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue(name, used.size >= 10)
            for (key in used) assertTrue("$name : $key", key in fr && key in en)
        }
        assertEquals("empty DHT", en["diag_anomalie_dht_vide"])
    }

    @Test
    fun theEmuleHelpAndTheIconShortcutsAreTranslated() {
        val fr = texts("values")
        val en = texts("values-en")
        for (path in listOf("ui/EmuleSettingHelp.kt", "Shortcuts.kt")) {
            val source = File("src/main/kotlin/fr/lillite/partage/$path").readText()
            val used = Regex("""R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue(path, used.size >= 10)
            for (key in used) assertTrue("$path : $key", key in fr && key in en)
            // what the dialogs and the icon show: no French sentence left in a literal (the journal line apart)
            val literal = Regex(""""(?:[^"\\\n]|\\.)*"""")
            val shown = source.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") || "Journal." in it }
                .flatMap { line -> literal.findAll(line).map { it.value }.filter { Regex("""[a-zé] [a-zé]""").containsMatchIn(it) }.toList() }
            assertEquals("$path : textes français restés dans le code", emptyList<String>(), shown)
        }
        assertEquals("Default display", en["raccourci_affichage"])
    }

    /** Lot L3g: the eMule tab (transfers, shares, uploads, servers, Kad, clients, directory, state, assistant) reads its texts in both languages. */
    @Test
    fun theEmuleTabIsTranslated() {
        // the sub-tab names and the journal tags are ids (the tab is kept by name, the journal is sorted by tag): shown through their keys
        assertTranslated("EmuleScreen", "EmuleDownloads", "EmuleClientsTab", "EmuleSharingTabs", "EmuleServersTab", "EmuleServersTable", "EmuleKadTab", "EmuleDirectory")
        val fr = texts("values")
        val en = texts("values-en")
        for (name in listOf("EmuleHealthScreen", "EmuleOnboarding")) {
            val source = File("src/main/kotlin/fr/lillite/partage/ui/$name.kt").readText()
            val used = Regex("""R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue(name, used.size >= 10)
            for (key in used) assertTrue("$name : $key", key in fr && key in en)
        }
        // one sentence with its value in place, so that English can put "ago" after it
        assertTrue(en.getValue("em_emuleclientstab_liste_recue").contains("(list received %1\$s ago)"))
        assertEquals("Less safe", en["em_emuleserverstab_confiance_moins_surs"])
    }

    /** Lot L3h: the BitTorrent tab (list, detail, add, statistics, DHT, automation, seedbox) reads its texts in both languages. */
    @Test
    fun theBitTorrentTabIsTranslated() {
        // the sub-tab names are ids (a page asks for its sub-tab by name): shown through btTabLabel
        assertTranslated("TorrentsScreen", "TorrentDetailScreen", "BtAutomationParts", "BtAutomationScreen", "SeedboxUi", "BtHistoryScreen", "BtStatsTab", "BtDhtTab", "BitTorrentScreen")
        val fr = texts("values")
        val en = texts("values-en")
        val small = listOf(
            "AddTorrentOrganize", "AddTorrentScreen", "BtFileTreeUi", "BtListAutomation", "BtLogTab", "BtPeersTab", "BtRows", "BtTone", "BtTrackerCounts",
            "TorrentDetailExtras", "TorrentDetailTabs", "TorrentFileActions",
        )
        for (name in small) {
            val source = File("src/main/kotlin/fr/lillite/partage/ui/$name.kt").readText()
            val used = Regex("""R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue(name, used.size >= 5)
            for (key in used) assertTrue("$name : $key", key in fr && key in en)
        }
        assertEquals("Turtle: on", en["bt_bittorrentscreen_tortue_oui"])
    }

    /** Lot L3i: Home, All networks, first start, update, messages, organize, file browser, search sites and origins read their texts in both languages. */
    @Test
    fun theOtherScreensAreTranslated() {
        assertTranslated("SearchExtras", "Onboarding", "UpdateScreen", "Messaging", "OriginsScreen")
        val fr = texts("values")
        val en = texts("values-en")
        for (name in listOf("AllNetworksScreen", "OrganizeScreen", "OrganizeLists", "FileBrowser", "SearchSitesDialog", "SitesScreen", "HomeScreen")) {
            val source = File("src/main/kotlin/fr/lillite/partage/ui/$name.kt").readText()
            val used = Regex("""R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue(name, used.size >= 20)
            for (key in used) assertTrue("$name : $key", key in fr && key in en)
        }
        assertEquals("%1\$s selected", en["ui_searchextras_selectionnes"])
    }

    @Test
    fun theUpdatesAndTheFeedMessagesAreTranslated() {
        val fr = texts("values")
        val en = texts("values-en")
        // the journal lines stay in French (LG-9 apart): only the keys are checked here
        for (name in listOf("update/Updater", "FeedModel", "BtAutomationWatch")) {
            val source = File("src/main/kotlin/fr/lillite/partage/$name.kt").readText()
            val used = Regex("""R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue(name, used.size >= 5)
            for (key in used) assertTrue("$name : $key", key in fr && key in en)
        }
        assertEquals("Could not check: %1\$s", en["uy_updater_verification_impossible"])
        assertTrue(File("src/main/kotlin/fr/lillite/partage/update/Updater.kt").readText().contains("""header("User-Agent", "PartageP2P")"""))
    }

    @Test
    fun theNotificationsAreTranslated() {
        val fr = texts("values")
        val en = texts("values-en")
        // the journal lines stay in French (LG-9 apart), and so do the quiet-hours counter names (stored)
        val names = listOf(
            "wishes/Wishes", "files/FilePipeline", "BtMonitor", "TransferNotifications", "SavedSearches", "files/StartSchedules",
            "files/RarExtension", "CreateTorrentWindow",
        )
        for (name in names) {
            val source = File("src/main/kotlin/fr/lillite/partage/$name.kt").readText()
            val used = Regex("""R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue(name, used.size >= 2)
            for (key in used) assertTrue("$name : $key", key in fr && key in en)
            assertFalse(name, Regex("""NotificationChannel\([^,]+, "[^"]*"""").containsMatchIn(source))
        }
        val quiet = File("src/main/kotlin/fr/lillite/partage/TransferNotifications.kt").readText()
        val callers = File("src/main/kotlin/fr/lillite/partage").walk().filter { it.extension == "kt" }.map { it.readText() }.filter { "QuietHours.apply(" in it }
        val kinds = callers.flatMap { src -> Regex("""(?:\bb|\))\s*,\s*"([^"]+)"\)""").findAll(src).map { it.groupValues[1] } }.toSet()
        val listed = Regex(""""([^"]+)" to R\.string\.nt_calme_""").findAll(quiet).map { it.groupValues[1] }.toSet()
        assertEquals(9, listed.size)
        for (kind in listed) assertTrue("compteur introuvable : $kind", kind in kinds)
        assertEquals("%1\$s wish(es) found", en["nt_calme_souhaits"])
    }

    @Test
    fun theSmallScreensAreTranslated() {
        val fr = texts("values")
        val en = texts("values-en")
        val literal = Regex(""""(?:[^"\\\n]|\\.)*"""")
        val word = Regex("""\b(le|la|les|des|une|pour|avec|dans|aucun|aucune|sans)\b""")
        val names = listOf(
            "ui/EmuleSchedule", "ui/RssFeedExtras", "ui/FileTool", "ui/EmuleIrc", "ui/TransfersScreen", "ui/PageBar", "ui/ChartSeries",
            "FeedAlerts", "security/AppLockUi", "Widgets",
        )
        for (name in names) {
            val source = File("src/main/kotlin/fr/lillite/partage/$name.kt").readText()
            val used = Regex("""R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue(name, used.size >= 5)
            for (key in used) assertTrue("$name : $key", key in fr && key in en)
            val french = source.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
                .flatMap { line -> literal.findAll(line).map { it.value }.filter { word.containsMatchIn(it) }.toList() }
            assertEquals("$name : textes français restés dans le code", emptyList<String>(), french)
        }
        assertEquals("%1\$s unread", en["ux_widgets_non_lus"])
        assertEquals("More", en["ux_pagebar_plus"])
    }

    @Test
    fun theNetworkStatesAndTheHealthCenterAreTranslated() {
        val fr = texts("values")
        val en = texts("values-en")
        val literal = Regex(""""(?:[^"\\\n]|\\.)*"""")
        val word = Regex("""\b(le|la|les|des|une|pour|avec|dans|aucun|aucune|sans)\b""")
        for (name in listOf("networks/Verdicts", "networks/NetworkStates", "networks/NetworkChecks", "health/HealthCenter")) {
            val source = File("src/main/kotlin/fr/lillite/partage/$name.kt").readText()
            val used = Regex("""R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue(name, used.size >= 20)
            for (key in used) assertTrue("$name : $key", key in fr && key in en)
            // page ids (« ports-tous-les-reseaux ») are not texts
            val french = source.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
                .flatMap { line -> literal.findAll(line).map { it.value }.filter { word.containsMatchIn(it) && it != "\"ports-tous-les-reseaux\"" }.toList() }
            assertEquals("$name : textes français restés dans le code", emptyList<String>(), french)
        }
        assertEquals("Passed", en["rx_networkchecks_reussi"])
        assertEquals("Health center: %1\$s item(s) to fix", en["rx_healthcenter_centre_sante_point"])
    }

    /** Lot L3p: « Quoi de neuf » and its history, the links opened from another app, the search sources (LG-6). */
    @Test
    fun theNewsLinksAndSearchSourcesAreTranslated() {
        val fr = texts("values")
        val en = texts("values-en")
        val literal = Regex(""""(?:[^"\\\n]|\\.)*"""")
        val word = Regex("""\b(le|la|les|des|une|pour|avec|dans|aucun|aucune|sans)\b""")
        for (name in listOf("ui/Socle.kt", "ui/NetworksScreen.kt", "MainActivity.kt")) {
            val source = File("src/main/kotlin/fr/lillite/partage/$name").readText()
            val used = Regex("""R\.string\.(up_\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue("$name lit ses textes", used.size >= 10)
            for (key in used) assertTrue("$name : $key", key in fr && key in en)
            val french = source.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
                .flatMap { line -> literal.findAll(line).map { it.value }.filter { word.containsMatchIn(it) }.toList() }
            assertEquals("$name : textes français restés dans le code", emptyList<String>(), french)
        }
        // the screens of « Quoi de neuf » show the section in the app's language; its French title stays the key
        val socle = File("src/main/kotlin/fr/lillite/partage/ui/Socle.kt").readText()
        assertTrue(socle.contains("Text(s.shownTitle") && socle.contains("s.shownLines.forEach") && socle.contains("NewsLinks.target(s.title)"))
        assertEquals("Premières versions", fr["up_socle_premieres_versions"])
    }

    /** Lot L3q: the search screen (files and works), the works, the .torrent files, the parts of a download. */
    @Test
    fun theSearchAndWorksScreensAreTranslated() {
        assertTranslated("SearchScreen", "WorksScreen")
        val fr = texts("values")
        val en = texts("values-en")
        for (name in listOf("TorrentFilesModel.kt", "ui/OrganizeParts.kt")) {
            val source = File("src/main/kotlin/fr/lillite/partage/$name").readText()
            val used = Regex("""R\.string\.(rq_\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue("$name lit ses textes", used.isNotEmpty())
            for (key in used) assertTrue("$name : $key", key in fr && key in en)
        }
        // one text per number of new results (no French plural glued to the English one)
        assertEquals("▲ %1\$s nouveaux plus haut", fr["rq_searchscreen_nouveaux_plus_haut"])
        assertEquals("▲ %1\$s new above", en["rq_searchscreen_nouveaux_plus_haut"])
        // the names of the networks and of the media databases stay as they are, in both languages
        val search = File("src/main/kotlin/fr/lillite/partage/ui/SearchScreen.kt").readText()
        assertTrue(search.contains("label = { Text(\"eMule\") }") && search.contains("label = { Text(\"BitTorrent\") }") && search.contains("item(key = \"vide\")"))
        // counts agree in the singular (« 1 source », « 1 season »): plurals in both languages, read by appPlural
        val works = File("src/main/kotlin/fr/lillite/partage/ui/WorksScreen.kt").readText()
        assertTrue(search.contains("appPlural(R.plurals.rq_pl_sources, hit.sources)") && works.contains("appPlural(R.plurals.rq_pl_saisons"))
        for (folder in listOf("values", "values-en")) {
            val xml = File("src/main/res/$folder/strings_recherche.xml").readText()
            for (name in listOf("rq_pl_sources", "rq_pl_completes", "rq_pl_oeuvres", "rq_pl_saisons", "rq_pl_episodes")) {
                val block = xml.substringAfter("""<plurals name="$name">""", "").substringBefore("</plurals>")
                assertTrue("$folder : $name", """quantity="one"""" in block && """quantity="other"""" in block)
            }
        }
    }

    /** End of lot L3: the Réglages page, the files and peers of a torrent, the BitTorrent tools, the messages and notifications. */
    @Test
    fun theSettingsToolsMessagesAndNotificationsAreTranslated() {
        assertTranslated("TorrentDetailFiles")
        val fr = texts("values")
        val en = texts("values-en")
        for (name in listOf("ui/SettingsScreen.kt", "ui/BtToolsTab.kt", "MainViewModel.kt", "Engines.kt")) {
            val source = File("src/main/kotlin/fr/lillite/partage/$name").readText()
            val used = Regex("""R\.string\.(zf_\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue("$name lit ses textes", used.size >= 20)
            for (key in used) assertTrue("$name : $key", key in fr && key in en)
        }
        // the page titles stay French where the register, the plan and the search compare them; the screens show them translated
        val settings = File("src/main/kotlin/fr/lillite/partage/ui/SettingsScreen.kt").readText()
        assertTrue(settings.contains("internal fun shownPageTitle(p: String)") && settings.contains("else -> shownPageTitle(p)"))
        assertEquals("Trackers publics", fr["zf_reg_trackers_publics"])
        assertEquals("Public trackers", en["zf_reg_trackers_publics"])
        // the tools keep their French title for the plan and show the translated one
        val tools = File("src/main/kotlin/fr/lillite/partage/ui/BtToolsTab.kt").readText()
        assertTrue(tools.contains("ToolEntry(appText(t.titleRes), appText(t.summaryRes))"))
        // the notification actions and channels follow the app's language
        val engines = File("src/main/kotlin/fr/lillite/partage/Engines.kt").readText()
        assertTrue(engines.contains("Action.Builder(0, appText(R.string.zf_repondre), replyPi)") && engines.contains("appText(R.string.zf_canal_messages)"))
        assertEquals("Mark as read", en["zf_marquer_lu"])
        // the two real plurals exist in both languages, with every quantity French and English need
        for ((folder, quantities) in listOf("values" to setOf("one", "many", "other"), "values-en" to setOf("one", "other"))) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings_fin_lot_l.xml"))
            val plurals = doc.getElementsByTagName("plurals")
            val found = (0 until plurals.length).map { plurals.item(it) as org.w3c.dom.Element }.associate { p ->
                val items = p.getElementsByTagName("item")
                p.getAttribute("name") to (0 until items.length).map { (items.item(it) as org.w3c.dom.Element).getAttribute("quantity") }.toSet()
            }
            for (key in listOf("zf_spam_retenus", "zf_ami_fichiers")) assertEquals("$folder : $key", quantities, found[key])
        }
        // a page title shown translated is, in French, exactly the title the register and the plan compare
        val titles = Regex("""private val PAGE_TITLE_RES: Map<String, Int> = mapOf\((.*?)\n\)""", RegexOption.DOT_MATCHES_ALL).find(settings)!!.groupValues[1]
        val pairs = Regex(""""([\w-]+)" to R\.string\.(\w+)""").findAll(titles).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertTrue("titres de pages lus", pairs.size > 40)
        // the XML writes an apostrophe as \' (Android unescapes it on the phone)
        for ((page, key) in pairs) assertEquals(page, pageTitle(page), fr[key]?.replace("\\'", "'"))
        // the summaries of BitTorrent › Réglages are read at display time, never frozen at the first reading
        assertTrue(settings.contains("private val BT_PAGE_SUMMARIES: Map<String, Int> = mapOf("))
    }

    /** [data]: literals that are identifiers or data, not texts shown as they are (the families of eMule…). */
    private fun assertTranslated(vararg names: String, data: Set<String> = emptySet()) {
        val fr = texts("values")
        val en = texts("values-en")
        for (name in names) {
            val source = File("src/main/kotlin/fr/lillite/partage/ui/$name.kt").readText()
            val used = Regex("""R\.string\.(\w+)""").findAll(source).map { it.groupValues[1] }.toSet()
            assertTrue("$name lit ses textes", used.size > 40)
            for (key in used) assertTrue("$name : $key", key in fr && key in en)
            // A text shown to the user is never written in French in the code any more (identifiers and data apart).
            val literal = Regex(""""(?:[^"\\\n]|\\.)*"""")
            val word = Regex("""\b(le|la|les|des|une|pour|avec|dans|aucun|aucune|sans)\b""")
            val french = source.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
                .flatMap { line -> literal.findAll(line).map { it.value }.filter { word.containsMatchIn(it) && it !in data }.toList() }
            assertEquals("$name : textes français restés dans le code", emptyList<String>(), french)
        }
    }

    @Test
    fun automaticFollowsThePhoneIntoACompleteLanguage() {
        assertEquals("fr", AppLanguage.resolve("", Locale.FRANCE).language)
        assertEquals("fr", AppLanguage.resolve("", Locale.CANADA_FRENCH).language)
        // English is complete: an English phone gets the app in English (LG-2).
        assertEquals("en", AppLanguage.resolve("", Locale.US).language)
        // A phone in another language keeps French, the language Android itself falls back to (res/values).
        assertEquals("fr", AppLanguage.resolve("", Locale.GERMANY).language)
        assertEquals(setOf("fr", "en"), AppLanguage.READY)
        // An explicit choice is always followed.
        assertEquals("en", AppLanguage.resolve("en", Locale.FRANCE).language)
        assertEquals("fr", AppLanguage.resolve("fr", Locale.US).language)
    }

    @Test
    fun l9AutomaticReadsThePhoneNotTheProcessDefault() {
        // the app sets the process's default to its own language (applyToEngines): « Automatique » chosen again
        // must read the phone's, from the system's resources, or Android 9 to 12 would stay in the last language
        val source = java.io.File("src/main/kotlin/fr/lillite/partage/i18n/AppLanguage.kt").readText()
        assertTrue(source.contains("private fun systemLocale(): Locale = Resources.getSystem().configuration.locales[0]"))
        assertFalse(source.contains("LocaleList.getDefault()"))
    }
}
