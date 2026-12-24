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
 * LD-43: the Vuze DHT on BitTorrent's « Connexion avancée » page, with its state and, when the
 * setting is off, why it stops in plain words; captures light and dark go with the CI reports
 * (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class DhtVuzeEcranTest {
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

    @Test
    fun etatEtRaisonDeLArret() {
        val avant = app.prefs.settings.value
        var engines: Engines? = null
        compose.runOnUiThread { engines = vm.engines }
        try {
            // the reason of the settings shows only while BitTorrent runs (« BitTorrent arrêté » comes first)
            app.prefs.update { it.copy(bittorrent = true) }
            runCatching { compose.waitUntil(60_000) { engines!!.torrent.isRunning } }
                .onFailure { throw AssertionError("BitTorrent pas démarré après 60 s", it) }
            compose.runOnUiThread { vm.openSettings("bt-connexion-avancee") }
            attendre("page Connexion avancée", hasTestTag("connexion-avancee"))
            compose.onNode(hasTestTag("connexion-avancee")).performScrollToNode(hasTestTag("dht-vuze"))
            attendre("section DHT Vuze", hasText(ctx.getString(R.string.vuze_titre)))
            attendre("état de la DHT Vuze", hasTestTag("dht-vuze-etat"))
            deuxThemes("dht-vuze")

            // turned off in the settings: the page says so (the engine checks every 15 s)
            val bt = engines!!.btSettings()
            app.prefs.update { it.copy(bt = bt.copy(vuzeDht = false)) }
            engines!!.applyVuzeDht() // off the main thread: it may close the DHT's sockets
            val arret = ctx.getString(R.string.vuze_arret, ctx.getString(R.string.vuze_pourquoi_reglage))
            attendre("raison de l'arrêt", hasText(arret), ms = 20_000)
            deuxThemes("dht-vuze-arretee")
        } finally {
            app.prefs.update { avant }
            engines?.applyVuzeDht() // back as before at once, not at the next 15 s check
        }
    }
}
