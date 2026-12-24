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
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * LH-11, LH-12, LH-17: the Tribler node on BitTorrent's « Connexion avancée » page, with its state, what
 * Tribler peers see of a search, and, when the setting is off, why it stops in plain words; then the
 * « Tribler » source in the search. Captures light and dark go with the CI reports
 * (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class TriblerEcranTest {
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
        runCatching { compose.waitUntil(ms) { compose.onAllNodes(attendu, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
            .onFailure { throw AssertionError("$etape : ${attendu.description} absent après ${ms / 1000} s", it) }
        compose.waitForIdle()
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

    private fun tunnelsEnMarche(engines: Engines) {
        runCatching { compose.waitUntil(20_000) { engines.triblerView().tunnels?.running == true } }
            .onFailure { throw AssertionError("tunnels pas démarrés : ${engines.triblerView().tunnels?.missing}", it) }
    }

    @Test
    fun etatViepriveeEtRaisonDeLArret() {
        val avant = app.prefs.settings.value
        var engines: Engines? = null
        compose.runOnUiThread { engines = vm.engines }
        try {
            app.prefs.update { it.copy(bittorrent = true) }
            runCatching { compose.waitUntil(60_000) { engines!!.torrent.isRunning } }
                .onFailure { throw AssertionError("BitTorrent pas démarré après 60 s", it) }
            engines!!.tribler.apply() // off the main thread: it opens the node's socket
            // the node runs with its key and port (the walk itself needs Internet, not asked here)
            runCatching { compose.waitUntil(20_000) { engines!!.triblerView().status != null } }
                .onFailure { throw AssertionError("nœud Tribler pas démarré : ${engines!!.triblerView().block}", it) }
            val port = engines!!.triblerView().status!!.port
            assertTrue("port $port", port in 1..65_535)
            // the « Tribler » source is offered to the search while its node runs
            assertTrue(engines!!.searchSources(null, emule = false, bittorrent = true).any { it.name == "Tribler" })
            compose.runOnUiThread { vm.openSettings("bt-connexion-avancee") }
            attendre("page Connexion avancée", hasTestTag("connexion-avancee"))
            compose.onNode(hasTestTag("connexion-avancee")).performScrollToNode(hasTestTag("tribler"))
            attendre("section Tribler", hasText(ctx.getString(R.string.tribler_titre)))
            attendre("état du nœud", hasText(ctx.getString(R.string.tribler_marche, port)))
            // LH-18: when the searches go through a circuit, the page says so instead
            attendre("ce que voient les pairs", hasText(ctx.getString(R.string.tribler_vie_privee)) or hasText(ctx.getString(R.string.tribler_vie_privee_tunnel)))
            deuxThemes("tribler")

            // LH-17: the tunnels run with the node (the engine is in the APK), and we carry nothing for others by default
            tunnelsEnMarche(engines!!)
            compose.onNode(hasTestTag("connexion-avancee")).performScrollToNode(hasTestTag("tribler-relais"))
            attendre("circuits et relais", hasTestTag("tribler-relais") and hasText(ctx.getString(R.string.tribler_relais_off)))
            deuxThemes("tribler-tunnels")

            // the same key and port at the next start
            val cle = java.io.File(ctx.filesDir, fr.lillite.partage.tribler.TriblerHost.KEY_FILE).readBytes()
            // turned off in the settings: the page says so (the engine checks every 15 s)
            val bt = engines!!.btSettings()
            app.prefs.update { it.copy(bt = bt.copy(tribler = false)) }
            engines!!.tribler.apply()
            val arret = ctx.getString(R.string.tribler_arret, ctx.getString(R.string.tribler_pourquoi_reglage))
            attendre("raison de l'arrêt", hasText(arret), ms = 20_000)
            assertTrue(engines!!.searchSources(null, emule = false, bittorrent = true).none { it.name == "Tribler" })
            deuxThemes("tribler-arrete")
            app.prefs.update { it.copy(bt = bt) }
            engines!!.tribler.apply()
            assertTrue(engines!!.triblerView().status?.port == port)
            assertTrue(cle.contentEquals(java.io.File(ctx.filesDir, fr.lillite.partage.tribler.TriblerHost.KEY_FILE).readBytes()))
        } finally {
            app.prefs.update { avant }
            engines?.tribler?.apply()
        }
    }
}
