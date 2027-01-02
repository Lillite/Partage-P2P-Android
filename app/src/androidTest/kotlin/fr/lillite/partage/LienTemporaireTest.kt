package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.ui.WebShareDialog
import fr.lillite.partage.ui.WebSharesSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/**
 * LE-36 on the phone: a temporary link made from a finished file's dialog (count, network), its
 * address fetched for real with a resumed « Range », then listed and revoked on the web interface's page.
 */
@RunWith(AndroidJUnit4::class)
class LienTemporaireTest {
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

    private fun jusqua(etape: String, ms: Long, ok: () -> Boolean) {
        runCatching { compose.waitUntil(ms) { ok() } }.onFailure { throw AssertionError("$etape : pas après ${ms / 1000} s", it) }
    }

    /** Off the main thread, as the screens apply the settings. */
    private fun horsDuFil(action: () -> Unit) {
        var erreur: Throwable? = null
        val t = Thread { runCatching(action).onFailure { erreur = it } }.apply { start() }
        t.join(60_000)
        assertFalse("toujours en cours après 60 s", t.isAlive)
        erreur?.let { throw AssertionError("hors du fil principal", it) }
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private var rendu = 0

    // a new key gives each call a fresh screen (setContent on the same activity keeps the composition)
    private fun theme(sombre: Boolean, contenu: @androidx.compose.runtime.Composable () -> Unit) {
        val k = ++rendu
        compose.runOnUiThread {
            compose.activity.setContent { key(k) { MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) { contenu() } } }
        }
    }

    private fun texte(tag: String): String = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()
        .firstNotNullOf { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } }

    /** One GET on the link, from the loopback: the code, the « Content-Range » and the body. */
    private fun telecharger(url: String, range: String? = null): Triple<Int, String?, ByteArray> {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        range?.let { c.setRequestProperty("Range", it) }
        val code = c.responseCode
        val body = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        return Triple(code, c.getHeaderField("Content-Range"), body)
    }

    @Test
    fun le36LienDepuisUnFichierFiniPuisRevoque() {
        val avant = app.prefs.settings.value
        var engines: Engines? = null
        compose.runOnUiThread { engines = vm.engines }
        val e = engines!!
        val port = java.net.ServerSocket(0).use { it.localPort }
        val fichier = File(app.cacheDir, "lien-temporaire/film d'essai.bin").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(100_000) { (it % 251).toByte() })
        }
        val avantLiens = e.webShares.list.value.map { it.token }.toSet()
        try {
            app.prefs.update { it.copy(bittorrent = true, webUi = true, webUiPort = port, webUiHttps = false) }
            horsDuFil { e.webUiSecrets.setPasswords("motdepasse", "") }
            horsDuFil { e.applyWebUi() }
            jusqua("interface web en marche", 90_000) { e.webUiRunning }

            listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
                theme(sombre) { WebShareDialog(vm, fichier, "a".repeat(40)) {} }
                attendre("dialogue du lien", hasTestTag("partage-creer"))
                capturer("lien-temporaire-choix-$nom")
            }
            compose.onNode(hasTestTag("partage-max"), useUnmergedTree = true).performTextReplacement("1")
            compose.onNode(hasTestTag("partage-creer")).performClick()
            attendre("lien créé", hasTestTag("partage-adresse") or hasTestTag("partage-sans-reseau"), 30_000)
            capturer("lien-temporaire-pret-sombre")
            val token = e.webShares.list.value.map { it.token }.single { it !in avantLiens }
            // an emulator without any network shows no address: the link is made all the same
            if (compose.onAllNodes(hasTestTag("partage-adresse"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
                val shown = texte("partage-adresse")
                assertTrue(shown, Regex("^http://[0-9.]+:$port/s/$token$").matches(shown))
            }
            // fetched from the loopback, which the allowed networks hold
            val url = "http://127.0.0.1:$port/s/$token"
            val premier = telecharger(url, "bytes=0-9999")
            assertEquals(206, premier.first)
            assertEquals("bytes 0-9999/100000", premier.second)
            assertTrue(premier.third.contentEquals(fichier.readBytes().copyOfRange(0, 10_000)))
            // the same address resumes past the count of one
            val reste = telecharger(url, "bytes=10000-")
            assertEquals(206, reste.first)
            assertEquals(90_000, reste.third.size)
            // the server counts a download once its last byte is written (after the flush): the
            // client can have read it all just before, so the count is awaited, never read at once
            jusqua("téléchargement compté", 10_000) { e.webShares.list.value.first { it.token == token }.used == 1 }
            val lien = e.webShares.list.value.first { it.token == token }
            assertEquals(1, lien.used)
            assertEquals("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", lien.torrentId)
            assertFalse(lien.anyNetwork)

            // listed on Réglages › Interface web, then revoked
            listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
                theme(sombre) { Column { WebSharesSection(vm) } }
                attendre("lien listé", hasTestTag("partage-$token"))
                capturer("lien-temporaire-liste-$nom")
            }
            compose.onNode(hasTestTag("partage-revoquer") and hasAnyAncestor(hasTestTag("partage-$token"))).performClick()
            jusqua("lien révoqué", 10_000) { e.webShares.list.value.none { it.token == token } }
            assertEquals(404, telecharger(url).first)
        } finally {
            e.webShares.list.value.filter { it.token !in avantLiens }.forEach { e.webShares.revoke(it.token) }
            app.prefs.update { avant }
            horsDuFil { e.applyWebUi() }
            fichier.parentFile?.deleteTree()
        }
    }
}
