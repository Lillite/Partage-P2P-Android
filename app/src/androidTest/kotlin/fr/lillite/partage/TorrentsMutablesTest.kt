package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.CreateRequest
import fr.lillite.partage.bittorrent.mutable.MutableLink
import fr.lillite.partage.mutable.MutableKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/**
 * LF-10, LF-11 on the phone: BitTorrent › Outils › Torrents mutables. A torrent is published under
 * the key sealed by the keystore (never kept in clear), its link is followed back, a text that is
 * no BEP 46 link is refused in plain words; captures light and dark go with the CI reports.
 */
@RunWith(AndroidJUnit4::class)
class TorrentsMutablesTest {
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
        const val PAGE = "torrents-mutables"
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

    /** Everything the test made leaves the phone: links, folder, torrents, key. */
    private fun nettoyer(e: Engines, id: String, dir: File) {
        e.torrent.mutables.subscriptions.value.forEach { runBlocking { e.torrent.mutables.unsubscribe(it.key) } }
        e.torrent.folders.list.value.forEach { e.torrent.folders.remove(it.saltHex) }
        e.torrent.publications.list.value.forEach { p ->
            runCatching { e.torrent.remove(p.torrentId, deleteFiles = false) }
            e.torrent.publications.remove(p.saltHex)
        }
        File(ctx.cacheDir, "dossier-partage").deleteRecursively()
        if (id.isNotEmpty()) runCatching { e.torrent.remove(id, deleteFiles = false) }
        dir.deleteRecursively()
        MutableKey.forget(ctx)
    }

    @Test
    fun publierSuivreEtRefuser() {
        val avant = app.prefs.settings.value
        var engines: Engines? = null
        compose.runOnUiThread { engines = vm.engines }
        val e = engines!!
        val dir = File(ctx.cacheDir, "mutable-test").apply { mkdirs() }
        var id = ""
        try {
            app.prefs.update { it.copy(bittorrent = true) }
            runCatching { compose.waitUntil(60_000) { e.torrent.isRunning } }
                .onFailure { throw AssertionError("BitTorrent pas démarré après 60 s", it) }
            File(dir, "a.bin").writeBytes(ByteArray(200_000) { (it * 7).toByte() })
            // own thread: the instrumentation thread, never the main one
            id = runBlocking { e.torrent.preview(e.torrent.createTorrent(CreateRequest(dir, addPublicTrackers = false), seed = true)).id }
            compose.waitUntil(15_000) { e.torrent.torrents.value.any { it.id == id } }

            compose.runOnUiThread { vm.openSettings("bt-mutable") }
            attendre("page Torrents mutables", hasTestTag("torrents-mutables"))
            attendre("aucun lien suivi", hasText(ctx.getString(R.string.lf_mutable_aucun_suivi)))
            deuxThemes("torrents-mutables-vide")

            // a usual magnet is no BEP 46 link: said in plain words (the field is lower than a small screen: scrolled to first)
            compose.onNode(hasTestTag("torrents-mutables")).performScrollToNode(hasTestTag("mutable-lien"))
            compose.onNode(hasTestTag("mutable-lien")).performTextReplacement("magnet:?xt=urn:btih:" + "a".repeat(40))
            compose.onNode(hasTestTag("torrents-mutables")).performScrollToNode(hasTestTag("mutable-suivre"))
            compose.onNode(hasTestTag("mutable-suivre")).performClick()
            attendre("refus", hasText(ctx.getString(R.string.lf_mutable_pas_un_lien)))

            // published under the sealed key
            // the keyboard of the link field can hide the button: the list is brought to it first
            attendre("bouton publier", hasTestTag("mutable-publier"))
            compose.onNode(hasTestTag("torrents-mutables")).performScrollToNode(hasTestTag("mutable-publier"))
            compose.onNode(hasTestTag("mutable-publier")).performClick()
            attendre("choix du torrent", hasTestTag("mutable-choix"))
            compose.onNode(hasText(e.torrent.torrents.value.first { it.id == id }.name), useUnmergedTree = true).performClick()
            compose.onNode(hasTestTag("mutable-confirmer")).performClick()
            attendre("publication", hasTestTag("mutable-publication"), ms = 30_000)
            val pub = e.torrent.publications.list.value.single()
            assertEquals(id, pub.torrentId)
            val sealed = File(ctx.filesDir, MutableKey.FILE).readBytes()
            val seed = MutableKey.seed(ctx)!!
            assertEquals(32, seed.size)
            assertNotEquals("la clé est écrite en clair", seed.toList(), sealed.toList().take(32))
            val link = e.torrent.publicationLink(pub)!!
            deuxThemes("torrents-mutables-publie")

            // LF-12: a shared folder shows with its path (the picker itself is the system's)
            val partage = File(ctx.cacheDir, "dossier-partage").apply { mkdirs() }
            // a file written less than a minute ago is still being written for the app (MutableFolders.STABLE_MS):
            // the test file is dated two minutes back, as a file left alone would be
            File(partage, "notes.txt").apply { writeText("version 1"); setLastModified(System.currentTimeMillis() - 120_000) }
            // own thread: the instrumentation thread, never the main one
            runBlocking { e.torrent.shareFolder(partage, "Dossier de test") }
            compose.waitUntil(30_000) { e.torrent.folders.list.value.isNotEmpty() }
            compose.onNode(hasTestTag("torrents-mutables")).performScrollToNode(hasTestTag("mutable-dossier-suivi"))
            attendre("dossier partagé", hasTestTag("mutable-dossier-suivi"))
            assertEquals(partage.path, e.torrent.folders.list.value.single().path)
            deuxThemes("torrents-mutables-dossier")

            // followed back from its link: kept even while the DHT of the emulator says nothing
            compose.onNode(hasTestTag("torrents-mutables")).performScrollToNode(hasTestTag("mutable-lien"))
            compose.onNode(hasTestTag("mutable-lien")).performTextReplacement(link.toMagnet())
            compose.onNode(hasTestTag("torrents-mutables")).performScrollToNode(hasTestTag("mutable-suivre"))
            compose.onNode(hasTestTag("mutable-suivre")).performClick()
            attendre("lien suivi", hasTestTag("mutable-suivi"), ms = 40_000)
            assertEquals(link.key, e.torrent.mutables.subscriptions.value.single().key)
            assertEquals(link, MutableLink.parse(e.torrent.mutables.subscriptions.value.single().magnet))
            deuxThemes("torrents-mutables-suivi")
        } finally {
            nettoyer(e, id, dir)
            app.prefs.update { avant }
        }
    }
}
