package fr.lillite.partage.webui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** L'annonce de la télécommande sur le réseau local, quand le port change et qu'Android répond en retard sur l'ancienne. */
class AnnounceStateTest {
    private val state = AnnounceState()

    @Test
    fun uneReponseTardiveSurLAncienneAnnonceNeChangeRien() {
        state.begin("port 8080")
        state.accepted("port 8080", "Partage P2P")
        state.begin("port 8081")
        assertTrue(state.waiting)
        state.accepted("port 8081", "Partage P2P (2)")
        state.gone("port 8080")
        assertFalse(state.refused("port 8080", "code 3"))
        state.accepted("port 8080", "Partage P2P")
        assertEquals("Partage P2P (2)", state.name.value)
        assertNull(state.problem)
        assertFalse(state.waiting)
    }

    @Test
    fun lAnnonceCouranteSuitLesReponsesDAndroid() {
        state.begin("a")
        assertTrue(state.refused("a", "code 3"))
        assertEquals("code 3", state.problem)
        assertFalse(state.waiting)
        state.begin("b")
        assertNull(state.problem)
        state.accepted("b", "Partage P2P")
        state.gone("b")
        assertNull(state.name.value)
        state.end()
        state.accepted("b", "Partage P2P")
        assertNull("arrêtée, elle le reste", state.name.value)
    }
}
