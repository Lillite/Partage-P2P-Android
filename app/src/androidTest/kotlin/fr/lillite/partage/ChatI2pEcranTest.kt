package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.vuze.i2p.VuzeI2pChat
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * LF-19: the « Anonyme (I2P) » switch of BiglyBT's chat: greyed with what to do while I2P is off,
 * then a room opened on the anonymous network once I2P runs (its name marked « (I2P) », the note
 * that no IP address shows). Captures light and dark go with the CI reports.
 */
@RunWith(AndroidJUnit4::class)
class ChatI2pEcranTest {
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

    private val interrupteur = hasTestTag("chat-i2p-interrupteur")

    @Test
    fun interrupteurAnonymeEtSalonI2p() {
        val avant = app.prefs.settings.value
        var engines: Engines? = null
        compose.runOnUiThread { engines = vm.engines }
        // a room of this test alone: nothing is ever written to BiglyBT's users
        val salon = "Partage P2P: essai I2P: " + java.util.UUID.randomUUID()
        val cle = VuzeI2pChat.anonymousRoom(salon)
        try {
            app.prefs.update { it.copy(bittorrent = true, bt = engines!!.btSettings().copy(vuzeChat = true, i2pBuiltIn = false)) }
            runCatching { compose.waitUntil(60_000) { engines!!.torrent.isRunning } }
                .onFailure { throw AssertionError("BitTorrent pas démarré après 60 s", it) }
            engines!!.applyVuzeDht()

            compose.runOnUiThread { vm.openSettings("bt-chat") }
            attendre("page des salons", hasTestTag("chat-bt-salons"))
            attendre("interrupteur", interrupteur)
            attendre("ce qu'il faut faire sans I2P", hasText(ctx.getString(R.string.chat_i2p_indisponible)))
            compose.onNode(isToggleable() and hasAnyAncestor(interrupteur), useUnmergedTree = true).assertIsNotEnabled()
            deuxThemes("chat-i2p-sans-i2p")

            // I2P on: the anonymous chat runs on its own destination (it opens while the router builds its tunnels)
            app.prefs.update { it.copy(bt = engines!!.btSettings().copy(i2pBuiltIn = true)) }
            // the engine takes the new settings on its own thread: asked again until it does
            runCatching { compose.waitUntil(45_000) {
                engines!!.applyVuzeDht()
                engines!!.chatAnonymousAvailable()
            } }
                .onFailure { throw AssertionError("chat anonyme pas lancé : ${engines!!.chatWhy(cle)}", it) }
            attendre("interrupteur disponible", hasText(ctx.getString(R.string.chat_i2p_interrupteur_aide)))
            val bouton = compose.onNode(isToggleable() and hasAnyAncestor(interrupteur), useUnmergedTree = true)
            bouton.assertIsEnabled()
            bouton.performClick()
            assertTrue(engines!!.joinChat(cle))
            assertTrue("salon anonyme gardé avec sa clé", cle in engines!!.chatStore.rooms())
            val nom = ctx.getString(R.string.chat_i2p_nom, salon)
            attendre("salon anonyme dans la liste", hasText(nom))
            deuxThemes("chat-i2p-salons")

            compose.onNode(hasText(nom)).performClick()
            attendre("salon anonyme ouvert", hasText(ctx.getString(R.string.chat_i2p_anonyme)))
            attendre("son nom marqué I2P", hasText(nom))
            deuxThemes("chat-i2p-salon")
        } finally {
            engines?.leaveChat(cle)
            app.prefs.update { avant }
            engines?.applyVuzeDht()
        }
    }
}
