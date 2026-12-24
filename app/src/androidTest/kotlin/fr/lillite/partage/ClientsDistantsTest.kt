package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.security.SelfSignedCert
import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxKind
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread

/**
 * Lot 4c on the phone: the page « Clients distants » (LE-37) shows a qBittorrent's state and its
 * torrents, read again every 2 s while on screen (LE-38), light and dark; over HTTPS with a
 * self-signed certificate it asks once to trust it, shows its fingerprint, then works (LE-44).
 * The client is a fake qBittorrent answering as the Web API does (the real one runs in interop.yml).
 */
@RunWith(AndroidJUnit4::class)
class ClientsDistantsTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AutorisationsAccordees()).around(AssistantDejaVu()).around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val store get() = SeedboxStore.shared(app)
    private val servers = mutableListOf<MockWebServer>()
    private val lists = AtomicInteger()

    @After fun down() {
        listOf("test-qbt", "test-qbt-tls").forEach(store::remove)
        servers.forEach { runCatching { it.close() } }
        fronts.forEach { runCatching { it.close() } }
    }

    private fun fake(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.url.encodedPath.removePrefix("/api/v2/")
            if (path == "auth/login") return MockResponse.Builder().body("Ok.").addHeader("Set-Cookie", "SID=essai; path=/").build()
            if (path == "torrents/info") lists.incrementAndGet()
            return MockResponse.Builder().body(ANSWERS[path].orEmpty()).build()
        }
    }

    private fun serveur(): MockWebServer = MockWebServer().apply {
        dispatcher = fake()
        start(InetAddress.getByName("127.0.0.1"), 0)
    }.also { servers += it }

    private val fronts = mutableListOf<java.net.ServerSocket>()

    /**
     * TLS in front of [backend], by the platform's own server socket. MockWebServer's TLS reads
     * the names asked by the client, which Android 9's TLS gives as null without SNI (an address).
     */
    private fun tlsFront(ctx: SSLContext, backend: Int): Int {
        val ss = ctx.serverSocketFactory.createServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        fronts += ss
        thread(isDaemon = true) {
            while (!ss.isClosed) {
                val c = runCatching { ss.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        (c as javax.net.ssl.SSLSocket).startHandshake()
                        val b = java.net.Socket("127.0.0.1", backend)
                        thread(isDaemon = true) { pipe(c.getInputStream(), b.getOutputStream(), b) }
                        pipe(b.getInputStream(), c.getOutputStream(), c)
                    }.onFailure { runCatching { c.close() } }
                }
            }
        }
        return ss.localPort
    }

    private fun pipe(from: java.io.InputStream, to: java.io.OutputStream, close: java.net.Socket) {
        runCatching { from.copyTo(to) }
        runCatching { close.close() }
    }

    /** [attendu] on screen within [ms]; the page is one list, scrolled to it when it is further down. */
    private fun attendre(etape: String, attendu: SemanticsMatcher, ms: Long = 20_000) {
        val end = System.currentTimeMillis() + ms
        while (compose.onAllNodes(attendu, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
            if (System.currentTimeMillis() > end) throw AssertionError("$etape : ${attendu.description} absent après ${ms / 1000} s")
            if (compose.onAllNodes(PAGE).fetchSemanticsNodes().isNotEmpty()) runCatching { compose.onNode(PAGE).performScrollToNode(attendu) }
            Thread.sleep(POLL_MS)
            compose.waitForIdle()
        }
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
        app.prefs.update { it.copy(theme = "system") }
    }

    @Test fun le37Le38EtatEtListeRafraichie() {
        val s = serveur()
        store.save(SeedboxConfig("test-qbt", "NAS du salon", SeedboxKind.QBITTORRENT, "http://127.0.0.1:${s.port}", "admin", "motdepasse"))
        compose.runOnUiThread { vm.openSettings("remotes") }
        attendre("état du client", hasTestTag("distant-etat"))
        attendre("torrent du client", hasTestTag("distant-aa"))
        attendre("nom du torrent", hasText("Film de vacances"))
        // LE-38: read again while the page is shown (every 2 s)
        val before = lists.get()
        compose.waitUntil(10_000) { lists.get() >= before + 2 }
        deuxThemes("clients-distants")
        // the row may be cut by the bottom of a small screen (Android 17 emulator): brought into view
        // first, then tapped again if the tap fell while the list was being drawn again (every 2 s)
        // the open menu by its tag, then its first item in the language the screen really shows
        val menu = hasTestTag("distant-menu")
        repeat(3) {
            if (compose.onAllNodes(menu, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) return@repeat
            // the row is there again (the page is drawn anew after the theme change and at each refresh);
            // a screen rebuilt by the theme change is brought back to the page
            val row = hasTestTag("distant-aa")
            if (compose.onAllNodes(row).fetchSemanticsNodes().isEmpty()) compose.runOnUiThread { vm.openSettings("remotes") }
            runCatching { compose.waitUntil(10_000) { compose.onAllNodes(row).fetchSemanticsNodes().size == 1 } }
            // brought into view at each try, since the list is drawn again
            runCatching { compose.onNode(PAGE).performScrollToNode(row) }
            // its click action, not a touch: a touch outside the visible window cannot be injected; a row
            // replaced between the lookup and the action is tried again (the menu check below says if it worked)
            runCatching { compose.onNode(row).performSemanticsAction(SemanticsActions.OnClick) }
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(menu, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
            // a real touch as well, once the row is in view (the action alone is not always enough)
            if (compose.onAllNodes(menu, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
                runCatching { compose.onNode(row).performTouchInput { click() } }
                runCatching { compose.waitUntil(5_000) { compose.onAllNodes(menu, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
            }
        }
        if (compose.onAllNodes(menu, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
            // what the screen holds, so a failure says why the menu did not open
            val rows = compose.onAllNodes(hasTestTag("distant-aa")).fetchSemanticsNodes()
            val list = compose.onAllNodes(hasTestTag("distant-liste")).fetchSemanticsNodes()
            val roots = compose.onAllNodes(isRoot()).fetchSemanticsNodes().size
            throw AssertionError(
                "menu du torrent absent : lignes ${rows.size} ${rows.map { it.boundsInRoot }}, " +
                    "liste ${list.map { it.boundsInRoot }}, fenêtres $roots, relevés ${lists.get()}",
            )
        }
        attendre("menu du torrent", menu)
        attendre("arrêter dans le menu", hasText(compose.activity.getString(R.string.distants_arreter)))
        capturer("clients-distants-menu")
    }

    @Test fun le44CertificatInconnuPuisAccepte() {
        val (ctx, fingerprint) = selfSigned()
        val port = tlsFront(ctx, serveur().port)
        store.save(SeedboxConfig("test-qbt-tls", "Ordinateur", SeedboxKind.QBITTORRENT, "https://127.0.0.1:$port", "admin", "motdepasse"))
        compose.runOnUiThread { vm.openSettings("remotes") }
        attendre("question du certificat", hasTestTag("distant-certificat"))
        attendre("empreinte montrée", hasText(fingerprint, substring = true))
        deuxThemes("clients-distants-certificat")
        compose.onNode(hasText(compose.activity.getString(R.string.distants_cert_confiance))).performClick()
        attendre("état après confiance", hasTestTag("distant-etat"))
        assertTrue(store.list.value.first { it.id == "test-qbt-tls" }.certPin == fingerprint)
    }

    /** A self-signed certificate for 127.0.0.1, its key made by the JDK provider. */
    private fun selfSigned(): Pair<SSLContext, String> {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val cert = SelfSignedCert.build(
            kp.public, SelfSignedCert.Alg.ECDSA_SHA256, "nas.example", listOf("nas.example"), emptyList(), now - DAY, now + DAY, SelfSignedCert.randomSerial(),
        ) { data -> signer(kp.private, data) }
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("k", kp.private, CharArray(0), arrayOf(cert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, CharArray(0)) }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) } to SelfSignedCert.fingerprint(cert)
    }

    private fun signer(key: java.security.PrivateKey, data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(key)
        update(data)
        sign()
    }

    private companion object {
        const val DAY = 86_400_000L

        /** The page: one list, header included (LE-37). */
        val PAGE = hasTestTag("distant-liste")
        const val POLL_MS = 250L
        val ANSWERS = mapOf(
            "app/webapiVersion" to "2.11.4",
            "app/version" to "v5.1.2",
            "transfer/info" to """{"dl_info_speed":2400000,"up_info_speed":350000,"dl_rate_limit":0,"up_rate_limit":1048576}""",
            "transfer/speedLimitsMode" to "0",
            "sync/maindata" to """{"server_state":{"free_space_on_disk":812000000000}}""",
            "torrents/info" to """[{"hash":"aa","name":"Film de vacances","size":4200000000,"progress":0.62,"dlspeed":2400000,"upspeed":120000,"state":"downloading","eta":540,"num_leechs":4,"num_seeds":31,"ratio":0.12,"added_on":1766400000,"category":"films"},
                {"hash":"bb","name":"Distribution Linux 64 bits","size":2900000000,"progress":1,"dlspeed":0,"upspeed":230000,"state":"uploading","eta":8640000,"num_leechs":12,"num_seeds":80,"ratio":3.4,"added_on":1766300000},
                {"hash":"cc","name":"Concert enregistré","size":800000000,"progress":0.05,"dlspeed":0,"upspeed":0,"state":"stoppedDL","eta":8640000,"added_on":1766200000}]""",
        )
    }
}
