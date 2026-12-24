package fr.lillite.partage

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cahier CT: every way into « Créer un torrent » is wired, and none of the older entries went away.
 * The screens are Compose code: these checks read their sources, as the « rien retiré » rule asks.
 */
class CreateTorrentEntriesTest {
    // CF-62 (lot L3): the texts moved to the strings files are read back in place, in French
    private fun src(name: String) = fr.lillite.partage.i18n.SourceTexts.resolve(File("src/main/kotlin/fr/lillite/partage/$name").readText())

    @Test fun ct1TheTorrentsAddMenuOffersCreationNextToTheOldEntries() {
        val s = src("ui/TorrentsScreen.kt")
        val menu = s.substringAfter("DropdownMenu(addMenu").substringBefore("if (history)")
        assertTrue(menu.contains("Coller un lien magnet ou .torrent"))
        assertTrue(menu.contains("Ouvrir un fichier .torrent"))
        assertTrue(menu.contains("Reprendre depuis l'historique"))
        assertTrue(menu.contains("CreateTorrentWindow.Entry.TORRENTS_MENU.shownLabel") && menu.contains("vm.openCreateTorrent()"))
    }

    @Test fun ct2TheWindowIsHostedOnceAboveEveryTab() {
        assertTrue(src("MainActivity.kt").contains("fr.lillite.partage.ui.CreateTorrentHost(vm)"))
        val tools = src("ui/ToolsScreens.kt")
        assertTrue(tools.contains("fun CreateTorrentHost(vm: MainViewModel)"))
        assertTrue(tools.contains("onDismissRequest = vm::closeCreateTorrent"))
    }

    @Test fun ct3SettingsToolsStillOpenTheScreen() {
        val s = src("ui/SettingsScreen.kt")
        assertTrue(s.contains("\"create\" -> CreateTorrentScreen(vm)"))
        // OA-17, OA-19: the tool is listed once, in BitTorrent › Outils (page routed by the shared router)
        assertTrue(fr.lillite.partage.ui.BT_TOOLS.any { it.page == "create" && it.title == "Créer un torrent" })
        assertTrue(src("ui/UniversalSearch.kt").contains("\"Créer un torrent\" to \"create\""))
    }

    // OA-17 (une seule place, rule confirmed by the maintainer): the Accueil no longer has its own
    // « Créer un torrent » button; the tool lives in BitTorrent (menu + Outils), the icon shortcut stays
    @Test fun ct4TheHomeScreenLeadsToTorrentsWhereTheToolLives() {
        val s = src("ui/HomeScreen.kt")
        assertTrue(!s.contains("vm.openCreateTorrent()"))
        assertTrue(s.contains("Text(\"Torrents\")") && s.contains("Text(\"eMule\")"))
        assertTrue(src("ui/TorrentsScreen.kt").contains("vm.openCreateTorrent()"))
    }

    @Test fun ct5TheIconShortcutComesAfterTheOthers() {
        val s = src("Shortcuts.kt")
        assertTrue(s.indexOf("chats.forEach") < s.indexOf("\"creer-torrent\")"))
        assertTrue(s.contains("Tabs.SEARCH, \"Rechercher\"") && s.contains("\"Torrents\"") && s.contains("\"eMule\""))
        assertTrue(src("MainActivity.kt").contains("Shortcuts.EXTRA_CREATE"))
    }

    @Test fun ct6TheShareDialogOffersATorrentAndStillSendsToFriends() {
        val s = src("ui/Messaging.kt").substringAfter("fun ShareToFriendDialog")
        assertTrue(s.contains("vm.createFromShared(uris)"))
        assertTrue(s.contains("vm.sendWithFiles(host, port, name, text, uris)"))
    }

    @Test fun ct7TheTorrentsTabShowsTheCreationInProgress() {
        assertTrue(src("ui/TorrentsScreen.kt").contains("CreationBanner(vm)"))
        assertTrue(src("ui/ToolsScreens.kt").contains("fun CreationBanner(vm: MainViewModel)"))
    }

    @Test fun ct8ToCt22TheScreenKeepsItsOldControlsAndGetsTheNewOnes() {
        val s = src("ui/ToolsScreens.kt").substringAfter("fun CreateTorrentScreen").substringBefore("private val NO_PATH")
        // before this change
        listOf(
            "Parcourir…", "AllFilesAccessButton()", "Taille des pièces", "Trackers (un par ligne", "Web seeds (un par ligne)", "Commentaire",
            "Torrent privé", "Ajouter tous les trackers publics", "Partager tout de suite", "Créer le torrent", "Enregistrer le .torrent", "Nouveau", "Annuler",
        ).forEach { assertTrue(it, s.contains(it)) }
        // CT-8 to CT-22
        listOf(
            "pickFile.launch", "pickFolder.launch", "Tout cocher", "Tout décocher", "Ignorer les fichiers cachés", "CreateRules.autoPieceSize",
            "CreateRules.invalidTrackers", "CreateRules.invalidWebSeeds", "Source (facultatif)", "Créé par", "Inscrire la date de création",
            "Nœuds DHT", "Torrents similaires", "Collections", "Super-seeding", "Étiquettes", "TorrentFileChips", "Voir dans Torrents",
            "vm.saveCreateMemory", "Aucun fichier coché",
        ).forEach { assertTrue(it, s.contains(it)) }
    }

    @Test fun ct23TheNewsHaveADatedSection() {
        val news = fr.lillite.partage.WhatsNew.assembled(File("src/main/assets"))
        val day = news.indexOf("## 2026-12-10\n")
        val section = news.indexOf("# Créer un torrent en un geste")
        assertTrue(day >= 0 && section > day)
        // no other date between the 10 December heading and the section
        assertTrue(!news.substring(day + 1, section).contains("\n## "))
    }
}
