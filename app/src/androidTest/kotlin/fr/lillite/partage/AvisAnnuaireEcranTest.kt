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
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.CreateRequest
import fr.lillite.partage.bittorrent.social.TorrentFriends
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.mutable.MutableKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/**
 * LF-13, LF-14, LF-23 on the phone: BitTorrent › Outils › Notes et avis, and Annuaire des torrents.
 * A public torrent is offered for a review and the private one never; the review is kept (and put in
 * the DHTs when they answer); the directory link is drawn from the sealed key and another member's
 * link is followed. Captures light and dark go with the CI reports.
 */
@RunWith(AndroidJUnit4::class)
class AvisAnnuaireEcranTest {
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
            for (page in listOf(PAGE, "annuaire-torrents")) { // the reviews page, then the directory page
                if (compose.onAllNodes(hasTestTag(page)).fetchSemanticsNodes().size == 1) {
                    runCatching { compose.onNode(hasTestTag(page)).performScrollToNode(attendu) }
                }
            }
            Thread.sleep(POLL_MS)
        }
        compose.waitForIdle()
    }

    private companion object {
        const val PAGE = "avis"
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
    fun noterEtSuivreSansJamaisLePrive() {
        val avant = app.prefs.settings.value
        var engines: Engines? = null
        compose.runOnUiThread { engines = vm.engines }
        val e = engines!!
        val root = File(ctx.cacheDir, "avis-test")
        root.deleteTree()
        val ids = ArrayList<String>()
        try {
            app.prefs.update { it.copy(bittorrent = true) }
            runCatching { compose.waitUntil(60_000) { e.torrent.isRunning } }
                .onFailure { throw AssertionError("BitTorrent pas démarré après 60 s", it) }
            for ((name, private) in listOf("Torrent public" to false, "Torrent prive" to true)) {
                val dir = File(root, name).apply { mkdirs() }
                File(dir, "a.bin").writeBytes(ByteArray(150_000) { (it * 5 + name.length).toByte() })
                // own thread: the instrumentation thread, never the main one
                ids += runBlocking { e.torrent.preview(e.torrent.createTorrent(CreateRequest(dir, addPublicTrackers = false, isPrivate = private), seed = true)).id }
            }
            compose.waitUntil(30_000) { e.torrent.torrents.value.count { it.id in ids && it.totalSize > 0 } == 2 }

            compose.runOnUiThread { vm.openSettings("bt-avis") }
            attendre("page Notes et avis", hasTestTag("avis"))
            attendre("torrent public proposé", hasText("Torrent public"))
            assertEquals(0, compose.onAllNodes(hasText("Torrent prive"), useUnmergedTree = true).fetchSemanticsNodes().size)
            deuxThemes("avis-liste")
            compose.onNode(hasText("Torrent public"), useUnmergedTree = true).performClick()
            attendre("panneau d'avis", hasTestTag("avis-publier"))
            compose.onNode(hasTestTag("avis-texte")).performTextReplacement("Très bon torrent, merci")
            compose.onNode(hasTestTag("avis")).performScrollToNode(hasTestTag("avis-publier"))
            compose.onNode(hasTestTag("avis-publier")).performClick()
            attendre("avis gardé", hasTestTag("avis-message"), ms = 30_000)
            assertEquals(ids[0], e.torrent.myReviews.list.value.single().torrentId)
            deuxThemes("avis-torrent")

            compose.runOnUiThread { vm.openSettings("bt-annuaire-torrents") }
            attendre("page Annuaire des torrents", hasTestTag("annuaire-torrents"))
            compose.onNode(hasTestTag("annuaire-lien")).performClick()
            attendre("lien d'annuaire", hasTestTag("annuaire-mon-lien"))
            assertTrue(TorrentFriends.keyOf(e.torrent.directoryLink(create = false)!!) != null)
            compose.onNode(hasTestTag("annuaire-torrents")).performScrollToNode(hasTestTag("annuaire-ami-lien")) // lower than a small screen
            compose.onNode(hasTestTag("annuaire-ami-lien")).performTextReplacement(TorrentFriends.link("ab".repeat(32)))
            // the keyboard opened by the field shrinks the page: the button is brought back into view first
            compose.onNode(hasTestTag("annuaire-torrents")).performScrollToNode(hasTestTag("annuaire-suivre"))
            compose.onNode(hasTestTag("annuaire-suivre")).performClick()
            attendre("membre suivi", hasTestTag("annuaire-ami"))
            // only the public torrent may be listed
            assertEquals(listOf("Torrent public"), e.torrent.listedTorrents().filter { it.name.startsWith("Torrent") }.map { it.name })
            deuxThemes("annuaire-torrents")
        } finally {
            for (id in ids) {
                runCatching { e.torrent.forgetReview(id) }
                runCatching { e.torrent.remove(id, deleteFiles = false) }
            }
            e.torrent.torrentFriends.remove("ab".repeat(32))
            root.deleteTree()
            MutableKey.forget(ctx)
            app.prefs.update { avant }
        }
    }
}
