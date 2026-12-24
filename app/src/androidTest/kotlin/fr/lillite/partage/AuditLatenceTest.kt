package fr.lillite.partage

import android.os.StrictMode
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.lillite.partage.search.cardigann.CardigannCatalog
import fr.lillite.partage.search.cardigann.CardigannDefinition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Témoin de l'audit : une vraie lecture de disque sur le fil principal, depuis un code de
 * l'appli, au début et à la fin du tour. Si StrictMode a été remis à zéro pendant le tour (par
 * exemple par un changement du Journal détaillé), le témoin de fin n'est pas relevé et le test
 * échoue au lieu de passer sans rien vérifier.
 */
internal object TemoinAuditLatence {
    fun debut(f: java.io.File) = f.readBytes().size
    fun fin(f: java.io.File) = f.readBytes().size
}

/**
 * PF-C15 (lot 3), audit de latence : pendant un tour de chaque page de la barre, de la recherche
 * et du bouton « Plus », StrictMode relève sur le fil principal chaque lecture ou écriture de
 * disque et chaque accès réseau qui part du code de l'appli. Le test échoue en nommant chaque
 * point (première ligne de l'appli dans la pile, nombre de fois) : chacun est corrigé à la source.
 * Les violations nées seulement dans le système ou une bibliothèque (aucune ligne de l'appli)
 * ne comptent pas : l'appli n'y peut rien.
 */
@RunWith(AndroidJUnit4::class)
class AuditLatenceTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(FilsAuEchec())
        .around(compose)

    private fun onglet(nom: String) = compose.onNode(hasText(nom) and isSelectable() and hasAnyAncestor(hasTestTag("navigation")))

    @Test
    fun aucunAccesDisqueNiReseauDeLAppliSurLeFilPrincipal() = auditer {
        repeat(2) {
            for (nom in listOf("Accueil", "Flux", "Torrents", "eMule", "Plus", "Accueil")) {
                onglet(nom).performClick()
                compose.waitForIdle()
                if (nom == "Plus") InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            }
            compose.onAllNodes(hasText("Recherche de fichiers")).onFirst().performClick()
            compose.waitForIdle()
            onglet("Accueil").performClick()
            compose.waitForIdle()
        }
    }

    /**
     * PF-C15 (suite) : la fenêtre des réglages d'un site, ouverte d'un toucher, lit la définition
     * du site (un fichier) hors du fil principal, à chaque ouverture.
     */
    @Test
    fun reglagesDUnSiteSansLectureSurLeFilPrincipal() {
        val vm = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val site = CardigannCatalog.BUILTIN.sorted().first()
        auditer {
            repeat(2) {
                compose.runOnUiThread { vm.openSiteSettings(site) }
                try {
                    compose.waitUntil("réglages du site $site affichés", 20_000) { present("reglages-site") }
                } catch (e: ComposeTimeoutException) {
                    // what stood in the way, read off the main thread: the dialog asked for, still reading, or no definition
                    val info = runCatching { vm.siteCatalog.info(site)?.name ?: "aucune (${lectureDirecte(site)})" }.getOrElse { "erreur ${it.javaClass.name} : ${it.message}" }
                    throw AssertionError(
                        "${e.message} ; fenêtre demandée : ${vm.siteSettings.value} ; lecture en cours : ${present("reglages-site-lecture")} ; " +
                            "définition lue par le test : $info ; introuvables : ${vm.siteCatalog.unavailable.value}",
                        e,
                    )
                }
                compose.runOnUiThread { vm.closeSiteSettings() }
                compose.waitForIdle()
            }
        }
    }

    /** The shipped definition read and parsed here, step by step: where it breaks when the catalog finds none. */
    private fun lectureDirecte(site: String): String {
        val texte = runCatching { CardigannCatalog::class.java.getResourceAsStream("/cardigann/$site.yml")?.use { String(it.readBytes(), Charsets.UTF_8) } }
            .getOrElse { return "ressource illisible : $it" } ?: return "ressource absente de l'APK"
        return runCatching { CardigannDefinition.parse(texte) }.fold(
            { "ressource de ${texte.length} caractères, lue ici sans erreur" },
            { e -> "ressource de ${texte.length} caractères, analyse en échec : $e ; " + e.stackTrace.take(8).joinToString(" < ") + (e.cause?.let { " ; cause : $it" } ?: "") },
        )
    }

    private fun present(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun auditer(tour: () -> Unit) {
        val points = ConcurrentHashMap<String, Int>()
        val exec = Executors.newSingleThreadExecutor()
        val instr = InstrumentationRegistry.getInstrumentation()
        var avant: StrictMode.ThreadPolicy? = null
        instr.runOnMainSync {
            avant = StrictMode.getThreadPolicy()
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork()
                    .penaltyListener(exec) { v ->
                        val ligne = v.stackTrace.firstOrNull { it.className.startsWith("fr.lillite.partage") && !it.className.contains("AuditLatenceTest") }
                        if (ligne != null) points.merge("${v.javaClass.simpleName} ${ligne.className}.${ligne.methodName}(${ligne.fileName}:${ligne.lineNumber})", 1, Int::plus)
                    }.build(),
            )
        }
        val temoin = java.io.File(instr.targetContext.cacheDir, "temoin-audit").apply { writeBytes(ByteArray(16)) }
        try {
            instr.runOnMainSync { TemoinAuditLatence.debut(temoin) }
            tour()
            instr.runOnMainSync { TemoinAuditLatence.fin(temoin) }
            // StrictMode hands the violations of the main thread over once it is idle, in order:
            // when the end witness has arrived, every earlier point has too.
            val limite = System.currentTimeMillis() + 10_000
            while (points.keys.none { "TemoinAuditLatence.fin(" in it } && System.currentTimeMillis() < limite) {
                instr.waitForIdleSync()
                Thread.sleep(50)
            }
        } finally {
            instr.runOnMainSync { avant?.let { StrictMode.setThreadPolicy(it) } }
            // every violation already raised is handed to the listener before the executor stops
            exec.shutdown()
            exec.awaitTermination(10, TimeUnit.SECONDS)
            temoin.delete()
        }
        val temoins = points.keys.filter { "TemoinAuditLatence" in it }
        assertTrue("témoin de début non relevé : l'audit ne voit rien ($temoins)", temoins.any { ".debut(" in it })
        assertTrue("témoin de fin non relevé : StrictMode a été remis à zéro pendant le tour ($temoins)", temoins.any { ".fin(" in it })
        temoins.forEach { points.remove(it) }
        val liste = points.entries.sortedByDescending { it.value }.map { "${it.value} × ${it.key}" }
        assertEquals("accès disque ou réseau de l'appli sur le fil principal : " + liste.joinToString(" ; "), emptyList<String>(), liste)
    }
}
