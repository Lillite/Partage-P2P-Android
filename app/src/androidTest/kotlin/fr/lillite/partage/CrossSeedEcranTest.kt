package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.CreateRequest
import fr.lillite.partage.bittorrent.CrossSeedProposal
import fr.lillite.partage.bittorrent.CrossSeedState
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/**
 * LF-16 on the phone: BitTorrent › Outils › Cross-seed. A private torrent of the same files as a
 * finished one, under another folder name, is proposed; « Add » checks every piece and seeds it from
 * the files already there, without a byte downloaded. Captures light and dark go with the CI reports.
 */
@RunWith(AndroidJUnit4::class)
class CrossSeedEcranTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val ctx get() = compose.activity

    private fun attendre(etape: String, attendu: SemanticsMatcher, ms: Long = 15_000) {
        // the page is a lazy list: a line below the screen (or under the keyboard) is not drawn
        // until the list is scrolled to it, so each try also scrolls the page there
        val fin = System.currentTimeMillis() + ms
        while (compose.onAllNodes(attendu, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
            if (System.currentTimeMillis() > fin) throw AssertionError("$etape : ${attendu.description} absent après ${ms / 1000} s")
            if (compose.onAllNodes(hasTestTag(PAGE)).fetchSemanticsNodes().size == 1) {
                runCatching { compose.onNode(hasTestTag(PAGE)).performScrollToNode(attendu) }
            }
            Thread.sleep(POLL_MS)
        }
        compose.waitForIdle()
    }

    private companion object {
        const val PAGE = "cross-seed"
        const val POLL_MS = 250L
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun deuxThemes(nom: String) {
        app.prefs.update { it.copy(theme = "light") }
        capturer("$nom-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("$nom-sombre")
    }

    @Test
    fun proposerPuisAjouterSansTelecharger() {
        val avant = app.prefs.settings.value
        var engines: Engines? = null
        compose.runOnUiThread { engines = vm.engines }
        val e = engines!!
        val root = File(ctx.cacheDir, "cross-seed-test")
        root.deleteTree()
        root.mkdirs()
        val ids = ArrayList<String>()
        try {
            app.prefs.update { it.copy(bittorrent = true) }
            runCatching { compose.waitUntil(60_000) { e.torrent.isRunning } }
                .onFailure { throw AssertionError("BitTorrent pas démarré après 60 s", it) }
            val film = ByteArray(600_000) { (it * 7).toByte() }
            val owned = File(root, "Mon.Film.2024").apply { mkdirs() }
            File(owned, "Mon.Film.2024.mkv").writeBytes(film)
            // own thread: the instrumentation thread, never the main one
            val ownedId = runBlocking { e.torrent.preview(e.torrent.createTorrent(CreateRequest(owned, addPublicTrackers = false), seed = true)).id }
            ids += ownedId
            compose.waitUntil(30_000) { e.torrent.torrents.value.any { it.id == ownedId && it.progress >= 1f } }
            val other = File(root, "src/Mon Film 2024 [VF]").apply { mkdirs() }
            File(other, "Mon Film 2024.mkv").writeBytes(film)
            // own thread: the instrumentation thread, never the main one
            val bytes = runBlocking { e.torrent.createTorrent(CreateRequest(other, addPublicTrackers = false, isPrivate = true, sourceTag = "ESSAI"), seed = false) }
            val id = e.torrent.preview(bytes).id
            ids += id
            other.parentFile!!.deleteTree()
            e.torrent.crossSeeds.put(CrossSeedProposal(id, ownedId, "Mon Film 2024 VF", "Indexeur d'essai", film.size.toLong()), bytes)

            compose.runOnUiThread { vm.openSettings("bt-crossseed") }
            attendre("page Cross-seed", hasTestTag("cross-seed"))
            attendre("proposition", hasTestTag("cross-$id"))
            deuxThemes("cross-seed-propose")

            compose.onNode(hasText(ctx.getString(R.string.lf_cross_ajouter)), useUnmergedTree = true).performClick()
            attendre("ajout vérifié", hasText(ctx.getString(R.string.lf_cross_ajoute)), ms = 60_000)
            assertEquals(CrossSeedState.ADDED, e.torrent.crossSeeds.proposals.value.first { it.id == id }.state)
            // the list of torrents is refreshed about once a second: the engine judged it complete just before
            runCatching { compose.waitUntil(10_000) { e.torrent.torrents.value.any { it.id == id && it.progress >= 1f } } }
                .onFailure { throw AssertionError("torrent ajouté pas complet dans la liste : ${e.torrent.torrents.value.firstOrNull { it.id == id }}", it) }
            assertEquals(film.toList(), File(owned, "Mon.Film.2024.mkv").readBytes().toList())
            deuxThemes("cross-seed-ajoute")
        } finally {
            ids.forEach { runCatching { e.torrent.remove(it, deleteFiles = false) } }
            ids.forEach { runCatching { e.torrent.crossSeedIgnore(it) } }
            root.deleteTree()
            app.prefs.update { avant }
        }
    }
}
