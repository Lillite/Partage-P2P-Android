package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.CreateRequest
import fr.lillite.partage.bittorrent.TorrentFileEntry
import fr.lillite.partage.bittorrent.TorrentPreview
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.ui.AddTorrentScreen
import fr.lillite.partage.ui.ListDetailLayout
import fr.lillite.partage.ui.TorrentDetailPane
import fr.lillite.partage.ui.TorrentDetailScreen
import fr.lillite.partage.ui.rememberListDetail
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/**
 * Lot 1b : le détail d'un vrai torrent (créé et partagé par le moteur sur l'appareil) montre ses
 * huit onglets en clair et en sombre (LB-30, LB-34), son code QR (LB-7), ses nouvelles lignes
 * (LB-11, LB-29) ; la fenêtre d'ajout montre nom, disposition, espace et arbre (LB-1 à LB-6), et un
 * arbre de 10 000 fichiers s'ouvre et se parcourt sans blocage (LB-32).
 */
@RunWith(AndroidJUnit4::class)
class DetailTorrentTest {
    // v2 rule (#144): the v1 rule ran the screen's coroutines on an UnconfinedTestDispatcher, so a
    // coroutine could go on in the thread that resumed it, outside the main thread; v2 queues them
    // on a StandardTestDispatcher, like the app's own main dispatcher does
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(FilsAuEchec())
        .around(compose)

    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun capturer(nom: String) {
        compose.waitForIdle()
        // the detail and the add window are dialogs: their root is the last one
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun onglet(nom: String): SemanticsNodeInteraction = compose.onNode(hasText(nom) and isSelectable())

    /** A small torrent with folders, created from files on the device and seeded at once. */
    private fun torrentLocal(): String {
        val racine = File(compose.activity.cacheDir, "lot1b/Série de test").apply { deleteTree()
            mkdirs() }
        listOf("Saison 1/Épisode 01.mkv", "Saison 1/Épisode 02.mkv", "Saison 2/Épisode 01.mkv", "Sous-titres/fr.srt", "Lisez-moi.txt")
            .forEach { p -> File(racine, p).apply { parentFile?.mkdirs(); writeBytes(ByteArray(300_000) { (it * 31 + p.length).toByte() }) } }
        val octets = runBlocking {
            vm.bt.createTorrent(CreateRequest(racine, comment = "Commentaire du lot 1b", addPublicTrackers = false), seed = true)
        }
        val id = vm.bt.preview(octets).id
        compose.waitUntil(30_000) { vm.torrents.value.any { it.id == id } }
        return id
    }

    private fun etape(quoi: String, action: () -> Unit) =
        compose.waitUntil(quoi, 10_000) { runCatching(action).isSuccess }

    @Test
    fun lb30Lb34HuitOngletsClairEtSombre() {
        val id = torrentLocal()
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            compose.runOnUiThread {
                compose.activity.setContent {
                    MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) {
                        TorrentDetailScreen(vm, id, onClose = {}, onDelete = {}, onCategory = {})
                    }
                }
            }
            compose.waitUntil(20_000) { compose.onAllNodesWithText("Infos").fetchSemanticsNodes().isNotEmpty() }
            listOf("Infos", "Fichiers", "Pairs", "Trackers", "Pièces", "Graphique", "Journal", "Avancé", "Chat").forEachIndexed { i, o ->
                onglet(o).performScrollTo().performClick()
                compose.waitForIdle()
                onglet(o).assertIsSelected()
                if (o == "Fichiers") {
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("Série de test").fetchSemanticsNodes().isNotEmpty() }
                }
                capturer("detail-torrent-${i + 1}-$o-$nom")
                // LB-31: what TalkBack reads on the drawings and the tree
                when (o) {
                    "Graphique" -> compose.onNode(hasContentDescription("Débits de ce torrent sur deux minutes")).assertExists()

                    "Fichiers" -> compose.waitUntil(20_000) {
                        compose.onAllNodes(hasContentDescription("Dossier ", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                    }

                    else -> Unit
                }
            }
        }
        // LB-25: the Avancé tab shows its counters (the loop ends on Chat, the last tab since LF-20)
        onglet("Avancé").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Données rejetées (pièces fausses)").assertExists()
    }

    @Test
    fun lb11Lb29Lb7InfosEtCodeQr() {
        val id = torrentLocal()
        compose.runOnUiThread {
            compose.activity.setContent { MaterialTheme { TorrentDetailScreen(vm, id, onClose = {}, onDelete = {}, onCategory = {}) } }
        }
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Commentaire du lot 1b").fetchSemanticsNodes().isNotEmpty() }
        // each step waits under its own name: a failure says which one never came (Android 9 once)
        etape("ligne « Pairs trouvés par » (LB-29)") { compose.onNodeWithText("Pairs trouvés par").performScrollTo() }
        etape("interrupteur DHT (LB-29)") { compose.onNodeWithText("DHT").performScrollTo() }
        etape("bouton « Copier le rapport » (LB-11)") { compose.onAllNodesWithText("Copier le rapport").onFirst().performScrollTo() }
        etape("menu « Plus d'actions »") { compose.onNode(hasContentDescription("Plus d'actions")).performClick() }
        etape("entrée « Code QR du lien magnet… »") { compose.onNodeWithText("Code QR du lien magnet…").performScrollTo().performClick() }
        compose.waitUntil("code QR affiché (LB-7)", 10_000) {
            compose.onAllNodes(hasTestTag("qr-magnet"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        capturer("detail-torrent-qr")
    }

    /**
     * GE-2 / LF-9: on a wide screen the detail sits beside the list (no window over it), the handle
     * between both offers its two moves to TalkBack, and the back gesture closes the detail first.
     */
    @Test
    fun ge2DetailACoteDeLaListe() {
        val id = torrentLocal()
        val ferme = java.util.concurrent.atomic.AtomicBoolean(false)
        // a tablet's width in dp on the test phone: a smaller density (the screen is drawn as on 900 dp)
        val m = compose.activity.resources.displayMetrics
        val echelle = (m.widthPixels / m.density / 900f).coerceAtMost(1f)
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    val d = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(d.density * echelle, d.fontScale)) {
                        ListDetailLayout(
                            rememberListDetail(), paneOpen = true, onClosePane = { ferme.set(true) },
                            pane = { TorrentDetailPane(vm, id, onClose = { ferme.set(true) }, onDelete = {}, onCategory = {}) },
                        ) { Text("Liste à gauche") }
                    }
                }
            }
        }
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Commentaire du lot 1b").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Liste à gauche").assertIsDisplayed()
        val poignee = compose.onNodeWithTag("separation").fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        assertTrue(poignee.toString(), poignee == listOf("Élargir la liste", "Élargir le détail"))
        capturer("detail-torrent-a-cote")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(5_000) { ferme.get() }
    }

    @Test
    fun lb1Lb6FenetreDAjout() {
        val preview = previewSynthetique(dossiers = 3, parDossier = 4)
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            compose.runOnUiThread {
                compose.activity.setContent {
                    MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) {
                        AddTorrentScreen(vm, MainViewModel.AddRequest(null, preview.name, preview))
                    }
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Nom du torrent").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Disposition du contenu").assertExists()
            compose.onNodeWithText("Espace", substring = true).assertExists()
            compose.onNodeWithText("Arrivera dans", substring = true).assertExists()
            compose.onNodeWithText("Créer un sous-dossier").performScrollTo().performClick()
            compose.onNodeWithText("Arrivera dans", substring = true).assertExists()
            capturer("ajout-torrent-$nom")
        }
    }

    @Test
    fun lb32ArbreDeDixMilleFichiers() {
        val preview = previewSynthetique(dossiers = 100, parDossier = 100)
        compose.runOnUiThread {
            compose.activity.setContent { MaterialTheme { AddTorrentScreen(vm, MainViewModel.AddRequest(null, preview.name, preview)) } }
        }
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Tout ouvrir").fetchSemanticsNodes().isNotEmpty() }
        val debut = System.nanoTime()
        compose.onNodeWithText("Tout ouvrir").performScrollTo().performClick()
        // the tree is built on a background thread, below the form: scroll the lazy list to its first file
        compose.waitUntil(20_000) {
            runCatching {
                compose.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasText("Fichier 0000.bin", substring = true))
            }.isSuccess
        }
        val ms = (System.nanoTime() - debut) / 1_000_000
        // large margin for an emulator without graphics acceleration; a freeze counts in tens of seconds
        assertTrue("ouverture de 10 000 fichiers : $ms ms", ms < 20_000)
    }

    private fun previewSynthetique(dossiers: Int, parDossier: Int): TorrentPreview {
        val files = (0 until dossiers * parDossier).map { i ->
            TorrentFileEntry(i, "Grand torrent/Dossier %03d/Fichier %04d.bin".format(i / parDossier, i % parDossier), 1_000_000L, false)
        }
        return TorrentPreview(
            "%040x".format(dossiers * parDossier), "%040x".format(1), null, "Grand torrent", files.sumOf { it.size }, 262_144,
            (files.sumOf { it.size } / 262_144).toInt() + 1, false, emptyList(), files, ByteArray(0),
        )
    }
}
