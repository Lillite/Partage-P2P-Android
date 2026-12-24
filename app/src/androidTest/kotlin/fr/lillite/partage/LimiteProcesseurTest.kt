package fr.lillite.partage

import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.cpu.CpuLimitMode
import fr.lillite.partage.core.cpu.CpuLimitSettings
import fr.lillite.partage.core.cpu.CpuStep
import fr.lillite.partage.core.cpu.Heat
import fr.lillite.partage.ed2k.Ed2kHasher
import fr.lillite.partage.ui.CpuLimitDialog
import fr.lillite.partage.ui.DisplayTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * PF-I10 : la limite du processeur sur un vrai Android. La chaleur est simulée par le service
 * thermique d'Android (cmd thermalservice override-status), puis le téléphone « refroidit ».
 * PF-I6 : les réglages restent identiques avant, pendant et après ; PF-I7 : aucun transfert ne
 * disparaît ; PF-I8 : l'Accueil le dit, captures claire et sombre.
 */
@RunWith(AndroidJUnit4::class)
class LimiteProcesseurTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(FilsAuEchec())
        .around(compose)

    private val instr get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instr.targetContext.applicationContext as PartageApp

    private fun shell(cmd: String) {
        instr.uiAutomation.executeShellCommand(cmd).use { fd -> java.io.FileInputStream(fd.fileDescriptor).readBytes() }
    }

    /** [fenetre] : la fenêtre de dialogue (sa racine est la dernière), sinon l'écran de l'appli. */
    private fun capturer(nom: String, fenetre: Boolean = false) {
        compose.waitForIdle()
        val racines = compose.onAllNodes(isRoot())
        val image = (if (fenetre) racines.onLast() else racines.onFirst()).captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @After fun froid() {
        app.engines.cpu.heatSource = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) shell("cmd thermalservice reset")
        app.engines.cpuTick(force = true)
    }

    private fun accueil() {
        compose.onNode(hasText("Accueil") and isSelectable() and hasAnyAncestor(hasTestTag("navigation"))).performClick()
        compose.waitForIdle()
    }

    /** Écrit dans le journal du job (tests-emulateur.sh relève l'étiquette « PartageEssai » du logcat). */
    private fun noter(texte: String) {
        Log.i(ETIQUETTE, "LimiteProcesseurTest (API ${Build.VERSION.SDK_INT}) : $texte")
    }

    /**
     * La chaleur pour l'essai : celle d'Android, simulée par `cmd thermalservice override-status`,
     * quand elle répond (Android 10+, machine froide, état appliqué) ; sinon une chaleur posée par
     * le test, pour que l'essai tourne toujours. Rend la façon retenue, écrite dans le journal.
     */
    private fun chauffer(statut: Int): String {
        if (reel) {
            shell("cmd thermalservice override-status $statut")
            val lu = app.engines.cpu.heat()
            if (lu.status == statut) {
                // l'état thermique simulé, lu d'Android par l'appli ; la marge (non simulable, celle
                // de la machine de la CI, souvent tiède) et la batterie sont laissées de côté
                app.engines.cpu.heatSource = { Heat(status = lu.status) }
                return "état thermique d'Android simulé et lu par l'appli (état $statut ; marge de la machine ignorée : ${lu.headroom})"
            }
            reel = false
            noter("état thermique d'Android non utilisable (état $statut demandé, lu : $lu) : chaleur posée par le test")
        }
        app.engines.cpu.heatSource = { Heat(status = statut) }
        return "chaleur posée par le test (état $statut)"
    }

    /** La chaleur d'Android sert tant qu'elle répond (Android 10+) ; ensuite, celle du test jusqu'au bout. */
    private var reel = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    @Test
    fun chauffeSimuleePuisRetourAuFroid() {
        try {
            essaiDeChauffe()
        } catch (e: Throwable) {
            noter("ÉCHEC · ${e.javaClass.simpleName} : ${e.message}")
            throw e
        }
    }

    private fun essaiDeChauffe() {
        // départ froid, quelle que soit la machine : la chaleur d'Android si elle est froide, sinon posée par le test
        val depart = chauffer(0)
        app.prefs.update { it.copy(cpuLimit = CpuLimitSettings(CpuLimitMode.AUTO)) }
        app.engines.cpuTick(force = true)
        assertEquals("froid ($depart)", CpuStep.NONE, app.engines.cpu.state.value.step)
        val reglages = app.prefs.settings.value

        // les réglages que les paliers touchent (débits, connexions, hachage, recherches) : jamais réécrits
        fun touches() = Triple(app.prefs.settings.value.bt, app.prefs.settings.value.emule, app.prefs.settings.value.cpuLimit)
        val avant = touches()
        val transferts = app.engines.transfers.value.map { it.network to it.id }
        accueil()

        val chauffe = chauffer(Heat.STATUS_SEVERE)
        app.engines.cpuTick(force = true)
        val chaud = app.engines.cpu.state.value
        assertTrue("palier ${chaud.step} ($chauffe)", chaud.step.level >= CpuStep.HASHING.level)
        assertTrue(chaud.becauseHot)
        assertTrue("le hachage de fond eMule attend", Ed2kHasher.sharingPaused())
        assertEquals("PF-I6 : réglages intacts pendant", avant, touches())
        assertEquals("PF-I7 : transferts intacts", transferts, app.engines.transfers.value.map { it.network to it.id })
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("cpu-limite-accueil")).fetchSemanticsNodes().isNotEmpty() }
        app.prefs.update { it.copy(theme = "light") }
        capturer("limite-processeur-accueil-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("limite-processeur-accueil-sombre")
        app.prefs.update { it.copy(theme = reglages.theme) }

        val retour = chauffer(0) // refroidi
        app.engines.cpuTick(force = true)
        assertEquals("refroidi ($retour)", CpuStep.NONE, app.engines.cpu.state.value.step)
        assertFalse(Ed2kHasher.sharingPaused())
        assertEquals("PF-I6 : réglages intacts après", avant, touches())
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("cpu-limite-accueil")).fetchSemanticsNodes().isEmpty() }
        noter("RÉUSSI · chauffe : $chauffe · palier ${chaud.step.level}/${CpuStep.MAX.level} · retour au froid : $retour")
    }

    /** PF-I1 : la fenêtre des réglages, claire et sombre, avec le taux visible. */
    @Test
    fun fenetreDesReglages() {
        // read once, outside composition
        val affichage = app.prefs.settings.value.display
        val etat = app.engines.cpu.state.value
        for (mode in listOf("light", "dark")) {
            compose.activity.runOnUiThread {
                compose.activity.setContent {
                    DisplayTheme(mode, false, affichage) {
                        CpuLimitDialog(CpuLimitSettings(CpuLimitMode.ALWAYS, 30), etat, {}) {}
                    }
                }
            }
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("cpu-taux"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            capturer("limite-processeur-reglage-" + if (mode == "light") "clair" else "sombre", fenetre = true)
        }
    }

    private companion object {
        const val ETIQUETTE = "PartageEssai"
    }
}
