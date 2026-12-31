package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.security.LockMode
import fr.lillite.partage.security.LockState
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket

/** CF-78 : « Seulement pour les messages » vaut sur chaque page qui montre des messages, et rien d'autre n'attend. */
@RunWith(AndroidJUnit4::class)
class VerrouMessagesTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AutorisationsAccordees()).around(AssistantDejaVu()).around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val avant = app.prefs.settings.value

    @Volatile private var reponse: ((Boolean) -> Unit)? = null

    @Before
    fun question() { LockState.questionForTests = { reponse = it } }

    @After
    fun remettre() {
        LockState.questionForTests = null
        app.prefs.update { avant }
    }

    private fun present(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun attendre(m: SemanticsMatcher) {
        runCatching { compose.waitUntil(ATTENTE_MS) { present(m) } }.onFailure { throw AssertionError("absent : ${m.description}", it) }
    }

    private fun verrouiller() {
        app.prefs.update { it.copy(appLock = LockMode.MESSAGES.name, appLockDelayS = 0) }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitUntil(ATTENTE_MS) { LockState.locked.value }
        compose.waitForIdle()
    }

    private fun verifierVerrouille(vararg caches: SemanticsMatcher) {
        caches.forEach { m -> assertTrue("visible malgré le verrou : ${m.description}", !present(m)) }
        attendre(VERROUILLE)
    }

    private fun deverrouiller() {
        compose.onNode(hasText("Déverrouiller")).performClick()
        compose.waitUntil(ATTENTE_MS) { reponse != null }
        compose.runOnUiThread { reponse!!(true) }
        compose.waitUntil(ATTENTE_MS) { !present(VERROUILLE) }
    }

    private fun ongletEmule(nom: String) {
        compose.runOnUiThread { vm.goTo(Tabs.EMULE) }
        attendre(hasText(nom))
        compose.onNode(hasText(nom) and isSelectable()).performScrollTo().performClick()
    }

    private fun capturer(nom: String) {
        for ((theme, suffixe) in listOf("light" to "clair", "dark" to "sombre")) {
            app.prefs.update { it.copy(theme = theme) }
            compose.waitForIdle()
            val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
            TestStorage().openOutputFile("captures/$nom-$suffixe.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun lesMessagesEtLeSpamDesClientsAttendent() {
        val communaute = app.engines.ed2k.community
        communaute.sendMessage("192.0.2.1", 4662, "Contact-essai", "texte-essai")
        try {
            ongletEmule("Clients")
            val message = hasText("texte-essai", substring = true)
            val contact = hasText("Contact-essai", substring = true)
            val spam = hasText("Spam (", substring = true)
            attendre(message)
            assertTrue(present(spam))
            verrouiller()
            verifierVerrouille(message, contact, spam)
            // le reste de la page sert toujours
            compose.onNode(hasText("Ajouter un ami")).assertIsDisplayed()
            capturer("clients-messages-verrouilles")
            deverrouiller()
            attendre(message)
        } finally {
            communaute.conversations.value.filter { it.host.startsWith("192.0.2.") }.forEach { communaute.forget(it.key) }
        }
    }

    @Test
    fun leChatIrcAttend() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { serveur ->
            serveur.soTimeout = 30_000
            app.engines.stop()
            app.prefs.update {
                it.copy(
                    bittorrent = false, ed2k = false, kad = false, vpnKillSwitch = false,
                    emule = it.emule.copy(ircEnabled = true, ircServer = "127.0.0.1", ircPort = serveur.localPort, ircTls = false),
                )
            }
            app.engines.start()
            try {
                serveur.accept().use { client ->
                    client.getOutputStream().apply { write(":essai 001 essai :ligne-essai\r\n".toByteArray()) }.flush()
                    ongletEmule("IRC")
                    val ligne = hasText("ligne-essai", substring = true)
                    attendre(ligne)
                    verrouiller()
                    verifierVerrouille(ligne, hasTestTag("irc-emule"))
                    deverrouiller()
                    attendre(ligne)
                }
            } finally {
                app.engines.stop()
            }
        }
    }

    @Test
    fun unSalonAttendEtLeBrouillonRevient() {
        compose.runOnUiThread { vm.openSettings("bt-chat") }
        attendre(hasTestTag("chat-bt-salons"))
        compose.onNode(hasTestTag("chat-bt-salons")).performScrollToNode(hasTestTag("chat-bt-autre"))
        compose.onNode(hasTestTag("chat-bt-autre")).performTextInput(SALON)
        compose.onNode(hasTestTag("chat-bt-salons")).performScrollToNode(hasText("Ouvrir"))
        compose.onNode(hasText("Ouvrir")).performClick()
        attendre(hasTestTag("chat-bt"))
        try {
            compose.onNode(hasTestTag("chat-bt-texte")).performTextInput("brouillon-essai")
            verrouiller()
            verifierVerrouille(hasTestTag("chat-bt"))
            deverrouiller()
            attendre(hasText("brouillon-essai"))
        } finally {
            app.engines.leaveChat(SALON)
        }
    }

    private companion object {
        val VERROUILLE = hasTestTag("messages-verrouilles")
        const val SALON = "Partage P2P: essai: verrou"
        const val ATTENTE_MS = 20_000L
    }
}
