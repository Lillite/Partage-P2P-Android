package fr.lillite.partage

import android.app.ApplicationExitInfo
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
}
