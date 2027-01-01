package fr.lillite.partage

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.webkit.WebSettings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import androidx.webkit.WebViewFeature
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.net.InetAddress

/**
 * AF-31 à AF-35 : page sombre, zoom forcé, taille du texte et exception par site, sur de vraies pages
 * servies par l'appareil lui-même. Chaque page dit elle-même au serveur son zoom et ce qu'elle voit.
 */
@RunWith(AndroidJUnit4::class)
class PagesWebTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AutorisationsAccordees()).around(AssistantDejaVu()).around(compose)

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val app get() = instrumentation.targetContext.applicationContext as PartageApp
    private val site = MockWebServer()

    /** What the page on screen last said: its zoom, whether our script is in it, its text size. */
    private data class Etat(val page: String, val zoom: Float, val script: Boolean, val texte: Float, val titre: String)

    @Volatile private var etat: Etat? = null

    @Volatile private var agent: String? = null

    @Before
    fun ouvrirLeSite() {
        site.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val chemin = request.url.encodedPath.removePrefix("/")
                if (chemin == "etat") {
                    val q = request.url
                    etat = Etat(q.queryParameter("page")!!, q.queryParameter("zoom")!!.toFloat(), q.queryParameter("script") == "oui", q.queryParameter("texte")!!.toFloat(), q.queryParameter("titre").orEmpty())
                    return MockResponse(code = 204)
                }
                if (chemin == "redirige") return MockResponse.Builder().code(302).setHeader("Location", "/captcha-page").build()
                val corps = PAGES[chemin] ?: return MockResponse(code = 404)
                agent = request.headers["User-Agent"]
                return MockResponse.Builder().code(if (chemin == "refusee") 403 else 200).setHeader("Content-Type", "text/html; charset=utf-8")
                    .body("<!doctype html><html><head>$corps</head><body><p><span id=t>Texte</span></p><script>${rapport(chemin)}</script></body></html>").build()
            }
        }
        site.start(InetAddress.getByName(HOTE), 0)
    }

    @After
    fun fermerLeSite() = site.close()

    private fun rapport(page: String) = "setInterval(function(){fetch('/etat?page=$page&zoom='+visualViewport.scale+" +
        "'&script='+(window.partageZoom?'oui':'non')+'&texte='+document.getElementById('t').getBoundingClientRect().height+'&titre='+document.title)},300)"

    private fun regler(change: (WebPageSettings) -> WebPageSettings) = app.prefs.update { it.copy(webPages = change(it.webPages)) }

    private fun ouvrir(page: String, arrivee: String = page) {
        compose.runOnUiThread { vm.closeVerification() }
        compose.waitForIdle()
        etat = null
        compose.runOnUiThread { vm.openVerification("http://$HOTE:${site.port}/$page") }
        attendre("page $page ouverte") { etat?.page == arrivee }
    }

    private fun attendre(quoi: String, ok: () -> Boolean) {
        runCatching {
            compose.waitUntil(45_000) {
                Thread.sleep(200)
                ok()
            }
        }.onFailure { throw AssertionError("$quoi : pas vu en 45 s ; état $etat, couleur ${Integer.toHexString(couleur())}", it) }
    }

    /** Two real fingers moving apart in the middle of the page. */
    private fun ecarterLesDoigts() {
        compose.onAllNodes(isDialog()).onFirst().performTouchInput {
            val y = height * 0.6f
            pinch(Offset(width * 0.45f, y), Offset(width * 0.1f, y), Offset(width * 0.55f, y), Offset(width * 0.9f, y), 600)
        }
    }

    private fun attendreZoomPossible(page: String) = attendre("zoom à deux doigts sur $page") {
        if (etat!!.zoom < 1.5f) ecarterLesDoigts()
        etat!!.zoom >= 1.5f
    }

    private fun verifierZoomImpossible(page: String) {
        repeat(3) {
            ecarterLesDoigts()
            laisserPasser(1_200)
        }
        assertEquals("zoom sur $page", 1f, etat!!.zoom, 0.05f)
    }

    /** Time for what was asked to be drawn: under this test rule the screens only move on while it waits. */
    private fun laisserPasser(ms: Long) {
        compose.waitForIdle()
        val fin = System.currentTimeMillis() + ms
        compose.waitUntil(ms + 5_000) { System.currentTimeMillis() > fin }
    }

    private fun couleur(): Int {
        val ecran = instrumentation.uiAutomation.takeScreenshot() ?: return Color.TRANSPARENT
        // the middle of the page, where it only has its background
        return ecran.copy(Bitmap.Config.ARGB_8888, false).getPixel(ecran.width / 2, ecran.height * 2 / 3)
    }

    private fun clarte(c: Int) = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3

    private fun attendreSombre(quoi: String) = attendre("$quoi sombre") { clarte(couleur()) < 70 }

    private fun attendreClaire(quoi: String) = attendre("$quoi claire") { clarte(couleur()) > 240 }

    private fun toucher(texte: Int) = compose.onAllNodes(hasText(app.getString(texte))).onFirst().performClick()

    private fun capturer(nom: String) {
        // the phone's own screenshot can be one drawing behind what the test already knows
        laisserPasser(1_500)
        val image = instrumentation.uiAutomation.takeScreenshot()
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun zoomForceSurUnSiteQuiLInterdit() {
        regler { it.copy(dark = "never") }
        ouvrir("interdit")
        attendreZoomPossible("un site qui l'interdit")
        assertEquals("identité du navigateur changée", WebSettings.getDefaultUserAgent(app), agent)
        // the site puts its rule back by itself, a moment after the page is shown
        ouvrir("reinterdit")
        attendre("règle remise par le site") { etat!!.titre == "remis" }
        attendreZoomPossible("un site qui l'interdit à nouveau")
        // the setting off: the site decides, and nothing is added to its page
        regler { it.copy(forceZoom = false) }
        ouvrir("interdit")
        verifierZoomImpossible("un site qui l'interdit, réglage éteint")
        assertFalse("script ajouté malgré le réglage éteint", etat!!.script)
        ouvrir("libre")
        attendreZoomPossible("un site qui le permet, réglage éteint")
    }

    @Test
    fun exceptionDeZoomPourUnSite() {
        ouvrir("interdit")
        attendre("script de zoom") { etat!!.script }
        toucher(R.string.pages_web_affichage)
        toucher(R.string.pages_web_zoom_ce_site)
        attendre("exception gardée") { app.prefs.settings.value.webPages.ownZoomSites == setOf(HOTE) }
        // the page already open takes it at once
        attendre("script retiré") { !etat!!.script }
        ouvrir("interdit")
        verifierZoomImpossible("un site en exception")
        assertFalse(etat!!.script)
    }

    @Test
    fun rienAjouteAUnePageDeControle() {
        // known by what it asks for, by its address after a redirection, or by its error code
        for ((page, arrivee) in listOf("controle" to "controle", "redirige" to "captcha-page", "refusee" to "refusee")) {
            ouvrir(page, arrivee)
            verifierZoomImpossible(page)
            assertFalse("script ajouté à une page de contrôle : $page", etat!!.script)
        }
        // a check that comes after the page: our script goes away
        ouvrir("tardif")
        attendre("script de zoom avant le contrôle") { etat!!.script }
        attendre("script retiré au contrôle") { etat!!.titre == "controle" && !etat!!.script }
        // the page that follows the check gets the zoom again
        ouvrir("interdit")
        attendreZoomPossible("la page qui suit le contrôle")
    }

    @Test
    fun tailleDuTexteDesPages() {
        ouvrir("libre")
        val avant = etat!!.texte
        regler { it.copy(textPercent = 200) }
        attendre("texte agrandi") { etat!!.texte > avant * 1.6f }
        regler { it.copy(textPercent = 100) }
        attendre("texte revenu") { etat!!.texte < avant * 1.1f }
    }

    @Test
    fun pageSombre() {
        val saitAssombrir = WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)
        // Android 9's own web engine (2018) cannot; a recent Android must
        if (Build.VERSION.SDK_INT >= 33) assertTrue("moteur web sans assombrissement", saitAssombrir)
        assumeTrue("moteur web trop ancien", saitAssombrir)
        app.prefs.update { it.copy(theme = "light") }
        ouvrir("libre")
        attendreClaire("page, appli claire")
        capturer("page-web-claire")
        // « Comme l'appli »: the page follows the app's theme while it is open
        app.prefs.update { it.copy(theme = "dark") }
        attendreSombre("page, appli sombre")
        capturer("page-web-sombre")
        regler { it.copy(dark = "never") }
        attendreClaire("page, jamais sombre")
        app.prefs.update { it.copy(theme = "light") }
        regler { it.copy(dark = "always") }
        attendreSombre("page, toujours sombre")
        // the exception, from the page itself
        toucher(R.string.pages_web_affichage)
        toucher(R.string.pages_web_sombre_ce_site)
        attendre("exception gardée") { app.prefs.settings.value.webPages.lightSites == setOf(HOTE) }
        attendreClaire("page d'un site en exception")
        regler { it.copy(lightSites = emptySet()) }
        // a site with its own dark colours keeps exactly them
        ouvrir("sombre")
        attendre("couleurs sombres du site") { ecart(couleur(), Color.rgb(0x10, 0x30, 0x50)) <= 6 }
        regler { it.copy(dark = "never") }
        attendre("couleurs claires du site") { ecart(couleur(), Color.rgb(0xF0, 0xE0, 0xD0)) <= 6 }
    }

    private fun ecart(a: Int, b: Int) =
        maxOf(Math.abs(Color.red(a) - Color.red(b)), Math.abs(Color.green(a) - Color.green(b)), Math.abs(Color.blue(a) - Color.blue(b)))

    /** AF-34 : les exceptions se voient et se retirent dans Réglages › Apparence et affichage. */
    @Test
    fun sectionDesReglages() {
        regler { it.copy(lightSites = setOf("exemple.org"), ownZoomSites = setOf("exemple.net")) }
        compose.runOnUiThread { vm.openSettings("display") }
        // the page is one long item: brought into view by the line itself
        val ligne = compose.onAllNodes(hasText("exemple.org")).onFirst()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("exemple.org")).fetchSemanticsNodes().isNotEmpty() }
        ligne.montrer()
        for (theme in listOf("light" to "clair", "dark" to "sombre")) {
            app.prefs.update { it.copy(theme = theme.first) }
            // the title brought back at the top: the whole section in the picture
            compose.onAllNodes(hasText(app.getString(R.string.pages_web_titre))).onFirst().montrer()
            capturer("pages-web-reglages-${theme.second}")
            ligne.montrer()
            capturer("pages-web-exceptions-${theme.second}")
        }
        ligne.performClick()
        compose.waitUntil(5_000) { app.prefs.settings.value.webPages.lightSites.isEmpty() }
        assertEquals(setOf("exemple.net"), app.prefs.settings.value.webPages.ownZoomSites)
        // the bottom bar's labels have a « Toujours » too, above this section
        val toujours = compose.onAllNodes(hasText(app.getString(R.string.pages_web_toujours))).onLast()
        toujours.montrer()
        toujours.performClick()
        compose.waitUntil(5_000) { app.prefs.settings.value.webPages.dark == "always" }
    }

    private fun SemanticsNodeInteraction.montrer() {
        performScrollTo()
        compose.waitForIdle()
    }

    private companion object {
        const val HOTE = "127.0.0.1"
        const val INTERDIT = "<meta name=viewport content='width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no'>"
        val PAGES = mapOf(
            "libre" to "<meta name=viewport content='width=device-width, initial-scale=1'>",
            "interdit" to INTERDIT,
            "reinterdit" to "$INTERDIT<script>setTimeout(function(){document.querySelector('meta').content='width=device-width, initial-scale=1, user-scalable=0';document.title='remis'},3000)</script>",
            "controle" to "$INTERDIT<script src='/captcha/essai.js'></script>",
            "captcha-page" to INTERDIT,
            "refusee" to INTERDIT,
            "tardif" to "$INTERDIT<script>setTimeout(function(){var s=document.createElement('script');s.src='/captcha/essai.js';document.head.appendChild(s);document.title='controle'},8000)</script>",
            "sombre" to "<meta name=viewport content='width=device-width, initial-scale=1'><meta name=color-scheme content='light dark'>" +
                "<style>body{background:#f0e0d0}@media (prefers-color-scheme:dark){body{background:#103050}}</style>",
        )
    }
}
