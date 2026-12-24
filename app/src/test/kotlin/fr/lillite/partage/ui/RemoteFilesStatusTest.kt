package fr.lillite.partage.ui

import fr.lillite.partage.ed2k.RemoteFile
import fr.lillite.partage.ed2k.RemoteFiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Cahier VF-13 et VF-14 : la ligne d'état de la fenêtre « Fichiers de… ». */
class RemoteFilesStatusTest {
    private val now = 1_000_000_000L

    // lot L3: the line is read from the strings files; the test checks the French one
    @Before fun french() = fr.lillite.partage.i18n.SourceTexts.useFrench()

    @After fun done() {
        fr.lillite.partage.i18n.AppText.forTests = null
    }

    @Test fun theStepAndTheTimeShowWhileItWaits() {
        val b = RemoteFiles("k", "A", RemoteFiles.State.ASKING, askedAt = now - 12_000)
        assertEquals("Demande en cours : connexion au client depuis 12 s", remoteFilesStatus(b, now))
        assertEquals("Demande en cours : demande envoyée, en attente de sa réponse depuis 12 s", remoteFilesStatus(b.copy(phase = RemoteFiles.Phase.ASKED), now))
    }

    @Test fun aListFromMemoryShowsItsAge() {
        val b = RemoteFiles("k", "A", RemoteFiles.State.ASKING, listOf(RemoteFile("a", 1, "0".repeat(32))), askedAt = now - 2_000, receivedAt = now - 5 * 60_000, refreshing = true)
        assertEquals("1 fichier(s) (liste reçue il y a 5 min). Mise à jour en cours : connexion au client depuis 2 s", remoteFilesStatus(b, now))
    }

    @Test fun theEndStates() {
        assertEquals("3 fichier(s)", remoteFilesStatus(RemoteFiles("k", "A", RemoteFiles.State.DONE, List(3) { RemoteFile("$it", 1, "0".repeat(32)) }), now))
        assertEquals("Refusé par le client : il ne montre pas sa liste", remoteFilesStatus(RemoteFiles("k", "A", RemoteFiles.State.DENIED), now))
        assertEquals("Échec de la demande", remoteFilesStatus(RemoteFiles("k", "A", RemoteFiles.State.FAILED, reason = "eMule arrêté"), now))
        assertEquals("Client injoignable", remoteFilesStatus(RemoteFiles("k", "A", RemoteFiles.State.FAILED, reason = "Client injoignable : connexion non établie en 30 s"), now))
        assertEquals("Client injoignable", remoteFilesStatus(RemoteFiles("k", "A", RemoteFiles.State.FAILED, reason = fr.lillite.partage.ed2k.Community.LOW_ID_UNREACHABLE), now))
    }
}
