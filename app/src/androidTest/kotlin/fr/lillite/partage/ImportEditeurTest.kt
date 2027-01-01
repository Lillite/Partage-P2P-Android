package fr.lillite.partage

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.CreateRequest
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.ui.BtImportScreen
import fr.lillite.partage.ui.SimilarTab
import fr.lillite.partage.ui.TorrentEditDialog
import fr.lillite.partage.ui.TorrentsScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/**
 * Lot 5a on the device: the import page (LF-1..4), the editor of a torrent of the list and its
 * identity warning (LF-6), the « Semblables » tab (LF-8) and list + detail side by side on a wide
 * screen (LF-9); captures light and dark go with the CI reports.
 */
@RunWith(AndroidJUnit4::class)
class ImportEditeurTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(FilsAuEchec())
        .around(compose)

    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val ctx get() = compose.activity

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun attendre(quoi: String, ms: Long = 20_000, ok: () -> Boolean) = compose.waitUntil(quoi, ms) { runCatching(ok).getOrDefault(false) }

    /** The texts and test tags of every window, in order: what a failed wait saw. */
    private fun texteALEcran(): String = runCatching {
        compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().joinToString(" || ") { racine ->
            val vus = mutableListOf<String>()
            fun parcourir(n: SemanticsNode) {
                n.config.getOrNull(SemanticsProperties.TestTag)?.let { vus += "#$it" }
                n.config.getOrNull(SemanticsProperties.Text)?.forEach { vus += it.text }
                if (n.config.contains(SemanticsProperties.ProgressBarRangeInfo)) vus += "(barre de progression)"
                n.children.forEach(::parcourir)
            }
            parcourir(racine)
            vus.joinToString(", ")
        }.take(2000)
    }.getOrElse { "illisible (${it.message})" }

    private fun present(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun deuxThemes(nom: String, attendu: String, page: @Composable () -> Unit) {
        listOf(false to "clair", true to "sombre").forEach { (sombre, theme) ->
            compose.runOnUiThread {
                compose.activity.setContent {
                    MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) {
                        Surface(Modifier.fillMaxSize()) { page() }
                    }
                }
            }
            try {
                attendre("$nom ($theme) : $attendu") { present(attendu) }
            } catch (e: ComposeTimeoutException) {
                // what the page shows instead (an error, « no .torrent », a bar still turning), so the cause is in the job's log
                throw AssertionError("${e.message} ; à l'écran : ${texteALEcran()} ; dernière erreur d'export : ${vm.bt.lastExportError}", e)
            }
            capturer("$nom-$theme")
        }
    }

    /** Two torrents of the same files (the second one private, so another info-hash), seeded at once. */
    private fun deuxTorrents(test: String): Pair<String, String> {
        val racine = File(ctx.cacheDir, "lot5a-$test/Album de test").apply {
            deleteTree()
            mkdirs()
        }
        listOf("01 Ouverture.flac", "02 Final.flac").forEach { p -> File(racine, p).writeBytes(ByteArray(1_300_000) { (it * 7 + p.length).toByte() }) }
        val ids = listOf(false, true).map { prive ->
            val octets = runBlocking {
                // own thread: the test's thread, never the main one
                vm.bt.createTorrent(CreateRequest(racine, isPrivate = prive, addPublicTrackers = false, trackers = listOf(listOf("udp://tracker.example.org:6969/announce"))), seed = true)
            }
            vm.bt.preview(octets).id
        }
        attendre("deux torrents dans la liste", 30_000) { ids.all { id -> vm.torrents.value.any { it.id == id } } }
        return ids[0] to ids[1]
    }

    @Test
    fun lf1PageDImportEtDExport() {
        deuxThemes("importer-exporter", "bt-import") { BtImportScreen(vm) }
        compose.onNode(hasTestTag("import-client-qbittorrent"), useUnmergedTree = true).assertExists()
        compose.onNode(hasTestTag("export-qbt"), useUnmergedTree = true).performScrollTo().assertExists()
    }

    @Test
    fun lf6EditeurEtAvertissementDIdentite() {
        val (id, _) = deuxTorrents("lf6")
        deuxThemes("editeur-torrent", "editeur-trackers") { TorrentEditDialog(vm, id) {} }
        compose.onNode(hasText(ctx.getString(R.string.lf_editer_meme))).assertExists()
        compose.onNode(hasTestTag("editeur-prive")).performScrollTo().performClick()
        attendre("avertissement d'identité") { compose.onAllNodes(hasText(ctx.getString(R.string.lf_editer_identite))).fetchSemanticsNodes().isNotEmpty() }
        capturer("editeur-torrent-identite")
    }

    @Test
    fun lf8OngletSemblables() {
        val (id, autre) = deuxTorrents("lf8")
        assertTrue("le moteur trouve l'autre torrent", vm.bt.similarTo(id).any { it.facts.id == autre })
        deuxThemes("semblables", "semblables") { SimilarTab(vm, id) }
        compose.onAllNodes(hasText("Album de test")).onFirst().assertExists()
    }

    @Test
    fun lf9ListeEtDetailCoteACote() {
        val (id, _) = deuxTorrents("lf9")
        // a tablet's width in dp on the test phone: a smaller density (the screen is drawn as on 900 dp)
        val dp = ctx.resources.displayMetrics.widthPixels / ctx.resources.displayMetrics.density
        val echelle = (dp / 900f).coerceAtMost(1f)
        val large = Configuration(ctx.resources.configuration).apply { screenWidthDp = 900 }
        deuxThemes("tablette-liste", "liste-torrents") {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalConfiguration provides large, LocalDensity provides Density(d.density * echelle, d.fontScale)) { TorrentsScreen(vm, Modifier) }
        }
        compose.onAllNodes(hasText("Album de test")).onFirst().performClick()
        attendre("détail à côté de la liste") { present("detail-cote") }
        assertTrue("liste toujours visible", present("liste-torrents"))
        assertTrue("séparation déplaçable", present("separation"))
        capturer("tablette-liste-detail")
        assertTrue(vm.torrents.value.any { it.id == id })
    }
}
