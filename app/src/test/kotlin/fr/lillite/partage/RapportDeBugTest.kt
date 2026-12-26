package fr.lillite.partage

import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JR-34 : seul un vrai bug propose d'envoyer un rapport. Un SIGKILL vient toujours de l'extérieur
 * (arrêt forcé, gestionnaire de batterie, Macrobenchmark des robots) : la fenêtre « l'appli s'est
 * arrêtée à cause d'un bug » cachait la barre pendant les mesures (PR 142) et trompait l'utilisateur.
 */
class RapportDeBugTest {
    @Test fun unSigkillNEstPasUnBug() {
        assertFalse(CrashReports.isBug(ApplicationExitInfo.REASON_SIGNALED, 9))
        assertFalse(CrashReports.isBug(ApplicationExitInfo.REASON_USER_REQUESTED, 0))
    }

    @Test fun lesVraisPlantagesRestentDesBugs() {
        assertTrue(CrashReports.isBug(ApplicationExitInfo.REASON_SIGNALED, 11)) // SIGSEGV relancé par une bibliothèque
        assertTrue(CrashReports.isBug(ApplicationExitInfo.REASON_SIGNALED, 7)) // SIGBUS
        assertTrue(CrashReports.isBug(ApplicationExitInfo.REASON_SIGNALED, 6)) // SIGABRT
        assertTrue(CrashReports.isBug(ApplicationExitInfo.REASON_CRASH_NATIVE, 0))
        assertTrue(CrashReports.isBug(ApplicationExitInfo.REASON_ANR, 0))
    }

    @Test fun laFinDuRouteurI2pNEstNiUnPlantageNiUnArretExterieur() {
        val appli = "fr.lillite.partage"
        // I2pService arrête son propre processus par un SIGKILL à chaque arrêt du routeur
        assertTrue(CrashReports.endedItself("$appli:i2p", appli, ApplicationExitInfo.REASON_SIGNALED, 9))
        // un vrai plantage du routeur garde son rapport
        assertFalse(CrashReports.endedItself("$appli:i2p", appli, ApplicationExitInfo.REASON_CRASH_NATIVE, 11))
        assertFalse(CrashReports.endedItself("$appli:i2p", appli, ApplicationExitInfo.REASON_SIGNALED, 11))
        // l'appli elle-même tuée de l'extérieur reste signalée
        assertFalse(CrashReports.endedItself(appli, appli, ApplicationExitInfo.REASON_SIGNALED, 9))
        assertFalse(CrashReports.endedItself(null, appli, ApplicationExitInfo.REASON_SIGNALED, 9))
    }

    @Test fun unRapportGardeSesAutresPartiesQuandLaMemoireManque() {
        val rapport = CrashReports.assemble(listOf({ "signature\n" }, { throw OutOfMemoryError() }, { "actions\n" }))
        assertTrue(rapport.startsWith("signature\n"))
        assertTrue(rapport.contains("partie non lue : OutOfMemoryError"))
        assertTrue(rapport.endsWith("actions\n"))
    }

    @Test fun uneSortieDejaTraiteeNEstJamaisReprise() {
        val vues = ArrayList<Int>()
        val traitees = ArrayList<Int>()
        CrashReports.eachOnce(listOf(1, 2, 3), seen = { vues += it }) {
            if (it == 2) error("trace illisible")
            traitees += it
        }
        assertEquals(listOf(1, 3), traitees)
        assertEquals("un rapport en échec revenait à chaque lancement", listOf(1, 2, 3), vues)
    }
}
