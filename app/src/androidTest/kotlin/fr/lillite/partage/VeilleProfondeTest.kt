package fr.lillite.partage

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * PF-G4 : en veille profonde (Doze forcée par « dumpsys deviceidle force-idle », débranché), le
 * service de transfert reste en marche et les moteurs restent démarrés.
 */
@RunWith(AndroidJUnit4::class)
class VeilleProfondeTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(FilsAuEchec())
        .around(compose)

    private val instr get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instr.targetContext.applicationContext as PartageApp

    private fun shell(cmd: String): String =
        instr.uiAutomation.executeShellCommand(cmd).use { fd -> String(java.io.FileInputStream(fd.fileDescriptor).readBytes()) }

    private fun attendre(ms: Long, ok: () -> Boolean): Boolean {
        val fin = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < fin) {
            if (ok()) return true
            Thread.sleep(200)
        }
        return ok()
    }

    @After
    fun retour() {
        shell("dumpsys deviceidle unforce")
        shell("dumpsys battery reset")
    }

    @Test
    fun leServiceSurvitALaVeilleProfonde() {
        TransferService.start(app)
        assertTrue("service lancé", attendre(30_000) { TransferService.running && app.engines.started })
        shell("dumpsys battery unplug")
        shell("dumpsys deviceidle enable deep")
        val etat = shell("dumpsys deviceidle force-idle deep")
        android.util.Log.i("PartageEssai", "Essai : veille profonde forcée : ${etat.trim()}")
        assertTrue("veille profonde non atteinte : $etat", shell("dumpsys deviceidle get deep").trim() == "IDLE")
        val tours = TransferService.TURNS.get()
        // Écran allumé, la boucle tourne toutes les 2 s ; éteint et sans transfert, une fois par minute.
        val allume = app.getSystemService(android.os.PowerManager::class.java).isInteractive
        val (duree, attendus) = if (allume) 20_000L to 3 else 65_000L to 1
        // En veille profonde : rien ne s'arrête, et la boucle du service continue de tourner
        val fin = System.currentTimeMillis() + duree
        while (System.currentTimeMillis() < fin) {
            assertTrue("service arrêté pendant la veille profonde", TransferService.running)
            assertTrue("moteurs arrêtés pendant la veille profonde", app.engines.started)
            Thread.sleep(500)
        }
        assertTrue("boucle du service arrêtée en veille profonde (${TransferService.TURNS.get() - tours} tours)", TransferService.TURNS.get() - tours >= attendus)
        android.util.Log.i("PartageEssai", "Essai : veille profonde RÉUSSI (service et moteurs en marche)")
    }
}
