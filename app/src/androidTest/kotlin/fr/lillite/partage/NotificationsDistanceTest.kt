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
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.notify.NotifySecrets
import fr.lillite.partage.notify.RemoteNotify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/**
 * Lot 4d on the phone: the token and the e-mail password sealed by the real Android Keystore
 * (LE-47, LE-49), the « Notifications à distance » page with its events, Telegram and e-mail
 * parts (LE-46..LE-50), a provider preset filling the server, light and dark captures.
 */
@RunWith(AndroidJUnit4::class)
class NotificationsDistanceTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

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

    /** Off the main thread, as the page does: the Keystore never runs there. */
    private fun horsDuFil(action: () -> Unit) {
        var erreur: Throwable? = null
        Thread { runCatching(action).onFailure { erreur = it } }.apply { start() }.join()
        erreur?.let { throw it }
    }

    @Test
    fun secretsScellesEtPage() {
        val token = "123456789:AAH-abcdefghijklmnopqrstuvwxyz012345"
        val avant = app.prefs.settings.value
        try {
            // LE-47, LE-49: sealed by the Keystore, never in clear on disk
            horsDuFil { RemoteNotify.secrets.save(telegramToken = token, smtpPassword = "mdp-appli-essai") }
            val disque = File(app.filesDir, NotifySecrets.FILE).readBytes().decodeToString()
            assertFalse("jeton en clair sur le disque", disque.contains("AAH-abc") || disque.contains("mdp-appli-essai"))
            app.prefs.update { it.copy(telegramChat = 424242L) }

            compose.runOnUiThread { vm.openSettings("remote-notify") }
            attendre("page Notifications à distance", hasTestTag("remote-notify"))
            attendre("sorte « terminé »", hasTestTag("rn-sorte-finished"))
            attendre("conversation choisie", hasTestTag("rn-conversation") and hasText("424242", substring = true), 20_000)
            deuxThemes("notifications-distance")

            // LE-46: an event kind turned off is kept in the settings
            compose.onNode(hasTestTag("rn-sorte-added")).performScrollTo().performClick()
            compose.waitUntil(5_000) { "added" !in app.prefs.settings.value.remoteNotifyKinds }

            // LE-49: a provider preset fills the server, the port and the security
            compose.onNode(hasTestTag("rn-fournisseur-Yahoo")).performScrollTo().performClick()
            compose.waitUntil(5_000) { app.prefs.settings.value.smtpHost == "smtp.mail.yahoo.com" }
            assertEquals(465, app.prefs.settings.value.smtpPort)
            assertTrue(app.prefs.settings.value.smtpTls)
            compose.onNode(hasTestTag("rn-mail-essai")).performScrollTo()
            deuxThemes("notifications-distance-mail")
        } finally {
            horsDuFil { RemoteNotify.secrets.save(telegramToken = "", smtpPassword = "") }
            app.prefs.update { avant }
        }
    }
}
