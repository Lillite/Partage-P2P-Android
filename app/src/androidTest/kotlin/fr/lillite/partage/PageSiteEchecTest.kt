package fr.lillite.partage

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.ConnectivityManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.webkit.WebView
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.core.view.children
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import androidx.webkit.WebViewFeature
import fr.lillite.partage.search.FallbackDns
import fr.lillite.partage.search.PageTunnel
import fr.lillite.partage.ui.SitePage
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Dns
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.security.auth.x500.X500Principal
import kotlin.concurrent.thread

/** DG-72 à DG-75 : la page d'un site qui ne s'ouvre pas, son autre chemin, et ce que l'appli en dit. */
@RunWith(AndroidJUnit4::class)
class PageSiteEchecTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AutorisationsAccordees()).around(AssistantDejaVu()).around(compose)

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val app get() = instrumentation.targetContext.applicationContext as PartageApp
    private val ici = InetAddress.getByName(HOTE)
    private val fermer = ArrayList<() -> Unit>()
    private val relais = Collections.synchronizedList(ArrayList<PageTunnel>())
    private val dnsAvant = SitePage.dns
    private val relaisAvant = SitePage.newTunnel
    private val portAvant = SitePage.sitePort

    @After
    fun remettre() {
        SitePage.dns = dnsAvant
        SitePage.newTunnel = relaisAvant
        SitePage.sitePort = portAvant
        fermer.forEach { runCatching(it) }
    }

    private fun attendre(quoi: String, ok: () -> Boolean) {
        runCatching {
            compose.waitUntil(45_000) {
                Thread.sleep(200)
                ok()
            }
        }.onFailure { throw AssertionError("$quoi : pas vu en 45 s ; relais ${relais.size}", it) }
    }

    private fun visible(texte: String) = compose.onAllNodes(hasText(texte, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun visible(texte: Int, vararg args: Any) = visible(app.getString(texte, *args))

    private fun toucher(texte: Int) = compose.onAllNodes(hasText(app.getString(texte))).onFirst().performClick()

    private fun ouvrir(adresse: String) = compose.runOnUiThread { vm.openVerification(adresse) }

    private fun ecran(): Bitmap {
        compose.waitForIdle()
        val fin = System.currentTimeMillis() + 1_500
        compose.waitUntil(5_000) { System.currentTimeMillis() > fin }
        return instrumentation.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
    }

    private fun capturer(nom: String) =
        TestStorage().openOutputFile("captures/$nom.png").use { ecran().compress(Bitmap.CompressFormat.PNG, 100, it) }

    private fun commande(texte: String) =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(texte)).use { it.readBytes() }

    private fun site(port: Int = 0, demandes: MutableList<String> = ArrayList(), page: String = PAGE) = MockWebServer().also { s ->
        s.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.url.encodedPath != "/favicon.ico") demandes += request.url.toString()
                return MockResponse.Builder().setHeader("Content-Type", "text/html").body(page).build()
            }
        }
        s.start(ici, port)
        fermer += s::close
    }

    /** The phone's network says « this phone » for the site; encrypted DNS knows its address. */
    private fun reseauQuiBloque() {
        val chiffre = MockWebServer()
        chiffre.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse.Builder().body(
                if (request.url.queryParameter("type") == "A") """{"Status":0,"Answer":[{"name":"x","type":1,"TTL":120,"data":"203.0.113.7"}]}""" else """{"Status":0}""",
            ).build()
        }
        chiffre.start(ici, 0)
        fermer += chiffre::close
        SitePage.dns = FallbackDns(listOf("http://$HOTE:${chiffre.port}/dns-query"), Dns { listOf(ici) })
    }

    /** An encrypted server whose certificate nobody vouches for. */
    private fun faussePage(liens: AtomicInteger): SSLServerSocket {
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(
                KeyGenParameterSpec.Builder(CLE, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setCertificateSubject(X500Principal("CN=$SITE")).build(),
            )
            generateKeyPair()
        }
        val cles = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        fermer += { cles.deleteEntry(CLE) }
        val gestion = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(cles, null) }
        val contexte = SSLContext.getInstance("TLS").apply { init(gestion.keyManagers, null, null) }
        val serveur = contexte.serverSocketFactory.createServerSocket(0, 10, ici) as SSLServerSocket
        thread(isDaemon = true) {
            while (!serveur.isClosed) {
                val lien = runCatching { serveur.accept() as SSLSocket }.getOrNull() ?: continue
                liens.incrementAndGet()
                thread(isDaemon = true) {
                    runCatching { lien.use { it.inputStream.read() } } // the handshake comes with it
                }
            }
        }
        fermer += serveur::close
        return serveur
    }

    /** DG-72 : la page passe par l'adresse du DNS chiffré ; un mauvais certificat y est toujours refusé. */
    @Test
    fun siteBloqueAtteintParLAutreCheminEtCertificatControle() {
        val liens = AtomicInteger()
        val serveur = faussePage(liens)
        reseauQuiBloque()
        SitePage.sitePort = serveur.localPort
        SitePage.newTunnel = { sites -> PageTunnel(sites, Dns { listOf(ici) }, serveur.localPort) { true }.also { relais += it } }
        ouvrir("https://$SITE:${serveur.localPort}/")
        if (!saitPasserParUnRelais()) {
            attendre("blocage dit") { visible(R.string.page_site_bloque) }
            return
        }
        attendre("certificat refusé") { visible(R.string.page_site_certificat) }
        assertTrue("le blocage n'est plus dit", visible(R.string.page_site_bloque))
        assertTrue("le site n'a pas été atteint par le relais", liens.get() > 0)
        assertEquals(1, relais.size)
        assertEquals(setOf(SITE), relais.single().sites)
        // given back once it was no help, and nothing left open
        attendre("relais retiré") { runCatching { Socket(HOTE, relais.single().port).close() }.isFailure }
    }

    /** DG-72 : une page fermée pendant que son relais se crée n'en laisse aucun ouvert. */
    @Test
    fun pageFermeePendantLaCreationDuRelais() {
        assumeTrue("moteur web sans relais", saitPasserParUnRelais())
        reseauQuiBloque()
        val commence = CountDownLatch(1)
        val suite = CountDownLatch(1)
        fermer += suite::countDown
        SitePage.newTunnel = { sites ->
            commence.countDown()
            suite.await()
            PageTunnel(sites).also { relais += it }
        }
        ouvrir("https://$SITE/")
        attendre("relais demandé") { commence.count == 0L }
        compose.runOnUiThread { vm.closeVerification() }
        compose.waitForIdle()
        suite.countDown()
        attendre("relais créé") { relais.size == 1 }
        attendre("relais fermé") { runCatching { Socket(HOTE, relais.single().port).close() }.isFailure }
    }

    /** DG-73 : la page d'erreur du moteur, qui montre l'adresse d'une redirection, reste cachée pendant un nouvel essai. */
    @Test
    fun pageDErreurCacheePendantUnNouvelEssai() {
        assumeTrue("fenêtres lisibles depuis Android 10", Build.VERSION.SDK_INT >= 29)
        val ferme = MockWebServer().let { s ->
            s.start(ici, 0)
            s.port.also { s.close() }
        }
        val depart = MockWebServer()
        depart.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse.Builder().code(302).setHeader("Location", "http://$HOTE:$ferme/rss?passkey=abcdef0123456789abcdef").build()
        }
        depart.start(ici, 0)
        fermer += depart::close
        ouvrir("http://$HOTE:${depart.port}/")
        attendre("échec dit") { visible(R.string.page_site_refusee) }
        assertEquals(listOf(View.INVISIBLE), pagesWeb().map { it.visibility })
        // a site that takes the request and says nothing: the new try lasts
        val demandes = Collections.synchronizedList(ArrayList<String>())
        val muet = ServerSocket(ferme, 10, ici)
        fermer += muet::close
        thread(isDaemon = true) {
            while (!muet.isClosed) {
                val lien = runCatching { muet.accept() }.getOrNull() ?: continue
                thread(isDaemon = true) { runCatching { lien.getInputStream().bufferedReader().let { l -> demandes += l.readLine() } } }
            }
        }
        toucher(R.string.page_site_reessayer)
        attendre("nouvel essai en cours") { demandes.isNotEmpty() && !visible(R.string.page_site_refusee) }
        assertEquals("GET / HTTP/1.1", demandes.first())
        assertEquals("page d'erreur visible", listOf(View.INVISIBLE), pagesWeb().map { it.visibility })
    }

    /** DG-74 : après un échec, la bonne page se montre dès qu'elle est dessinée, même si une de ses images ne répond jamais. */
    @Test
    fun bonnePageMontreeSansAttendreSesImages() {
        val port = MockWebServer().let { s ->
            s.start(ici, 0)
            s.port.also { s.close() }
        }
        ouvrir("http://$HOTE:$port/")
        attendre("échec dit") { visible(R.string.page_site_refusee) }
        val muet = ServerSocket(0, 10, ici) // takes the picture's request, never answers
        fermer += muet::close
        val demandes = Collections.synchronizedList(ArrayList<String>())
        site(port, demandes, PAGE.replace("</body>", "<img src='http://$HOTE:${muet.localPort}/image.png'></body>"))
        toucher(R.string.page_site_reessayer)
        attendre("page demandée") { demandes.isNotEmpty() }
        verifierLeHautDeLaPage()
    }

    /** Touches the page's link, which fills the screen's height and whose [couleur] is checked first. */
    private fun toucherLaPage(couleur: Int) {
        app.prefs.update { it.copy(theme = "light") }
        lateinit var e: Bitmap
        attendre("lien sur toute la hauteur de la page") {
            e = ecran()
            val vu = e.getPixel(20, (e.height * 0.7f).toInt())
            listOf(Color.red(vu) - Color.red(couleur), Color.green(vu) - Color.green(couleur), Color.blue(vu) - Color.blue(couleur)).all { Math.abs(it) < 40 }
        }
        val debut = SystemClock.uptimeMillis()
        for ((action, apres) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 60L)) {
            val doigt = MotionEvent.obtain(debut, debut + apres, action, e.width / 2f, e.height * 0.7f, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            instrumentation.uiAutomation.injectInputEvent(doigt, true)
            doigt.recycle()
        }
    }

    /** DG-79 : un fichier .torrent touché est lu avec les cookies de la page, puis proposé dans l'ajout de l'appli. */
    @Test
    fun torrentToucheDansLaPage() {
        val temoins = Collections.synchronizedList(ArrayList<String?>())
        val demandes = AtomicInteger()
        val s = MockWebServer()
        s.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = if (request.url.encodedPath.endsWith(".torrent")) {
                temoins += request.headers["Cookie"]
                MockResponse.Builder().setHeader("Content-Type", "application/x-bittorrent")
                    .body("d4:infod6:lengthi1e4:name11:Essai.datee12:piece lengthi16384e6:pieces20:aaaaaaaaaaaaaaaaaaaaee").build()
            } else {
                if (request.url.encodedPath == "/essaye") demandes.incrementAndGet()
                MockResponse.Builder().setHeader("Content-Type", "text/html").setHeader("Set-Cookie", "essai=page; Path=/").body(PAGE_TORRENT).build()
            }
        }
        s.start(ici, 0)
        fermer += s::close
        fermer += { vm.cancelAdd() }
        ouvrir("http://$HOTE:${s.port}/")
        // the page tells when it has tried by itself: its file goes nowhere
        attendre("fichier lancé par la page") { demandes.get() > 0 }
        compose.waitForIdle()
        assertEquals(null, vm.addRequest.value)
        toucherLaPage(Color.rgb(0, 0, 170))
        attendre("ajout ouvert") { vm.addRequest.value?.preview != null }
        assertEquals("Essai.datee", vm.addRequest.value?.label)
        assertEquals(HOTE, vm.addRequest.value?.originDetail)
        assertTrue("cookie de la page absent : $temoins", temoins.last().orEmpty().contains("essai=page"))
    }

    /** DG-79 : une page n'obtient qu'une lecture de fichier à la fois. */
    @Test
    fun unSeulFichierDePageALaFois() {
        val demandes = AtomicInteger()
        val s = MockWebServer()
        s.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                demandes.incrementAndGet()
                return MockResponse.Builder().code(404).headersDelay(2, TimeUnit.SECONDS).build()
            }
        }
        s.start(ici, 0)
        fermer += s::close
        compose.runOnUiThread { repeat(3) { vm.openPageTorrent("http://$HOTE:${s.port}/$it.torrent", null, "Essai", HOTE) } }
        attendre("fichier demandé") { demandes.get() > 0 }
        // the answer comes after two seconds: any other request would have left long before
        val fin = SystemClock.uptimeMillis() + 3_000
        attendre("réponse lue") { SystemClock.uptimeMillis() > fin }
        assertEquals(1, demandes.get())
    }

    /** DG-79 : « Ajouter » ne prend pas un toucher destiné à la page qui vient d'ouvrir l'ajout. */
    @Test
    fun ajoutVenuDUnePagePasConfirmeAussitot() {
        fermer += { vm.cancelAdd() }
        val ajouter = hasText(app.getString(R.string.bt_addtorrentscreen_ajouter)) and hasClickAction()
        // once for nothing, so that the app is ready and the sheet known to open
        compose.runOnUiThread { vm.openPageMagnet("${MAGNET}avant", HOTE) }
        attendre("ajout ouvert") { compose.onAllNodes(ajouter).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnUiThread { vm.cancelAdd() }
        attendre("ajout fermé") { compose.onAllNodes(ajouter).fetchSemanticsNodes().isEmpty() }
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { vm.openPageMagnet("${MAGNET}page", HOTE) }
        // the window comes in real time, the delay runs on the test's clock: 30 frames at most, under half a second
        for (image in 1..30) {
            compose.mainClock.advanceTimeByFrame()
            if (compose.onAllNodes(ajouter).fetchSemanticsNodes().isNotEmpty()) break
            Thread.sleep(50)
        }
        compose.onNode(ajouter).assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNode(ajouter).assertIsEnabled()
        compose.mainClock.autoAdvance = true
    }

    /** DG-77 : un magnet touché ouvre l'ajout de l'appli ; celui que la page lance seule est ignoré. */
    @Test
    fun magnetToucheDansLaPage() {
        val demandes = Collections.synchronizedList(ArrayList<String>())
        val s = site(demandes = demandes, page = PAGE_MAGNET)
        fermer += { vm.cancelAdd() }
        ouvrir("http://$HOTE:${s.port}/")
        // the page tells when it has tried by itself
        attendre("lien lancé par la page") { demandes.any { it.endsWith("/essaye") } }
        compose.waitForIdle()
        assertEquals(null, vm.addRequest.value)
        toucherLaPage(Color.rgb(0, 170, 0))
        attendre("ajout ouvert") { vm.addRequest.value != null }
        assertEquals("Essai touché", vm.addRequest.value?.label)
        assertEquals(HOTE, vm.addRequest.value?.originDetail)
        // a magnet that would start without asking, and one for eMule alone, open nothing
        compose.runOnUiThread {
            vm.cancelAdd()
            vm.openPageMagnet("magnet:?xs=urn:btpk:" + "ab".repeat(32), HOTE)
            vm.openPageMagnet("magnet:?xt=urn:ed2k:31d6cfe0d16ae931b73c59d7e0c089c0&xl=10&dn=Essai", HOTE)
        }
        compose.waitForIdle()
        assertEquals(null, vm.addRequest.value)
    }

    /** The web pages of every window of the app. */
    private fun pagesWeb(): List<WebView> {
        fun dans(v: View): List<WebView> = if (v is WebView) listOf(v) else (v as? ViewGroup)?.children.orEmpty().flatMap(::dans).toList()
        var vues = emptyList<WebView>()
        instrumentation.runOnMainSync { vues = WindowInspector.getGlobalWindowViews().flatMap(::dans) }
        return vues
    }

    /** DG-72 : un proxy réglé sur le téléphone n'est jamais contourné. */
    @Test
    fun leProxyDuTelephoneResteEnPlace() {
        val reseau = app.getSystemService(ConnectivityManager::class.java)
        fermer += { commande("settings put global http_proxy :0") }
        commande("settings put global http_proxy $HOTE:9")
        assumeTrue("proxy non pris par ce téléphone", runCatching { compose.waitUntil(10_000) { reseau.defaultProxy != null } }.isSuccess)
        reseauQuiBloque()
        SitePage.newTunnel = { sites -> PageTunnel(sites).also { relais += it } }
        ouvrir("https://$SITE/")
        attendre("échec dit") { visible(R.string.page_site_echec, SITE) }
        assertEquals(0, relais.size)
    }

    /** DG-73, DG-74 : ni clé ouverte ni clé montrée, une cause, et « Réessayer » qui ouvre la page. */
    @Test
    fun echecDitSansLaCleEtPageRouverte() {
        val port = MockWebServer().let { s ->
            s.start(ici, 0)
            s.port.also { s.close() }
        }
        ouvrir("http://$HOTE:$port/api/torznab?apikey=abcdef0123456789abcdef&t=search")
        attendre("échec dit") { visible(R.string.page_site_refusee) }
        assertTrue(visible(R.string.page_site_echec, HOTE))
        assertTrue("clé montrée", !visible("apikey") && !visible("abcdef0123"))
        for (theme in listOf("light" to "clair", "dark" to "sombre")) {
            app.prefs.update { it.copy(theme = theme.first) }
            capturer("page-site-echec-${theme.second}")
        }
        // in the user's own browser: the site, never the key
        val vus = Collections.synchronizedList(ArrayList<String>())
        val garde = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW) return null
                vus += intent.dataString.orEmpty()
                return Instrumentation.ActivityResult(Activity.RESULT_OK, null)
            }
        }
        instrumentation.addMonitor(garde)
        toucher(R.string.page_site_navigateur)
        attendre("navigateur demandé") { vus.isNotEmpty() }
        instrumentation.removeMonitor(garde)
        assertTrue(vus.toString(), vus.single().endsWith("://$HOTE:$port/"))
        val demandes = Collections.synchronizedList(ArrayList<String>())
        site(port, demandes)
        toucher(R.string.page_site_reessayer)
        attendre("page ouverte") { demandes.isNotEmpty() && !visible(R.string.page_site_refusee) }
        assertEquals(listOf("http://$HOTE:$port/"), demandes.toList())
        verifierLeHautDeLaPage()
    }

    /** DG-75 : le haut de la page est visible en entier, sous le bandeau. */
    @Test
    fun hautDeLaPageVisible() {
        val demandes = Collections.synchronizedList(ArrayList<String>())
        val s = site(demandes = demandes)
        ouvrir("http://$HOTE:${s.port}/")
        attendre("page demandée") { demandes.isNotEmpty() }
        verifierLeHautDeLaPage()
    }

    private fun verifierLeHautDeLaPage() {
        app.prefs.update { it.copy(theme = "light") } // the page keeps its own colours
        val voulu = BANDE * app.resources.displayMetrics.density
        attendre("bande du haut de la page, $voulu pixels") {
            val e = ecran()
            val rouges = (0 until e.height).count { y -> e.getPixel(e.width / 2, y).let { Color.red(it) > 200 && Color.green(it) < 60 && Color.blue(it) < 60 } }
            Math.abs(rouges - voulu) <= 3
        }
    }

    private fun saitPasserParUnRelais() =
        WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS)

    private companion object {
        const val HOTE = "127.0.0.1"
        const val SITE = "site-essai.example"
        const val CLE = "essai-page-site"
        const val BANDE = 60
        const val MAGNET = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Essai%20"
        const val PAGE_TORRENT = "<!doctype html><html><head><meta name=viewport content='width=device-width, initial-scale=1'></head><body style='margin:0'>" +
            "<a href='/essai.torrent' style='display:block;height:100vh;background:#00a'>Torrent</a>" +
            "<script>location.href='/seul.torrent';setTimeout(function(){new Image().src='/essaye'},1500)</script></body></html>"
        const val PAGE_MAGNET = "<!doctype html><html><head><meta name=viewport content='width=device-width, initial-scale=1'></head><body style='margin:0'>" +
            "<a href='${MAGNET}touch%C3%A9' style='display:block;height:100vh;background:#0a0'>Magnet</a>" +
            "<script>location.href='${MAGNET}seul';setTimeout(function(){new Image().src='/essaye'},1500)</script></body></html>"
        const val PAGE = "<!doctype html><html><head><meta name=viewport content='width=device-width, initial-scale=1'><style>body{margin:0;background:#fff}" +
            "#haut{height:60px;background:#f00}</style></head><body><div id=haut></div><p>Page du site</p></body></html>"
    }
}
