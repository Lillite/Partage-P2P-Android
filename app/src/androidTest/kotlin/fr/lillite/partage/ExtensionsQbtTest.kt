package fr.lillite.partage

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.python.contrat.ResultLine
import fr.lillite.partage.qbt.PythonExtension
import fr.lillite.partage.qbt.QbtAddModel
import fr.lillite.partage.qbt.QbtPluginsModel
import fr.lillite.partage.search.SearchDownloads
import fr.lillite.partage.search.qbt.QbtOrigin
import fr.lillite.partage.search.qbt.QbtPlugin
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/**
 * LD-39 (lot 3c) : les extensions de recherche de qBittorrent avec la VRAIE extension Python
 * (Python 3.15 de Chaquopy), installée sur l'émulateur par tests-emulateur.sh : démarrage de
 * Python, chargement d'une extension, recherche dont les pages passent par l'appli, refus du
 * réseau local, extension sans Internet, arrêt d'une extension bloquée, téléchargement par
 * l'extension ; puis la page de réglages et la fenêtre de consentement (captures claires et sombres).
 */
@RunWith(AndroidJUnit4::class)
class ExtensionsQbtTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(FilsAuEchec())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val site = MockWebServer()

    @Before fun demarrer() {
        site.start()
        assertTrue(
            "extension Python absente : tests-emulateur.sh l'installe avant les tests",
            PythonExtension(app).state() is PythonExtension.State.Ready,
        )
    }

    @After fun arreter() { site.close() }

    private fun plugin(code: String, local: Boolean = true, downloads: Boolean = false) = QbtPlugin(
        file = "essai.py", name = "Essai", site = site.url("/").toString(), downloads = downloads,
        sha256 = "0".repeat(64), size = code.length, origin = QbtOrigin.FILE, localNetwork = local,
    )

    // l'adresse du faux site n'existe qu'une fois le serveur démarré (@Before)
    private val code by lazy {
        """
        #VERSION: 1.0
        # AUTHORS: Essai
        from helpers import retrieve_url, download_file
        from novaprinter import prettyPrinter

        class essai(object):
            url = "${site.url("/")}"
            name = "Essai"
            supported_categories = {"all": "0", "music": "2"}

            def search(self, what, cat="all"):
                for line in retrieve_url(self.url + "q?w=" + what + "&c=" + self.supported_categories[cat]).splitlines():
                    n, s = line.split(";")
                    prettyPrinter({"link": "magnet:?xt=urn:btih:" + n * 40, "name": n, "size": s, "seeds": 2, "leech": 1, "engine_url": self.url})

            def download_torrent(self, info):
                print(download_file(info))
        """.trimIndent()
    }

    @Test
    fun pythonReelRechercheEtProtections() = runBlocking {
        val ext = PythonExtension(app, searchMs = 6_000)
        assertTrue("Python 3.15 attendu", ext.hello().startsWith("3.15"))

        val checked = ext.check("essai.py", code)
        assertEquals("Essai", checked.name)
        assertEquals(listOf("all", "music"), checked.categories)
        assertTrue(checked.downloads)

        // la recherche : la page vient du faux site, par l'appli (l'extension n'a pas Internet)
        site.enqueue(MockResponse.Builder().body("a;1.5 GB\nb;700 KB\n").build())
        val hits = ArrayList<ResultLine>()
        ext.search(plugin(code), code, "un film", "music") { synchronized(hits) { hits += it } }
        assertEquals("/q?w=un%20film&c=2", site.takeRequest().url.let { it.encodedPath + "?" + it.encodedQuery })
        assertEquals(listOf("a" to 1_610_612_736L, "b" to 716_800L), hits.map { it.name to it.size })

        // réseau local refusé tant que l'utilisateur ne l'a pas permis pour cette extension
        hits.clear()
        ext.search(plugin(code, local = false), code, "x", "all") { hits += it }
        assertTrue(hits.isEmpty())
        assertEquals(1, site.requestCount)

        // les extensions permises sur le réseau local ont leur propre Python : une marque posée par une
        // extension du Python commun n'y est jamais visible
        val marque = code.replace("for line in retrieve_url", "import builtins\n        builtins._partage_marque = 1\n        for line in retrieve_url")
        ext.search(plugin(marque, local = false), marque, "x", "all") {}
        val voit = code.replace("for line in retrieve_url", "import builtins\n        assert not hasattr(builtins, '_partage_marque')\n        for line in retrieve_url")
        site.enqueue(MockResponse.Builder().body("seul;1 MB\n").build())
        val apart = ArrayList<ResultLine>()
        ext.search(plugin(voit), voit, "x", "all") { synchronized(apart) { apart += it } }
        assertEquals(listOf("seul"), apart.map { it.name })

        // une extension qui ouvre une connexion elle-même : Android refuse (pas de permission INTERNET)
        val socket = code.replace("for line in retrieve_url", "import socket\n        socket.create_connection(('1.1.1.1', 80), timeout=5)\n        for line in retrieve_url")
        val refus = runCatching { ext.search(plugin(socket), socket, "x", "all") {} }.exceptionOrNull()
        assertTrue("connexion directe refusée : $refus", refus is IOException && (refus.message.orEmpty().contains("Permission") || refus.message.orEmpty().contains("Errno")))

        // une extension bloquée dans une boucle : arrêtée au bout de son temps, l'extension repart ensuite
        val boucle = code.replace("for line in retrieve_url", "while True: pass\n        for line in retrieve_url")
        val t0 = System.currentTimeMillis()
        val bloquee = runCatching { ext.search(plugin(boucle), boucle, "x", "all") {} }.exceptionOrNull()
        assertTrue("arrêt d'une extension bloquée : $bloquee", bloquee is IOException)
        assertTrue("arrêtée en moins d'une minute", System.currentTimeMillis() - t0 < 60_000)
        assertTrue(ext.hello().startsWith("3.15"))

        // le téléchargement par l'extension (download_torrent), lui aussi par l'appli ; un .torrent de
        // 2 Mo passe par un tube (le binder n'en porterait pas autant)
        val gros = ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
        site.enqueue(MockResponse.Builder().body(okio.Buffer().write(gros)).build())
        val got = ext.download(plugin(code, downloads = true), code, site.url("/t/1.torrent").toString())
        assertArrayEquals(gros, (got as SearchDownloads.Result.Torrent).bytes)

        // un refus après chargement : Python repart à zéro, la recherche suivante marche
        ext.reset()
        assertTrue("Python repart après la remise à zéro", ext.hello().startsWith("3.15"))
        site.enqueue(MockResponse.Builder().body("c;1 MB\n").build())
        val apres = ArrayList<ResultLine>()
        ext.search(plugin(code), code, "x", "all") { synchronized(apres) { apres += it } }
        assertEquals(listOf("c"), apres.map { it.name })
    }

    /**
     * #344: the extension's processes (shared Python, and the one for local-network plugins) stopped
     * again and again (refused plugins, stuck plugins) never die while the app is bound to them: Android
     * would count it as a crash and hold the next connection for its restart delay, past the 15 s the
     * app waits (« l'extension Python ne répond pas », which fails the search here). Checked in Android's
     * own log too: no restart of a crashed service of the extension.
     */
    @Test
    fun remisesAZeroRepeteesSansAttente() = runBlocking {
        val ext = PythonExtension(app, searchMs = 3_000)
        val depuis = System.currentTimeMillis()
        assertTrue(ext.hello().startsWith("3.15"))
        val boucle = code.replace("for line in retrieve_url", "while True: pass\n        for line in retrieve_url")
        val marque = code.replace("for line in retrieve_url", "import builtins\n        builtins._partage_marque = 1\n        for line in retrieve_url")
        val voit = code.replace("for line in retrieve_url", "import builtins\n        assert not hasattr(builtins, '_partage_marque')\n        for line in retrieve_url")

        // the shared Python has no local network (the fake site is local): its marks are read at load time
        fun enTete(vararg lignes: String) = code.replace("class essai(object):", (lignes.toList() + listOf("", "class essai(object):")).joinToString("\n"))
        val marqueHaut = enTete("import builtins", "builtins._partage_marque = 1")
        val voitHaut = enTete("import builtins", "assert not hasattr(builtins, '_partage_marque')")
        repeat(4) { tour ->
            // both processes in turn: the shared Python, then the one for plugins allowed on the local network
            val local = tour % 2 == 1
            // a mark left by a plugin, then a reset: what runs next never sees it (a fresh Python)
            if (local) {
                site.enqueue(MockResponse.Builder().body("marque;1 MB\n").build())
                ext.search(plugin(marque), marque, "x", "all") {}
                ext.reset()
                site.enqueue(MockResponse.Builder().body("propre;1 MB\n").build())
                val propre = ArrayList<ResultLine>()
                ext.search(plugin(voit), voit, "x", "all") { synchronized(propre) { propre += it } }
                assertEquals("tour $tour : Python neuf après la remise à zéro", listOf("propre"), propre.map { it.name })
            } else {
                assertEquals("Essai", ext.check("essai.py", marqueHaut).name)
                ext.reset()
                assertEquals("tour $tour : Python neuf après la remise à zéro", "Essai", ext.check("essai.py", voitHaut).name)
            }
            // a stuck plugin, stopped; that very process answers at once afterwards
            val bloquee = runCatching { ext.search(plugin(boucle, local = local), boucle, "x", "all") {} }.exceptionOrNull()
            assertTrue("tour $tour : extension bloquée arrêtée : $bloquee", bloquee is IOException)
            if (local) {
                site.enqueue(MockResponse.Builder().body("apres;1 MB\n").build())
                val apres = ArrayList<ResultLine>()
                ext.search(plugin(code), code, "x", "all") { synchronized(apres) { apres += it } }
                assertEquals("tour $tour : reprise", listOf("apres"), apres.map { it.name })
            } else {
                assertEquals("tour $tour : reprise", "Essai", ext.check("essai.py", code).name)
            }
        }
        assertEquals("redémarrages d'Android après un plantage de l'extension", emptyList<String>(), plantagesExtension(depuis))
    }

    /** The lines of Android's log since [depuis] (ms) where it restarts a crashed service of the extension. */
    private fun plantagesExtension(depuis: Long): List<String> {
        val t = "%d.%03d".format(depuis / 1000, depuis % 1000)
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("logcat -d -b all -T $t -s ActivityManager")
        val log = android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
        return log.lineSequence().filter { "Scheduling restart of crashed service" in it && "fr.lillite.partage.python" in it }.toList()
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun attendre(quoi: String, delai: Long = 20_000, condition: () -> Boolean) {
        runCatching { compose.waitUntil(delai) { condition() } }.onFailure { throw AssertionError("attente expirée : $quoi", it) }
    }

    @Test
    fun pageEtConsentement() {
        val avant = app.prefs.settings.value.theme
        val dejaLa = app.engines.qbt.plugins.value.map { it.file }.toSet()
        try {
            app.prefs.update { it.copy(theme = "light") }
            compose.activityRule.scenario.onActivity { ViewModelProvider(it)[MainViewModel::class.java].openSettings("qbt-plugins") }
            attendre("page des extensions") { compose.onAllNodes(hasTestTag("qbt-page")).fetchSemanticsNodes().isNotEmpty() }
            // #206: Python's first start on a slow emulator (Android 9) can pass 20 s; the page waits
            // QbtPluginsModel.HELLO_LIMIT_MS at most, then says why: the test waits as long, and
            // reports the page's error if there is one instead of a bare timeout
            fun echec() = compose.onAllNodes(hasTestTag("qbt-python-reessayer")).fetchSemanticsNodes().isNotEmpty()
            attendre("version de Python affichée", QbtPluginsModel.HELLO_LIMIT_MS + 10_000) {
                echec() || compose.onAllNodes(hasText("Python 3.15", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            if (echec()) {
                val textes = compose.onAllNodes(androidx.compose.ui.test.hasAnyAncestor(hasTestTag("qbt-extension"))).fetchSemanticsNodes()
                    .flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
                throw AssertionError("Python ne démarre pas, la page le dit : $textes")
            }
            capturer("extensions-qbittorrent-page-clair")
            app.prefs.update { it.copy(theme = "dark") }
            capturer("extensions-qbittorrent-page-sombre")

            // un fichier du téléphone : vérifié par l'extension, puis la fenêtre de consentement
            val fichier = File(app.cacheDir, "essai.py").apply { writeText(code) }
            var add: QbtAddModel? = null
            compose.activityRule.scenario.onActivity { add = ViewModelProvider(it)[QbtAddModel::class.java] }
            add!!.fromFile(Uri.fromFile(fichier))
            attendre("fenêtre de consentement") { compose.onAllNodes(hasTestTag("qbt-consentement")).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(compose.onAllNodes(hasText("SHA-256", substring = true)).fetchSemanticsNodes().isNotEmpty())
            capturer("extensions-qbittorrent-consentement-sombre")
            app.prefs.update { it.copy(theme = "light") }
            capturer("extensions-qbittorrent-consentement-clair")
            compose.onNode(hasTestTag("qbt-confirmer")).performClick()
            attendre("extension installée") { app.engines.qbt.plugins.value.any { it.file == "essai.py" && it.name == "Essai" } }
            // OA-23: the page now sits in Recherche, under its own header: on a small screen the new row can
            // be below the fold of the list, which only builds the rows it shows; scrolled to, as a user would
            attendre("ligne de l'extension") {
                runCatching { compose.onNode(hasTestTag("qbt-page")).performScrollToNode(hasTestTag("qbt-ligne-essai")) }
                compose.onAllNodes(hasTestTag("qbt-ligne-essai")).fetchSemanticsNodes().isNotEmpty()
            }
            // elle devient une source de la recherche BitTorrent
            assertTrue(app.engines.searchSources().any { it.name == "Essai" })
        } catch (e: AssertionError) {
            fail(e.message + " — " + compose.onAllNodes(isRoot()).fetchSemanticsNodes().size + " fenêtres")
        } finally {
            if ("essai.py" !in dejaLa) app.engines.qbt.remove("essai.py")
            app.prefs.update { it.copy(theme = avant) }
        }
    }
}
