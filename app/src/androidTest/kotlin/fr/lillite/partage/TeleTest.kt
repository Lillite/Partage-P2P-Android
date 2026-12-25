package fr.lillite.partage

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.cast.CastChannel
import fr.lillite.partage.core.cast.CastDeviceAuth
import fr.lillite.partage.core.cast.CastMessage
import fr.lillite.partage.core.cast.CastNet
import fr.lillite.partage.core.media.DefaultPlayer
import fr.lillite.partage.core.security.SelfSignedCert
import fr.lillite.partage.player.OnlineSubtitles
import fr.lillite.partage.player.PlayItems
import fr.lillite.partage.player.PlayRequests
import fr.lillite.partage.player.PlaybackService
import fr.lillite.partage.player.PlayerActivity
import fr.lillite.partage.player.tv.TvDevice
import fr.lillite.partage.player.tv.TvFinder
import fr.lillite.partage.player.tv.TvPins
import fr.lillite.partage.player.tv.TvSession
import fr.lillite.partage.search.Http
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket

/**
 * LG-12 to LG-16, LG-19, LG-20 on the emulator: a fake Chromecast (CASTV2 in TLS, on the
 * emulator's own network address) receives the film playing, reads the stream opened for it
 * alone, the remote drives it and the phone takes over at the TV's position; the online
 * subtitles search against a fake OpenSubtitles waits while the VPN is cut. Captures light and
 * dark go with the CI reports.
 */
@RunWith(AndroidJUnit4::class)
class TeleTest {
    private val compose = createEmptyComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AutorisationsAccordees()).around(compose)

    private val instr get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instr.targetContext.applicationContext as PartageApp
    private lateinit var film: File
    private lateinit var avant: UserSettings
    private var coupureAvant: (() -> String?)? = null

    @Before
    fun prepare() {
        avant = app.prefs.settings.value
        // the app's own VPN cut-off, put back after (other tests of this process rely on it)
        coupureAvant = Http.KillSwitch.blocked
        // each run makes a new certificate for the fake TV: the one kept by the last run is dropped
        app.getSharedPreferences(TvPins.PREFS, 0).edit().clear().commit()
        TvFinder.anyNetworkForTests = true
        // airplane mode on the CI emulators: a fake TV on 127.0.0.2 stands for the local network
        CastNet.loopbackTvForTests = true
        app.prefs.update { it.copy(player = it.player.copy(defaultPlayer = DefaultPlayer.BUILT_IN, subtitleLanguages = listOf("fr"))) }
        val dir = File(app.filesDir, "telechargements/tele-essai").apply { mkdirs() }
        for (name in listOf("essai.mkv", "essai.fr.srt")) {
            instr.context.assets.open("lecteur/$name").use { i -> File(dir, name).outputStream().use { i.copyTo(it) } }
        }
        film = File(dir, "essai.mkv")
    }

    @After
    fun remettre() {
        // own thread: the test runner's, never the main one
        kotlinx.coroutines.runBlocking { TvSession.stop() }
        instr.runOnMainSync { PlaybackService.current?.stop() }
        Http.KillSwitch.blocked = coupureAvant
        TvFinder.anyNetworkForTests = false
        CastNet.loopbackTvForTests = false
        OnlineSubtitles.base = fr.lillite.partage.core.media.OpenSubtitles.BASE
        OnlineSubtitles.forget(app.engines.mediaKeys)
        app.prefs.update { avant }
    }

    private fun attendre(etape: String, attendu: SemanticsMatcher, ms: Long = 20_000) {
        runCatching { compose.waitUntil(ms) { compose.onAllNodes(attendu, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
            .onFailure { throw AssertionError("$etape : ${attendu.description} absent après ${ms / 1000} s ; à l'écran : ${textes()}", it) }
        compose.waitForIdle()
    }

    /** Opens the online search; a tap lost while the menu is drawn anew is made again. */
    private fun chercherEnLigne() {
        repeat(3) {
            if (compose.onAllNodes(hasTestTag("sous-titres-en-ligne"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) return
            val bouton = compose.onAllNodes(hasTestTag("sous-titres-chercher-en-ligne")).fetchSemanticsNodes().isNotEmpty()
            // the button is at the end of a scrolling list: brought on screen before the tap
            if (bouton) compose.onNode(hasTestTag("sous-titres-chercher-en-ligne")).performScrollTo().performClick()
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("sous-titres-en-ligne"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
        }
    }

    /** The texts on screen, for a failure that says what was shown instead. */
    private fun textes(): String = runCatching {
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList() } }.joinToString(" | ") { it.text.take(80) }
    }.getOrElse { "illisibles (${it.message})" }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun <T> main(read: () -> T): T {
        var v: T? = null
        instr.runOnMainSync { v = read() }
        @Suppress("UNCHECKED_CAST")
        return v as T
    }

    private fun ouvrir(): ActivityScenario<PlayerActivity> {
        val items = PlayItems.ofFile(film, nearby = true)
        val intent = Intent(app, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_TICKET, PlayRequests.put(PlayRequests.Request(items, 0)))
        val s = ActivityScenario.launch<PlayerActivity>(intent)
        runCatching { compose.waitUntil(30_000) { main { PlaybackService.current?.playbackState == Player.STATE_READY } } }
            .onFailure { throw AssertionError("lecteur pas prêt après 30 s", it) }
        instr.runOnMainSync { PlaybackService.current!!.pause() }
        attendre("commandes du lecteur", hasTestTag("lecteur-tele"))
        return s
    }

    /** The emulator's own address on its network (never 127.0.0.1, never a VPN); 127.0.0.2 in airplane mode. */
    private fun adresse(): InetAddress {
        val ifaces = TvFinder.interfaces(app).filter { !it.vpn && it.address is Inet4Address }
        return (ifaces.firstOrNull { !it.address.isLoopbackAddress } ?: ifaces.firstOrNull { CastNet.isTv(it.address) })?.address
            ?: throw AssertionError("aucune adresse réseau sur l'émulateur : ${TvFinder.interfaces(app)} ; réseaux : ${reseaux()}")
    }

    @Suppress("DEPRECATION") // allNetworks: the list the app reads on Android 9 to 11
    private fun reseaux(): String {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java) ?: return "pas de ConnectivityManager"
        return cm.allNetworks.joinToString { n -> "${cm.getNetworkCapabilities(n)} / ${cm.getLinkProperties(n)?.linkAddresses}" }.ifEmpty { "aucun" }
    }

    @Test
    fun chromecastRecoitLeFilmSeulLuiLitLeFluxEtLeTelephoneReprend() {
        val ici = adresse()
        FauxChromecast(ici).use { tv ->
            ouvrir().use {
                compose.onNode(hasTestTag("lecteur-tele")).performClick()
                attendre("liste des télés", hasTestTag("tele-liste"))
                capturer("tele-liste-clair")
                compose.onNode(hasText(app.getString(R.string.lecteur_fermer))).performClick()
                val item = PlayItems.ofFile(film, nearby = true).first()
                TvSession.start(app, TvDevice("essai", "Télé d'essai", TvDevice.Kind.CHROMECAST, ici, tv.port), item, 5_000, item.subtitles.first())
                attendre("télécommande", hasTestTag("tele-telecommande"))
                compose.waitUntil(15_000) { tv.load() != null }
                val load = tv.load()!!
                val media = load["media"]!!.jsonObject
                val url = media["contentId"]!!.jsonPrimitive.content
                // LG-14: on the emulator's own network address, behind a token, never 127.0.0.1
                assertTrue(url, url.startsWith("http://${ici.hostAddress}:"))
                assertEquals(5.0, load["currentTime"]!!.jsonPrimitive.content.toDouble(), 0.01)
                val vtt = media["tracks"]!!.jsonArray.single().jsonObject["trackContentId"]!!.jsonPrimitive.content
                assertTrue("sous-titres en WebVTT", tv.lire(vtt).decodeToString().startsWith("WEBVTT"))
                assertEquals("début du film servi à la télé", 206, tv.code(url, "bytes=0-1023"))
                // another address of the phone (here loopback) is cut before any byte
                Socket().use { s ->
                    // 127.0.0.1 in IPv4 (getLoopbackAddress() may be ::1, which cannot reach an IPv4 address)
                    s.bind(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0))
                    s.connect(InetSocketAddress(ici, java.net.URI(url).port), 3_000)
                    s.getOutputStream().write("GET ${java.net.URI(url).path} HTTP/1.1\r\n\r\n".toByteArray())
                    // closed or reset: either way, not a byte of the film
                    assertEquals(-1, runCatching { s.getInputStream().read() }.getOrDefault(-1))
                }
                capturer("tele-telecommande")
                compose.onNode(hasTestTag("tele-lecture")).performClick()
                compose.waitUntil(5_000) { tv.types().contains("PAUSE") }
                // by its click action, wherever the button is on this screen size (a touch off screen is lost)
                compose.onNode(hasTestTag("tele-reprendre-telephone")).performSemanticsAction(SemanticsActions.OnClick)
                runCatching { compose.waitUntil(10_000) { main { TvSession.state.value == null } } }
                    .onFailure { throw AssertionError("la télé ne rend pas la main : ${main { TvSession.state.value }} ; à l'écran : ${textes()}", it) }
                attendre("lecteur du téléphone de retour", hasTestTag("lecteur-tele"))
                val pos = main { PlaybackService.current!!.currentPosition }
                assertTrue("position de la télé reprise sur le téléphone : $pos", pos in 3_500L..8_000L)
                // the stream is closed with the session
                assertTrue(runCatching { tv.code(url, null) }.isFailure)
            }
        }
    }

    @Test
    fun sousTitresEnLigneAttendentLeVpnPuisSAffichent() {
        MockWebServer().use { api ->
            api.start()
            repeat(3) {
                api.enqueue(
                    MockResponse.Builder().body(
                        """{"data":[{"attributes":{"language":"fr","release":"Essai.FR","download_count":12,"moviehash_match":true,"files":[{"file_id":7,"file_name":"essai.fr.srt"}]}}]}""",
                    ).build(),
                )
            }
            OnlineSubtitles.base = api.url("/").toString().trimEnd('/')
            app.engines.mediaKeys.set(OnlineSubtitles.KEY, "cle-essai")
            Http.KillSwitch.blocked = { "VPN coupé (essai)" }
            ouvrir().use {
                compose.onNode(hasTestTag("lecteur-sous-titres")).performClick()
                attendre("bouton de recherche en ligne", hasTestTag("sous-titres-chercher-en-ligne"))
                chercherEnLigne()
                attendre("attente du VPN", hasTestTag("sous-titres-vpn"))
                assertEquals("rien n'est parti pendant la coupure", 0, api.requestCount)
                Http.KillSwitch.blocked = null
                attendre("résultat après le retour du VPN", hasTestTag("sous-titres-resultat-0"), 15_000)
                val r = api.takeRequest()
                assertEquals("cle-essai", r.headers["Api-Key"])
                assertTrue(r.target, r.target.contains("moviehash=") && r.target.contains("languages=fr"))
                capturer("sous-titres-en-ligne-clair")
            }
            app.prefs.update { it.copy(theme = "dark") }
            ouvrir().use {
                compose.onNode(hasTestTag("lecteur-sous-titres")).performClick()
                attendre("bouton de recherche en ligne", hasTestTag("sous-titres-chercher-en-ligne"))
                chercherEnLigne()
                attendre("résultat", hasTestTag("sous-titres-resultat-0"), 15_000)
                capturer("sous-titres-en-ligne-sombre")
            }
        }
    }

    @Test
    fun listeDesTelesEnSombre() {
        app.prefs.update { it.copy(theme = "dark") }
        ouvrir().use {
            compose.onNode(hasTestTag("lecteur-tele")).performClick()
            attendre("liste des télés", hasTestTag("tele-liste"))
            capturer("tele-liste-sombre")
        }
    }

    /** A Chromecast as the test sees it: CASTV2 in TLS, the default media receiver, MEDIA_STATUS answers. */
    private class FauxChromecast(private val ici: InetAddress) : AutoCloseable {
        private val server: SSLServerSocket
        private val got = CopyOnWriteArrayList<JsonObject>()

        @Volatile private var out: java.io.OutputStream? = null

        @Volatile private var state = "IDLE"

        @Volatile private var position = 0.0

        val port: Int get() = server.localPort

        init {
            val kp = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
            val now = System.currentTimeMillis()
            val cert = SelfSignedCert.build(kp.public, SelfSignedCert.Alg.ECDSA_SHA256, "tele", emptyList(), emptyList(), now - 86_400_000, now + 86_400_000, SelfSignedCert.randomSerial()) { tbs ->
                Signature.getInstance("SHA256withECDSA").run {
                    initSign(kp.private)
                    update(tbs)
                    sign()
                }
            }
            val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setKeyEntry("tv", kp.private, PASS, arrayOf(cert))
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, PASS) }
            val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
            server = ctx.serverSocketFactory.createServerSocket(0, 5, ici) as SSLServerSocket
            Thread({
                runCatching {
                    server.accept().use { s ->
                        out = s.getOutputStream()
                        val input = DataInputStream(s.getInputStream())
                        while (true) {
                            val frame = CastMessage.frame(input)
                            val (ns, _) = CastMessage.binary(frame)
                            // #287: the device authentication challenge; this TV does not take part (AuthError),
                            // as a receiver outside Google's PKI, so the kept fingerprint decides
                            if (ns == CastDeviceAuth.NAMESPACE) {
                                synchronized(this) { CastMessage.writeBinary(out!!, CastChannel.RECEIVER, CastChannel.SENDER, ns, byteArrayOf(0x1A, 0x02, 0x08, 0x00)) }
                            } else {
                                answer(CastMessage.decode(frame))
                            }
                        }
                    }
                }
            }, "faux-chromecast").apply { isDaemon = true }.start()
        }

        fun load(): JsonObject? = got.firstOrNull { it["type"]?.jsonPrimitive?.content == "LOAD" }

        fun types(): List<String> = got.mapNotNull { it["type"]?.jsonPrimitive?.content }

        fun lire(url: String): ByteArray = get(url, null).second

        fun code(url: String, range: String?): Int = get(url, range).first

        /**
         * A GET sent FROM the TV's address, as a real TV would: in airplane mode the TV is 127.0.0.2,
         * and a plain connection to it would leave from 127.0.0.1, an address the stream refuses.
         */
        private fun get(url: String, range: String?): Pair<Int, ByteArray> {
            val uri = java.net.URI(url)
            return Socket().use { s ->
                s.bind(InetSocketAddress(ici, 0))
                s.connect(InetSocketAddress(uri.host, uri.port), 3_000)
                s.soTimeout = 5_000
                val path = uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: "")
                val lines = listOfNotNull("GET $path HTTP/1.1", "Host: ${uri.host}:${uri.port}", "Connection: close", range?.let { "Range: $it" })
                val req = lines.joinToString(CRLF, postfix = CRLF + CRLF)
                s.getOutputStream().write(req.toByteArray())
                val raw = s.getInputStream().readBytes()
                val end = raw.indices.firstOrNull { raw.size >= it + 4 && raw[it] == '\r'.code.toByte() && raw[it + 1] == '\n'.code.toByte() && raw[it + 2] == '\r'.code.toByte() && raw[it + 3] == '\n'.code.toByte() }
                    ?: throw java.io.IOException("réponse sans en-têtes (${raw.size} octets)")
                val head = raw.copyOfRange(0, end).decodeToString()
                val body = raw.copyOfRange(end + 4, raw.size)
                val status = head.lineSequence().first().split(' ')[1].toInt()
                status to if (head.contains("transfer-encoding: chunked", ignoreCase = true)) dechunk(body) else body
            }
        }

        private fun dechunk(b: ByteArray): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < b.size) {
                val eol = (i until b.size - 1).first { b[it] == '\r'.code.toByte() && b[it + 1] == '\n'.code.toByte() }
                val size = b.copyOfRange(i, eol).decodeToString().substringBefore(';').trim().toInt(16)
                if (size == 0) break
                out.write(b, eol + 2, size)
                i = eol + 2 + size + 2
            }
            return out.toByteArray()
        }

        private fun answer(m: CastMessage) {
            val o = Json.parseToJsonElement(m.payload) as JsonObject
            got += o
            val type = o["type"]?.jsonPrimitive?.content
            val id = o["requestId"]?.jsonPrimitive?.content
            if (m.namespace == CastChannel.RECEIVER_NS && type == "LAUNCH") {
                send(m.source, m.namespace, """{"type":"RECEIVER_STATUS","requestId":$id,"status":{"applications":[{"appId":"CC1AD845","sessionId":"app-1","transportId":"web-1"}],"volume":{"level":0.4,"muted":false}}}""")
            } else if (m.namespace == CastChannel.RECEIVER_NS && id != null) {
                send(m.source, m.namespace, """{"type":"RECEIVER_STATUS","requestId":$id,"status":{"volume":{"level":0.4,"muted":false}}}""")
            } else if (m.namespace == CastChannel.MEDIA) {
                when (type) {
                    "LOAD" -> {
                        state = "PLAYING"
                        position = o["currentTime"]?.jsonPrimitive?.content?.toDouble() ?: 0.0
                    }

                    "PAUSE" -> state = "PAUSED"

                    "PLAY" -> state = "PLAYING"

                    "SEEK" -> position = o["currentTime"]!!.jsonPrimitive.content.toDouble()
                }
                send(m.source, m.namespace, """{"type":"MEDIA_STATUS","requestId":${id ?: 0},"status":[{"mediaSessionId":3,"playerState":"$state","currentTime":$position,"media":{"duration":10.0}}]}""", from = m.destination)
            }
        }

        private fun send(to: String, ns: String, payload: String, from: String = CastChannel.RECEIVER) {
            val o = out ?: return
            synchronized(this) { CastMessage.write(o, CastMessage(from, to, ns, payload)) }
        }

        override fun close() = server.close()

        private companion object {
            val PASS = "essai".toCharArray()
            const val CRLF = "\r\n"
        }
    }
}
