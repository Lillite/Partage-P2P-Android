package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.search.RssFeed
import fr.lillite.partage.search.SiteAccess
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.net.InetAddress

/**
 * FX-28 à FX-32 : depuis le Flux, la vérification d'un site dans la page de l'appli, puis la relecture
 * du flux. L'appareil sert lui-même deux sites (127.0.0.1 et localhost) qui refusent sans leur cookie.
 */
@RunWith(AndroidJUnit4::class)
class FluxVerificationTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AutorisationsAccordees()).around(AssistantDejaVu()).around(compose)

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val app get() = instrumentation.targetContext.applicationContext as PartageApp
    private val rss get() = app.engines.rss
    private val site = MockWebServer()
    private var avant: List<RssFeed> = emptyList()

    /** The pages shown to the user's browser, in order. */
    private val pages = java.util.Collections.synchronizedList(ArrayList<String>())

    /** The sites that refuse the app even with the cookie. */
    @Volatile private var refuseToujours = false

    @Before
    fun preparer() {
        site.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val hote = request.url.host
                if (request.url.encodedPath != "/rss") return MockResponse(code = 404)
                // only the web page asks for HTML
                val page = "text/html" in request.headers["Accept"].orEmpty()
                if (page) pages += hote
                if (!page && !refuseToujours && "cf_clearance=ok" in request.headers["Cookie"].orEmpty()) return MockResponse.Builder().body(flux(hote)).build()
                return MockResponse.Builder().code(403).setHeader("cf-mitigated", "challenge").setHeader("Content-Type", "text/html")
                    .setHeader("Set-Cookie", "cf_clearance=ok; Path=/").body("<html><body><h1>Just a moment</h1></body></html>").build()
            }
        }
        site.start(InetAddress.getByName(HOTES.first()), 0)
        // the test phones are in airplane mode: the app is told it has a network, these sites being on the phone itself
        app.engines.onNetworkUp()
        oublier()
        avant = rss.feeds
        rss.setFeeds(HOTES.map { RssFeed(adresse(it), "Flux $it") })
        runBlocking { app.engines.checkRss(force = true) }
        HOTES.forEach { assertEquals(adresse(it), sante(it).verifyUrl) }
        compose.runOnUiThread { vm.goTo(Tabs.FEED) }
        compose.onAllNodes(hasText(app.getString(R.string.flux_rss_flux))).onFirst().performClick()
    }

    @After
    fun remettre() {
        app.engines.onNetworkLost()
        rss.setFeeds(avant)
        oublier()
        site.close()
    }

    private fun oublier() {
        HOTES.forEach(SiteAccess::forget)
        instrumentation.runOnMainSync { android.webkit.CookieManager.getInstance().removeAllCookies(null) }
    }

    private fun adresse(hote: String) = "http://$hote:${site.port}/rss"

    private fun sante(hote: String) = rss.health(rss.feeds.first { it.url == adresse(hote) })

    /** The page is there for good: its cookie has reached the browser. */
    private fun cookie(hote: String) = android.webkit.CookieManager.getInstance().getCookie(adresse(hote)) != null

    private fun flux(hote: String) = """<?xml version="1.0"?><rss version="2.0"><channel><title>$hote</title>""" +
        (1..3).joinToString("") { "<item><title>Essai $hote $it</title><guid>$hote$it</guid><link>magnet:?xt=urn:btih:${"%040x".format((hote + it).hashCode().toLong() and 0xffffffffL)}</link></item>" } +
        "</channel></rss>"

    private fun attendre(quoi: String, ok: () -> Boolean) {
        runCatching {
            compose.waitUntil(45_000) {
                Thread.sleep(200)
                ok()
            }
        }.onFailure { throw AssertionError("$quoi : pas vu en 45 s ; pages $pages, santé ${HOTES.map(::sante)}", it) }
    }

    /** The « 3 » of the feed's own row, never the one of the tab. */
    private fun rangee(hote: String): List<androidx.compose.ui.geometry.Rect> {
        val nom = compose.onAllNodes(hasText("Flux $hote"), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot ?: return emptyList()
        return compose.onAllNodes(hasText("3"), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
            .filter { it.right <= nom.left && it.top < nom.bottom + 4 * nom.height && it.bottom > nom.top }
    }

    private fun visible(texte: String) = compose.onAllNodes(hasText(texte, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun dit(texte: String) = vm.message.value == texte || visible(texte)

    private fun toucher(texte: Int) = compose.onAllNodes(hasText(app.getString(texte))).onFirst().performClick()

    private fun bouton(hote: String) = hasContentDescription(app.getString(R.string.flux_verif_faire_pour, "Flux $hote"))

    private fun montrer(quoi: androidx.compose.ui.test.SemanticsMatcher) =
        attendre("élément de la liste") { runCatching { compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(quoi) }.isSuccess }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val fin = System.currentTimeMillis() + 1_500
        compose.waitUntil(5_000) { System.currentTimeMillis() > fin }
        val image = instrumentation.uiAutomation.takeScreenshot()
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun unFluxVerifiePuisReluDesLeRetour() {
        val (hote, autre) = HOTES
        montrer(bouton(hote))
        for (theme in listOf("light" to "clair", "dark" to "sombre")) {
            app.prefs.update { it.copy(theme = theme.first) }
            capturer("flux-verification-${theme.second}")
        }
        compose.onNode(bouton(hote)).performClick()
        attendre("page du site") { pages == listOf(hote) && cookie(hote) }
        toucher(R.string.ui_sitesscreen_fini)
        attendre("flux relu") { sante(hote).error == null && sante(hote).items == 3 }
        assertEquals("l'autre site n'est pas relu", 1, sante(autre).failures)
        attendre("bouton parti") { compose.onAllNodes(bouton(hote)).fetchSemanticsNodes().isEmpty() }
        // FX-32 : le nombre de non-lus est sous le nom du réseau, sans le toucher
        montrer(hasText("Flux $hote"))
        attendre("nombre de non-lus") { rangee(hote).size == 1 }
        val nombre = rangee(hote).single()
        val noms = compose.onAllNodes(hasText("Torrent"), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
        assertTrue("aucun nom de réseau", noms.isNotEmpty())
        assertTrue("$nombre recouvre $noms", noms.none { it.overlaps(nombre) })
        capturer("flux-non-lus")
    }

    @Test
    fun lesSitesLUnApresLAutre() {
        val toutes = hasText(app.resources.getQuantityString(R.plurals.flux_verif_toutes, 2, 2))
        montrer(toutes)
        compose.onNode(toutes).performClick()
        attendre("premier site") { pages.size == 1 && cookie(pages[0]) && visible(app.getString(R.string.flux_verif_etape, 1, 2, "")) }
        capturer("flux-verification-serie")
        toucher(R.string.ui_sitesscreen_fini)
        attendre("second site") { pages.size == 2 && cookie(pages[1]) && visible(app.getString(R.string.flux_verif_etape, 2, 2, "")) }
        toucher(R.string.ui_sitesscreen_fini)
        attendre("les deux flux relus") { HOTES.all { sante(it).error == null } }
        assertEquals(HOTES.toSet(), pages.toSet())
        assertEquals(null, vm.verify.value)
    }

    @Test
    fun unSitePasseEtUnSiteQuiRefuseEncore() {
        refuseToujours = true
        val toutes = hasText(app.resources.getQuantityString(R.plurals.flux_verif_toutes, 2, 2))
        montrer(toutes)
        compose.onNode(toutes).performClick()
        attendre("premier site") { pages.size == 1 }
        toucher(R.string.flux_verif_passer)
        attendre("second site") { pages.size == 2 && cookie(pages[1]) }
        toucher(R.string.ui_sitesscreen_fini)
        val (saute, fait) = pages.toList()
        attendre("refus dit") { dit(app.getString(R.string.flux_verif_refuse, "Flux $fait")) }
        assertEquals("site passé : pas relu", 1, sante(saute).failures)
        assertEquals(2, sante(fait).failures)
        attendre("bouton toujours là") { compose.onAllNodes(bouton(fait)).fetchSemanticsNodes().isNotEmpty() || runCatching { montrer(bouton(fait)) }.isSuccess }
    }

    /** FX-29 : sans réseau, l'accès est gardé, rien n'est demandé au site et l'appli le dit. */
    @Test
    fun horsLigneRienNEstDemande() {
        val hote = HOTES.first()
        montrer(bouton(hote))
        compose.onNode(bouton(hote)).performClick()
        attendre("page du site") { pages == listOf(hote) && cookie(hote) }
        app.engines.onNetworkLost()
        toucher(R.string.ui_sitesscreen_fini)
        attendre("hors ligne dit") { dit(app.getString(R.string.flux_verif_hors_ligne, "Flux $hote")) }
        assertEquals(1, sante(hote).failures)
        assertTrue("accès gardé", SiteAccess.pass(hote) != null)
    }

    /** FX-31 : chaque site de la série est nommé avec ce qui lui est arrivé. */
    @Test
    fun leMessageDeFinNommeChaqueSite() {
        val lu = fr.lillite.partage.search.RssAutomation.Health(items = 2)
        val dit = FeedChecks.message(
            listOf("Lu" to lu, "Refus" to lu.copy(error = "Cloudflare", verifyUrl = "https://refus.example/"), "Panne" to lu.copy(error = "HTTP 500")),
            without = listOf("Trop tôt"),
            offline = listOf("Sans réseau"),
        )
        val attendu = listOf(
            app.getString(R.string.flux_verif_relu, "Lu"),
            app.getString(R.string.flux_verif_refuse, "Refus"),
            app.getString(R.string.flux_verif_echec, "Panne", "HTTP 500"),
            app.getString(R.string.flux_verif_sans_acces, "Trop tôt"),
            app.getString(R.string.flux_verif_hors_ligne, "Sans réseau"),
        )
        assertEquals(attendu.joinToString(" "), dit)
    }

    private companion object {
        val HOTES = listOf("127.0.0.1", "localhost")
    }
}
