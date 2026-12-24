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
import androidx.compose.ui.test.performFirstLinkClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.vuze.chat.MsgSyncRoom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * LF-20: the page of BiglyBT's chat rooms and one room open, our message in it, a link that opens
 * only through the confirmation of its real address, and the room when the setting is off.
 * Captures light and dark go with the CI reports (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class ChatBiglyBtEcranTest {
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
    fun salonsSalonLienConfirmeEtCoupure() {
        val avant = app.prefs.settings.value
        var engines: Engines? = null
        compose.runOnUiThread { engines = vm.engines }
        // the general rooms are only shown: the message goes to a room of this test alone, never to BiglyBT's users
        val general = "BiglyBT: General: Help"
        val salon = "Partage P2P: essai: " + java.util.UUID.randomUUID()
        try {
            app.prefs.update { it.copy(bittorrent = true) }
            runCatching { compose.waitUntil(60_000) { engines!!.torrent.isRunning } }
                .onFailure { throw AssertionError("BitTorrent pas démarré après 60 s", it) }
            // the chat starts with the Vuze DHT (checked every 15 s), at once here
            engines!!.applyVuzeDht()
            runCatching { compose.waitUntil(60_000) { engines!!.chat() != null } }
                .onFailure { throw AssertionError("chat BiglyBT pas démarré : ${engines!!.chatWhy()}", it) }

            compose.runOnUiThread { vm.openSettings("bt-chat") }
            attendre("page des salons", hasTestTag("chat-bt-salons"))
            attendre("salon général d'aide", hasText(general))
            assertTrue("salon d'essai ouvert", engines!!.joinChat(salon))
            attendre("salon d'essai dans la liste", hasText(salon))
            deuxThemes("chat-biglybt-salons")

            compose.onNode(hasText(salon)).performClick()
            attendre("salon ouvert", hasTestTag("chat-bt-pseudo"))
            assertTrue("salon rejoint et gardé", salon in engines!!.chatStore.rooms())
            // our own message shows at once, its link stays plain until confirmed
            assertEquals(MsgSyncRoom.Sent.SENT, engines!!.chat()!!.post(salon, "essai", "https://example.org/page"))
            attendre("notre message", hasText("https://example.org/page"), ms = 20_000)
            deuxThemes("chat-biglybt-salon")
            // the line can be drawn anew (its state changes once sent): a tap during that is tapped again
            // on a loaded emulator a tap can last past the long-press delay and open the line's menu instead
            // (the line copies and blocks on a long press): the menu is closed and the tap made again
            val copier = hasText(ctx.getString(R.string.chat_bt_copier))
            repeat(5) {
                if (vm.webLink.value != null) return@repeat
                if (compose.onAllNodes(copier).fetchSemanticsNodes().isNotEmpty()) {
                    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    compose.waitForIdle()
                }
                // the link itself, where it is drawn (not the middle of the line)
                compose.onNode(hasText("https://example.org/page"), useUnmergedTree = true).performFirstLinkClick()
                runCatching { compose.waitUntil(5_000) { vm.webLink.value != null } }
            }
            assertEquals("le lien attend la confirmation de son adresse", "example.org", vm.webLink.value?.host)
            compose.runOnUiThread { vm.closeWebLink() }

            // turned off: the room says why
            app.prefs.update { it.copy(bt = engines!!.btSettings().copy(vuzeChat = false)) }
            engines!!.applyVuzeDht()
            attendre("raison de l'arrêt", hasText(ctx.getString(R.string.chat_bt_off)), ms = 20_000)
            deuxThemes("chat-biglybt-coupe")
        } finally {
            engines?.leaveChat(salon)
            app.prefs.update { avant }
            engines?.applyVuzeDht()
        }
    }
}
