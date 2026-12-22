package fr.lillite.partage

import android.os.StrictMode
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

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
    fun aucunAccesDisqueNiReseauDeLAppliSurLeFilPrincipal() {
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
        try {
            repeat(2) {
                for (nom in listOf("Accueil", "Flux", "Torrents", "eMule", "Plus", "Accueil")) {
                    onglet(nom).performClick()
                    compose.waitForIdle()
                    if (nom == "Plus") instr.waitForIdleSync()
                }
                compose.onAllNodes(hasText("Recherche de fichiers")).onFirst().performClick()
                compose.waitForIdle()
                onglet("Accueil").performClick()
                compose.waitForIdle()
            }
            Thread.sleep(1_000) // the listener runs on its own thread
        } finally {
            instr.runOnMainSync { avant?.let { StrictMode.setThreadPolicy(it) } }
            exec.shutdown()
        }
        val liste = points.entries.sortedByDescending { it.value }.map { "${it.value} × ${it.key}" }
        assertEquals("accès disque ou réseau de l'appli sur le fil principal : " + liste.joinToString(" ; "), emptyList<String>(), liste)
    }
}
