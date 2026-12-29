package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.security.SelfSignedCert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.net.URI
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Lot 4a on the phone itself: the passwords of an older settings file sealed by the Keystore and
 * taken out of the settings (LE-8), HTTPS on a key made in the Android Keystore that the handshake
 * really signs with (LE-3), the qBittorrent API over it with the password and with an API key
 * (LE-5, LE-14), the mDNS announce (LE-12), and the « Interface web » page light and dark (LE-13).
 */
@RunWith(AndroidJUnit4::class)
class InterfaceWebTest {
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

    /** Off the main thread, as the screens apply the settings; its error fails the test here. */
    private fun horsDuFil(action: () -> Unit) {
        var erreur: Throwable? = null
        val t = Thread { runCatching(action).onFailure { erreur = it } }.apply { start() }
        t.join(60_000)
        assertFalse("réglages toujours en cours d'application après 60 s", t.isAlive)
        erreur?.let { throw AssertionError("application des réglages", it) }
    }

    /** The device's interfaces that are up, and whether they carry multicast (mDNS needs it). */
    private fun interfaces(): String = java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
        .joinToString { "${it.name}${if (it.supportsMulticast()) "+multicast" else ""}" }

    /**
     * A network known to Android that carries multicast, the only kind on which an mDNS announce can
     * go out. The interfaces alone do not tell: in airplane mode the emulator's eth0 may stay up while
     * Android has no network at all, and then it keeps the request waiting.
     */
    @Suppress("DEPRECATION")
    private fun multicast(): Boolean {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val connus = cm.allNetworks.mapNotNull { cm.getLinkProperties(it)?.interfaceName }.toSet()
        return java.net.NetworkInterface.getNetworkInterfaces().toList().any { it.name in connus && it.isUp && !it.isLoopback && it.supportsMulticast() }
    }

    /** What Android's NSD service said, to read why an announce got no answer. */
    private fun journalNsd(): String {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("logcat -d -v brief NsdService:V MdnsAdvertiser:V MdnsInterfaceAdvertiser:V MdnsSocketProvider:V NsdManager:V *:S")
        val text = android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
        return text.lines().takeLast(40).joinToString("\n")
    }

    private fun jusqua(etape: String, ms: Long, detail: () -> String = { "" }, ok: () -> Boolean) {
        runCatching { compose.waitUntil(ms) { ok() } }.onFailure { throw AssertionError(lisible("$etape : pas après ${ms / 1000} s${detail()}"), it) }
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

    /** The served certificate is read, then trusted alone: what a browser does once its user accepted it. */
    private fun servedCertificate(port: Int): X509Certificate {
        var seen: X509Certificate? = null
        val record = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                seen = chain[0]
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(record), null) }
        avecJournal { (ctx.socketFactory.createSocket("127.0.0.1", port) as javax.net.ssl.SSLSocket).use { it.startHandshake() } }
        return seen!!
    }

    /**
     * A message the test report can hold: the server's journal may quote the first bytes of a
     * connection (0x16 for a TLS hello), which the XML of the results refuses, and then no result
     * is read at all. Control characters are written « \uXXXX ».
     */
    private fun lisible(s: String) = s.map { c -> if (c < ' ' && c != '\n' && c != '\t') "\\u%04x".format(c.code) else c.toString() }.joinToString("")

    /** How the server's last connections ended, set once the engines are known. */
    private var connexions: () -> String = { "inconnues" }

    /** A TLS failure seen by the client only says « connection reset »: the server's own error is joined from the Journal. */
    private fun <T> avecJournal(appel: () -> T): T = try {
        appel()
    } catch (e: javax.net.ssl.SSLException) {
        // on ONE line: the CI summary only shows the first line of a failure
        val serveur = fr.lillite.partage.core.Journal.recent().filter { "Interface web" in it }.takeLast(4).joinToString(" || ") { entry ->
            entry.lines().filter { !it.trimStart().startsWith("at ") && !it.trimStart().startsWith("...") }.joinToString(" | ") { it.trim() }
        }
        throw AssertionError(lisible("HTTPS refusé, connexions vues par le serveur : ${connexions()} ; journal : ${serveur.ifEmpty { "rien" }}"), e)
    }

    private fun https(port: Int, cert: X509Certificate, path: String, body: String? = null, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
        val trust = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("web", cert)
        }
        val tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }
        val c = URI("https://127.0.0.1:$port$path").toURL().openConnection() as HttpsURLConnection
        c.sslSocketFactory = ctx.socketFactory
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        // the handshake happens at the first write (POST) or at the first read: both are inside the try
        val code = avecJournal {
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            c.responseCode
        }
        val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
        return code to text
    }

    @Test
    fun scellesHttpsKeystoreApiEtPage() {
        val avant = app.prefs.settings.value
        var engines: Engines? = null
        compose.runOnUiThread { engines = vm.engines }
        val e = engines!!
        connexions = { e.webUiConnections.joinToString(" / ").ifEmpty { "aucune" } }
        val clesAvant = e.webUiSecrets.state.value.keys.map { it.secret }.toSet()
        // a port free on this device now, never a fixed one that another app may hold
        val port = java.net.ServerSocket(0).use { it.localPort }
        try {
            // LE-8: an older settings file with the passwords in clear
            app.prefs.update { it.copy(bittorrent = true, webUi = true, webUiPassword = "motdepasse", webUiGuestPassword = "invite123", webUiPort = port, webUiHttps = true) }
            // the settings are applied as the screens do (vm.update): a direct prefs.update is only read by
            // engines that start after it, and an earlier test may have started them already
            horsDuFil { e.applyWebUi() }
            jusqua("moteurs démarrés et interface en marche", 90_000, { " (démarrés : ${e.started}, erreur : ${e.webUiError})" }) { e.webUiRunning }
            jusqua("mots de passe retirés des réglages", 10_000) { app.prefs.settings.value.webUiPassword.isEmpty() }
            assertEquals("", app.prefs.settings.value.webUiGuestPassword)
            // only the hash is kept (PBKDF2, like qBittorrent), never the password, even sealed
            assertEquals("", e.webUiSecrets.state.value.password)
            assertTrue(e.webUiSecrets.state.value.passwordHash()!!.matches("motdepasse"))
            // Android's own provider gives qBittorrent's value (reference computed outside the app), and refuses nothing
            val reference = fr.lillite.partage.bittorrent.web.PasswordHash.parse(
                "AAECAwQFBgcICQoLDA0ODw==:UC4grCR8uxnR4Gzyoule02IP9X8mRb7SaEfCylvs19kyzc76Vdb/0xQlSKu43sz2Dl4vz2SIZymUO3PvTxIfVQ==",
            )!!
            assertTrue(reference.matches("adminadmin"))
            assertFalse(reference.matches(""))
            val sealed = File(app.filesDir, "webui-secrets.bin").readBytes().decodeToString(throwOnInvalidSequence = false)
            assertFalse("mot de passe en clair sur le disque", sealed.contains("motdepasse"))

            // LE-3: the handshake is signed by the Keystore key; the certificate names partage.local
            val cert = servedCertificate(port)
            assertEquals(e.webUiFingerprint, SelfSignedCert.fingerprint(cert))
            assertTrue(cert.subjectAlternativeNames.orEmpty().any { it[1] == "partage.local" })
            // LE-14 over HTTPS: the password, then an API key (LE-5)
            val login = https(port, cert, "/api/v2/auth/login", "username=admin&password=motdepasse")
            assertEquals(login.second, 200, login.first)
            // LE-5: a key made while the server runs counts at once, without a restart
            val key = e.webUiSecrets.newKey(full = false, label = "test")
            jusqua("clé prise en compte", 10_000) {
                runCatching { https(port, cert, "/api/v2/app/webapiVersion", headers = mapOf("X-Api-Key" to key)).first == 200 }.getOrDefault(false)
            }
            val version = https(port, cert, "/api/v2/app/webapiVersion", headers = mapOf("X-Api-Key" to key))
            assertEquals(version.second, 200, version.first)
            assertEquals("2.16.2", version.second.trim())
            // a read-only key cannot change anything
            assertEquals(403, https(port, cert, "/api/v2/torrents/stop", "hashes=all", mapOf("X-Api-Key" to key)).first)

            // LE-12: announced on the local network
            val detailMdns = { " (cause : ${e.webUiMdns.problem ?: "aucune réponse d'Android"}, nom : ${e.webUiMdns.name.value}, réglage : ${app.prefs.settings.value.webUiMdns}, interfaces : ${interfaces()})\n${journalNsd()}" }
            if (multicast()) {
                jusqua("annonce mDNS", 30_000, detailMdns) { e.webUiMdns.name.value != null }
            } else {
                // No network that carries multicast (CI emulator in airplane mode): Android 17 keeps the
                // request waiting for a network; Android 9's mdnsd accepts it at once all the same. Either
                // is right; what must never happen is a refusal or no request at all.
                jusqua("annonce mDNS demandée (en attente d'un réseau ou acceptée)", 10_000, detailMdns) { e.webUiMdns.waiting || e.webUiMdns.name.value != null }
            }

            // LE-13: the page, light and dark
            compose.runOnUiThread { vm.openSettings("webui") }
            attendre("page Interface web", hasTestTag("webui"))
            attendre("état", hasTestTag("webui-etat"))
            attendre("empreinte", hasTestTag("webui-empreinte"))
            deuxThemes("interface-web")
            compose.onNode(hasTestTag("webui-cle-complete")).performScrollTo()
            deuxThemes("interface-web-cles")
            compose.onNode(hasTestTag("webui-cle-complete")).performClick()
            attendre("clé montrée une fois", hasTestTag("webui-cle-montree"))
            deuxThemes("interface-web-cle-montree")
        } finally {
            e.webUiSecrets.state.value.keys.filter { it.secret !in clesAvant }.forEach { e.webUiSecrets.removeKey(it.secret) }
            app.prefs.update { avant }
            horsDuFil { e.applyWebUi() }
        }
    }
}
