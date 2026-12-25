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
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.vuze.i2p.VuzeI2pChat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * LF-19: the « Anonyme (I2P) » switch of BiglyBT's chat: greyed with what to do while I2P is off,
 * then, once I2P runs, the suggested rooms marked « (I2P) » and a room typed in opened on the anonymous
 * network (its name marked, the note that no IP address shows), the public room of that name left alone.
 * The anonymous destination may still be building its tunnels: the room is shown whatever its state.
 * Captures light and dark go with the CI reports.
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
            // through the engines, like the settings page: prefs alone do not reach BitTorrent's settings
            app.prefs.update { it.copy(bittorrent = true, bt = engines!!.btSettings().copy(vuzeChat = true, i2pBuiltIn = false)) }
            engines!!.applySettings()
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
            engines!!.applySettings()
            // the engine takes the new settings on its own thread: asked again until it does
            runCatching {
                compose.waitUntil(45_000) {
                    engines!!.applyVuzeDht()
                    engines!!.chatAnonymousAvailable()
                }
            }.onFailure { throw AssertionError("chat anonyme pas lancé : ${engines!!.chatWhy(cle)}", it) }
            attendre("interrupteur disponible", hasText(ctx.getString(R.string.chat_i2p_interrupteur_aide)))
            val bouton = compose.onNode(isToggleable() and hasAnyAncestor(interrupteur), useUnmergedTree = true)
            bouton.assertIsEnabled()
            bouton.performClick()
            // the suggested rooms are now the anonymous network's
            attendre("salons suggérés marqués I2P", hasText(ctx.getString(R.string.chat_i2p_nom, "BiglyBT: General: Help")))
            deuxThemes("chat-i2p-salons")
            // a room of this test alone, typed in: it opens on the anonymous network, never the public one
            compose.onNode(hasTestTag("chat-bt-salons")).performScrollToNode(hasTestTag("chat-bt-autre"))
            compose.onNode(hasTestTag("chat-bt-autre")).performTextInput(salon)
            compose.onNode(hasText(ctx.getString(R.string.chat_bt_ouvrir))).performClick()
            val nom = ctx.getString(R.string.chat_i2p_nom, salon)
            attendre("salon anonyme ouvert", hasText(ctx.getString(R.string.chat_i2p_anonyme)))
            attendre("son nom marqué I2P", hasText(nom))
            assertFalse("le salon public du même nom n'est pas rejoint", salon in engines!!.chatStore.rooms())
            deuxThemes("chat-i2p-salon")
        } finally {
            engines?.leaveChat(cle)
            app.prefs.update { avant }
            runCatching { engines?.applySettings() }
            engines?.applyVuzeDht()
            // the built-in router runs in its own process: the next tests start only once it has saved and ended,
            // so that its tunnels do not slow them down (heavy on an emulator)
            val am = ctx.getSystemService(android.app.ActivityManager::class.java)
            runCatching {
                compose.waitUntil(40_000) {
                    am.runningAppProcesses.orEmpty().none { it.processName == ctx.packageName + ":i2p" }
                }
            }
        }
    }
}
