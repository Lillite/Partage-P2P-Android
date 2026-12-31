package fr.lillite.partage

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.services.storage.TestStorage
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import androidx.window.testing.layout.FoldingFeature
import androidx.window.testing.layout.TestWindowLayoutInfo
import androidx.window.testing.layout.WindowLayoutInfoPublisherRule
import fr.lillite.partage.bittorrent.CreateRequest
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.ui.Hinge
import fr.lillite.partage.ui.ListDetailLayout
import fr.lillite.partage.ui.TorrentsScreen
import fr.lillite.partage.ui.rememberHinge
import fr.lillite.partage.ui.rememberListDetail
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import androidx.window.layout.FoldingFeature as Pli

/**
 * Lot L9 on the device, what the CI phones could not show by themselves (GE-3, GE-4):
 * a foldable held as a book, its hinge simulated by Jetpack WindowManager's test rule, with the list on
 * one side and the detail on the other; and the permanent drawer of a window wider than 1 200 dp,
 * drawn by the app's real root at a smaller density (the phone itself is not changed, nothing to put back).
 * Captures light and dark go with the CI reports (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class GrandsEcransTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val charniere = WindowLayoutInfoPublisherRule()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(FilsAuEchec())
        .around(charniere)
        .around(compose)

    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val ctx get() = compose.activity

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun attendre(quoi: String, ms: Long = 20_000, ok: () -> Boolean) = compose.waitUntil(quoi, ms) { runCatching(ok).getOrDefault(false) }

    /** The texts and test tags of every window, in order: what a failed wait saw. */
    private fun texteALEcran(): String = runCatching {
        compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().joinToString(" || ") { racine ->
            val vus = mutableListOf<String>()
            fun parcourir(n: SemanticsNode) {
                n.config.getOrNull(SemanticsProperties.TestTag)?.let { vus += "#$it" }
                n.config.getOrNull(SemanticsProperties.Text)?.forEach { vus += it.text }
                n.children.forEach(::parcourir)
            }
            parcourir(racine)
            vus.joinToString(", ")
        }.take(2000)
    }.getOrElse { "illisible (${it.message})" }

    private fun present(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun bords(tag: String): Rect = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInWindow

    /** One torrent of two small files, seeded at once, in the list. */
    private fun unTorrent(): String {
        val racine = File(ctx.cacheDir, "lot-l9/Album de test").apply {
            deleteTree()
            mkdirs()
        }
        listOf("01 Ouverture.flac", "02 Final.flac").forEach { p -> File(racine, p).writeBytes(ByteArray(1_300_000) { (it * 7 + p.length).toByte() }) }
        val octets = runBlocking {
            vm.bt.createTorrent(CreateRequest(racine, addPublicTrackers = false, trackers = listOf(listOf("udp://tracker.example.org:6969/announce"))), seed = true)
        }
        val id = vm.bt.preview(octets).id
        attendre("le torrent dans la liste", 30_000) { vm.torrents.value.any { it.id == id } }
        return id
    }

    private fun montrer(theme: String, page: @Composable () -> Unit) {
        // read once, outside the composition: the look the user chose (sizes, font), as the app draws it
        val look = vm.settings.value.display
        compose.runOnUiThread { compose.activity.setContent { Theme(theme, false, look) { page() } } }
        compose.waitForIdle()
    }

    /** The layout itself, its pane open, on each side of the hinge: no torrent, no tap, only the app's code. */
    @Test
    fun ge3DispositionSeuleDePartEtDAutreDeLaCharniere() {
        montrer("light") {
            Sonde()
            ListDetailLayout(rememberListDetail(), paneOpen = true, onClosePane = {}, listTag = "liste-seule", pane = { Text("Détail") }) {
                Text("Liste")
            }
        }
        val pli = FoldingFeature(ctx, size = 60, state = Pli.State.HALF_OPENED, orientation = Pli.Orientation.VERTICAL)
        publier("charnière vue par la disposition", TestWindowLayoutInfo(listOf(pli))) { present("detail-cote") }
        assertFalse("rien à glisser : la charnière est la limite", present("separation"))
        val liste = bords("liste-seule")
        val detail = bords("detail-cote")
        assertTrue("liste ${liste.right} avant la charnière ${pli.bounds.left}", liste.right <= pli.bounds.left + 1)
        assertTrue("détail ${detail.left} après la charnière ${pli.bounds.right}", detail.left >= pli.bounds.right - 1)
        publier("déplié, la disposition du téléphone", TestWindowLayoutInfo(emptyList())) { vu == null && !present("detail-cote") }
    }

    @Test
    fun ge3ListeEtDetailDePartEtDAutreDeLaCharniere() {
        val id = unTorrent()
        listOf("light" to "clair", "dark" to "sombre").forEach { (theme, nom) ->
            vu = null
            brut = null
            sansCycle = null
            horsCompose = null
            effet = "jamais lancé"
            montrer(theme) {
                Sonde()
                TorrentsScreen(vm, Modifier)
            }
            // a phone in portrait: the detail would cover the list, as before
            compose.onAllNodes(hasText("Album de test")).onFirst().assertExists()
            // a 60 px hinge in the middle of the window, half open: the phone held as a book
            val pli = FoldingFeature(ctx, size = 60, state = Pli.State.HALF_OPENED, orientation = Pli.Orientation.VERTICAL)
            // a reader outside Compose, on its own thread: tells a lost sending from a screen that does not read
            val lecteur = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
                WindowInfoTracker.getOrCreate(ctx).windowLayoutInfo(ctx).collect { horsCompose = it }
            }
            try {
                publier("charnière vue par l'écran ($nom)", TestWindowLayoutInfo(listOf(pli))) { vu != null }
            } finally {
                lecteur.cancel()
            }
            // on a small phone (320 × 640 px on the CI) the row sits below the filters, out of the window,
            // where a touch lands nowhere: the row's own click action, the one TalkBack uses, opens it
            compose.onAllNodes(hasText("Album de test") and hasClickAction()).onFirst().performSemanticsAction(SemanticsActions.OnClick)
            try {
                attendre("détail à côté de la liste ($nom)") { present("detail-cote") }
            } catch (e: ComposeTimeoutException) {
                val liste = runCatching { bords("liste-torrents").toString() }.getOrElse { "absente" }
                throw AssertionError("${e.message} ; charnière vue : $vu ; fenêtre ${ctx.window.decorView.width} px ; liste $liste ; à l'écran : ${texteALEcran()}", e)
            }
            assertTrue("liste toujours visible", present("liste-torrents"))
            assertFalse("rien à glisser : la charnière est la limite", present("separation"))
            val liste = bords("liste-torrents")
            val detail = bords("detail-cote")
            // nothing under the hinge: the list ends before it, the detail starts after it (one pixel of rounding)
            assertTrue("liste ${liste.right} avant la charnière ${pli.bounds.left}", liste.right <= pli.bounds.left + 1)
            assertTrue("détail ${detail.left} après la charnière ${pli.bounds.right}", detail.left >= pli.bounds.right - 1)
            capturer("pliable-liste-detail-$nom")
            // flat again, on a phone's width: the usual layout, the torrent still in the list
            publier("plus de volet à côté, déplié ($nom)", TestWindowLayoutInfo(emptyList())) { vu == null && !present("detail-cote") }
            assertTrue(vm.torrents.value.any { it.id == id })
        }
    }

    /**
     * Sends [info] as WindowManager would, again and again until [ok] (20 s at most). A shared flow keeps nothing
     * for a reader that is not there yet, and the screen's coroutines (compose test v2, a test dispatcher) only run
     * when the test's clock moves: hence a frame and waitForIdle after each sending, not a bare waitUntil.
     */
    private fun publier(quoi: String, info: WindowLayoutInfo, ok: () -> Boolean) {
        val limite = SystemClock.elapsedRealtime() + 20_000L
        while (true) {
            // sent from the main thread, then a frame and the idle wait run what is queued on the test dispatcher (v2)
            compose.runOnUiThread { charniere.overrideWindowLayoutInfo(info) }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            if (runCatching(ok).getOrDefault(false)) return
            if (SystemClock.elapsedRealtime() > limite) {
                val suivi = runCatching { WindowInfoTracker.getOrCreate(ctx)::class.java.name }.getOrElse { it.toString() }
                throw AssertionError(
                    "$quoi : rien après 20 s ; publié : $info ; sonde : $sonde ; reçu avec le cycle de vie : $brut ; sans : $sansCycle ; " +
                        "hors Compose : $horsCompose ; effet : $effet ; lu par rememberHinge : $vu ; suivi de la fenêtre : $suivi ; activité : ${ctx.lifecycle.currentState}",
                )
            }
            SystemClock.sleep(200L)
        }
    }

    /** What the screen receives from WindowManager: [brut] as sent, [vu] as [rememberHinge] reads it. */
    @Volatile private var brut: WindowLayoutInfo? = null

    @Volatile private var vu: Hinge? = null

    /** The same flow read without the lifecycle (collectAsState), and outside Compose: where a sending is lost. */
    @Volatile private var sansCycle: WindowLayoutInfo? = null

    @Volatile private var horsCompose: WindowLayoutInfo? = null

    @Volatile private var sonde = "pas composée"

    @Volatile private var effet = "jamais lancé"

    @Composable
    private fun Sonde() {
        val activite = LocalActivity.current
        if (activite == null) {
            SideEffect { sonde = "LocalActivity nul" }
            return
        }
        val flux = remember(activite) { WindowInfoTracker.getOrCreate(activite).windowLayoutInfo(activite) }
        val info by flux.collectAsStateWithLifecycle(null)
        val simple by flux.collectAsState(null)
        val charniereVue by rememberHinge()
        LaunchedEffect(flux) {
            effet = "lancé"
            flux.collect { effet = "reçu : $it" }
        }
        val proprietaire = LocalLifecycleOwner.current
        // read here, during the composition, so a new value composes the probe again (a read inside
        // SideEffect is not followed, which hid every sending at first)
        val recu = info
        val recuSimple = simple
        val lu = charniereVue
        SideEffect {
            // read after the composition, not during it
            sonde = "composée, cycle ${proprietaire.lifecycle.currentState}"
            brut = recu
            sansCycle = recuSimple
            vu = lu
        }
    }

    /** The app's real root drawn as on a window [dp] wide: a smaller density on the same pixels. */
    private fun racineLarge(theme: String, dp: Float) {
        val telephone = ctx.resources.displayMetrics.widthPixels / ctx.resources.displayMetrics.density
        val echelle = (telephone / dp).coerceAtMost(1f)
        montrer(theme) {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density * echelle, d.fontScale)) { Root(vm) }
        }
    }

    private fun pageDuTiroir(nom: String) = compose.onNode(hasText(nom) and isSelectable() and hasAnyAncestor(hasTestTag("tiroir")))

    @Test
    fun ge4TiroirPermanentAuDelaDe1200dp() {
        // a large tablet in portrait (1 000 dp): still the rail
        racineLarge("light", 1_000f)
        // the rail stands upright at the window's side; the bottom bar, same tag, would lie flat
        attendre("rail à 1 000 dp") { present("navigation") && bords("navigation").let { it.height > it.width } }
        assertFalse("pas de tiroir à 1 000 dp", present("tiroir"))
        listOf("light" to "clair", "dark" to "sombre").forEach { (theme, nom) ->
            racineLarge(theme, 1_300f)
            attendre("tiroir à 1 300 dp ($nom)") { present("tiroir") }
            // the bar's pages, in its order, then « Plus »: the same places as the bar and the rail
            val s = vm.settings.value
            Tabs.bar(s.tabOrder, s.barSize).forEach { id -> pageDuTiroir(ctx.getString(Tabs.labelRes(id))).assertExists() }
            compose.onAllNodes(hasText(ctx.getString(R.string.ux_pagebar_plus)) and hasAnyAncestor(hasTestTag("tiroir")))
                .onFirst().assertExists()
            capturer("tiroir-permanent-$nom")
        }
        // a page opened from the drawer is selected there
        val torrents = ctx.getString(Tabs.labelRes(Tabs.TORRENTS))
        pageDuTiroir(torrents).performClick()
        attendre("Torrents choisi dans le tiroir") {
            compose.onAllNodes(hasText(torrents) and isSelected() and hasAnyAncestor(hasTestTag("tiroir"))).fetchSemanticsNodes().isNotEmpty()
        }
        // « Plus » opens the panel of the other pages
        compose.onAllNodes(hasText(ctx.getString(R.string.ux_pagebar_plus)) and hasAnyAncestor(hasTestTag("tiroir"))).onFirst().performClick()
        attendre("panneau « Plus »") { compose.onAllNodes(hasText(ctx.getString(R.string.ux_pagebar_autres_pages))).fetchSemanticsNodes().isNotEmpty() }
    }
}
