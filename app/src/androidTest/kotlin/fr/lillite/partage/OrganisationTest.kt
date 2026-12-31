package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.BtAddPreset
import fr.lillite.partage.bittorrent.BtOrganizeSettings
import fr.lillite.partage.bittorrent.BtRule
import fr.lillite.partage.bittorrent.CreateRequest
import fr.lillite.partage.bittorrent.TorrentFileEntry
import fr.lillite.partage.bittorrent.TorrentPreview
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.ui.AddTorrentScreen
import fr.lillite.partage.ui.FileTool
import fr.lillite.partage.ui.FileToolDialog
import fr.lillite.partage.ui.OrganizeScreen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/**
 * Lot 3a : la page « Organisation » en clair et en sombre (LC-23, LC-24, LC-25), les préréglages
 * et l'avertissement de faux à l'ajout (LC-12, LC-13), le texte d'un .nfo (LC-16) et l'ordre des
 * fichiers d'un vrai torrent (LC-19).
 */
@RunWith(AndroidJUnit4::class)
class OrganisationTest {
    // v2 rule, as DetailTorrentTest (#144): the screen's coroutines stay on the test's main dispatcher
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(FilsAuEchec())
        .around(compose)

    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private var avant: BtOrganizeSettings? = null

    private fun organiser(o: BtOrganizeSettings) {
        if (avant == null) avant = vm.btSettings().organize
        vm.updateBt { it.copy(organize = o) }
        compose.waitUntil(10_000) { vm.btSettings().organize == o }
    }

    /** Waits for [condition]; a timeout names what was awaited. */
    private fun attendre(quoi: String, ms: Long = 10_000, condition: () -> Boolean) {
        try {
            compose.waitUntil(quoi, ms, condition)
        } catch (e: ComposeTimeoutException) {
            // what each window really shows at that moment, to find the cause (LC-16 seen once on Android 9)
            throw AssertionError("$quoi : rien après $ms ms ; fenêtres = ${fenetres()}", e)
        }
    }

    /** The texts of each Compose window (activity, dialogs), in order. */
    private fun fenetres(): String = runCatching {
        compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().map { racine ->
            buildList {
                fun lire(n: SemanticsNode) {
                    n.config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
                    n.children.forEach(::lire)
                }
                lire(racine)
            }
        }.toString()
    }.getOrElse { "illisible (${it.message})" }

    @After fun remettre() { avant?.let { a -> vm.updateBt { it.copy(organize = a) } } }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private var rendu = 0

    // setContent on the same activity keeps the composition (and a scrolled list state):
    // a new key gives each call a fresh screen, scrolled to the top.
    private fun theme(sombre: Boolean, contenu: @androidx.compose.runtime.Composable () -> Unit) {
        val k = ++rendu
        compose.runOnUiThread {
            compose.activity.setContent { key(k) { MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) { contenu() } } }
        }
    }

    @Test
    fun lc23Lc24Lc25PageOrganisationClairEtSombre() {
        organiser(
            BtOrganizeSettings(
                excludePatterns = listOf("*.exe"),
                rules = listOf(BtRule("Séries", nameContains = "S01", setCategory = "Séries")),
                presets = listOf(BtAddPreset("Films en pause", category = "Films", startPaused = true)),
            ),
        )
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            theme(sombre) { OrganizeScreen(vm, vm.btSettings()) }
            attendre("titre Dossiers affiché") { compose.onAllNodesWithText("Dossiers").fetchSemanticsNodes().isNotEmpty() }
            capturer("organisation-1-dossiers-$nom")
            listOf("Fin des téléchargements", "Règles d'ajout (LC-9)", "Préréglages d'ajout (LC-13)").forEachIndexed { i, titre ->
                compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(titre))
                capturer("organisation-${i + 2}-$nom")
            }
            compose.onNodeWithText("Séries").assertExists()
            compose.onNodeWithText("Films en pause").assertExists()
        }
        // LC-24: the whole line toggles the switch, and the choice is kept
        theme(false) { OrganizeScreen(vm, vm.btSettings()) }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Suffixe « .!pp » pendant le téléchargement (LC-5)"))
        compose.onNodeWithText("Suffixe « .!pp » pendant le téléchargement (LC-5)").performClick()
        attendre("suffixe activé par un appui sur la ligne") { vm.btSettings().organize.partSuffix }
    }

    @Test
    fun lc12Lc13FauxEtPreReglagesALAjout() {
        organiser(BtOrganizeSettings(fakeWarnings = true, presets = listOf(BtAddPreset("Films", category = "Films", tags = setOf("hd")))))
        val files = listOf(
            TorrentFileEntry(0, "Grand.Film.2024.1080p.BluRay/Grand.Film.2024.1080p.BluRay.mkv.exe", 2_000_000L, false),
            TorrentFileEntry(1, "Grand.Film.2024.1080p.BluRay/password.txt", 100L, false),
        )
        val preview = TorrentPreview("%040x".format(77), "%040x".format(77), null, "Grand.Film.2024.1080p.BluRay", 2_000_100L, 262_144, 8, false, emptyList(), files, ByteArray(0))
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            theme(sombre) { AddTorrentScreen(vm, MainViewModel.AddRequest(null, preview.name, preview)) }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Attention", substring = true).fetchSemanticsNodes().isNotEmpty() }
            capturer("ajout-faux-et-prereglages-$nom")
        }
        compose.onNodeWithText("Films").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("hd", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun lc16Lc19TexteNfoEtOrdreDesFichiers() {
        val racine = File(compose.activity.cacheDir, "lot3a/Paquet").apply { deleteTree()
            mkdirs() }
        File(racine, "a.bin").writeBytes(ByteArray(200_000) { it.toByte() })
        File(racine, "b.bin").writeBytes(ByteArray(200_000) { (it * 7).toByte() })
        val nfo = File(racine, "infos.nfo").apply { writeText("Version de test\nLot 3a") }
        val octets = runBlocking { vm.bt.createTorrent(CreateRequest(racine, addPublicTrackers = false), seed = true) }
        val id = vm.bt.preview(octets).id
        attendre("torrent créé avec ses 3 fichiers", 30_000) { vm.bt.detail(id)?.files?.size == 3 }
        val d = vm.bt.detail(id)!!
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            theme(sombre) { FileToolDialog(vm, id, d, racine.parent!!, FileTool.Text(nfo)) {} }
            attendre("texte du .nfo affiché ($nom)") { compose.onAllNodesWithText("Lot 3a", substring = true).fetchSemanticsNodes().isNotEmpty() }
            capturer("fichier-nfo-$nom")
            theme(sombre) { FileToolDialog(vm, id, d, racine.parent!!, FileTool.Order) {} }
            attendre("ordre des fichiers affiché ($nom)") { compose.onAllNodesWithText("1. a.bin").fetchSemanticsNodes().isNotEmpty() }
            capturer("fichiers-ordre-$nom")
        }
        // b.bin first: it gets the highest priority
        compose.onNodeWithContentDescription("Descendre a.bin").performClick()
        compose.onNodeWithText("Appliquer").performClick()
        // priorities are indexed like the torrent's files, pad files included (hybrid torrent)
        val a = d.files.first { it.path.endsWith("a.bin") }.index
        val b = d.files.first { it.path.endsWith("b.bin") }.index
        attendre("priorité de b.bin ($b) au-dessus de a.bin ($a)") { vm.bt.filePriorities(id).let { p -> p.size > maxOf(a, b) && p[b].value > p[a].value } }
        assertEquals(3, d.files.size)
    }
}
