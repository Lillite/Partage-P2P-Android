package fr.lillite.partage

import android.app.ApplicationExitInfo
import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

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
        // le disque est plein à la 2e : la 1re ne revient pas, les autres attendent le lancement suivant
        assertFalse(CrashReports.eachOnce(listOf(1, 2, 3), seen = { vues += it }) { if (it == 2) error("disque plein") })
        assertEquals("un rapport déjà écrit revenait à chaque lancement", listOf(1), vues)
        assertTrue(CrashReports.eachOnce(listOf(2, 3), seen = { vues += it }) {})
        assertEquals(listOf(1, 2, 3), vues)
    }

    @Test fun deuxRapportsDeLaMemeSecondeSontGardes() {
        val dir = Files.createTempDirectory("rapports").toFile()
        try {
            val un = CrashReports.freeName(dir, "20261226-141737-natif").apply { writeText("un") }
            val deux = CrashReports.freeName(dir, "20261226-141737-natif").apply { writeText("deux") }
            assertEquals("un", un.readText())
            assertEquals("deux", deux.readText())
            assertTrue(deux.name.endsWith(".txt"))
        } finally {
            dir.deleteTree()
        }
    }
}
