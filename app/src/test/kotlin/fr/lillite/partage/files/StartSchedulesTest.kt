package fr.lillite.partage.files

import fr.lillite.partage.core.EngineStatus
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.TransferEngine
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CF-48 : un démarrage programmé attend que son réseau soit lancé et sa liste lue, au lieu d'être oublié. */
class StartSchedulesTest {
    private class Engine : TransferEngine {
        override val network = NetworkId.BITTORRENT
        override val status = MutableStateFlow(EngineStatus(false, ""))
        override val transfers = MutableStateFlow(emptyList<TransferInfo>())
        val resumed = mutableListOf<String>()
        var refuses = false

        override fun start() = Unit
        override fun stop() = Unit
        override fun accepts(link: ParsedLink) = false
        override suspend fun add(link: ParsedLink): String = error("sans objet")
        override fun pause(id: String) = Unit
        override fun resume(id: String) {
            check(!refuses) { "pas encore" }
            resumed += id
        }
        override fun remove(id: String, deleteFiles: Boolean) = Unit
    }

    @Test fun waitsForItsNetworkAndItsList() {
        val e = Engine()
        val s = StartSchedules.Schedule(NetworkId.BITTORRENT, "a", "essai")
        assertFalse("réseau arrêté", StartSchedules.started(s, listOf(e)))
        e.status.value = EngineStatus(true, "")
        assertFalse("liste pas encore lue", StartSchedules.started(s, listOf(e)))
        e.transfers.value = listOf(TransferInfo("a", NetworkId.BITTORRENT, "essai", TransferState.PAUSED, 1, 0, 0, 0, 0, 0, null))
        e.refuses = true
        assertFalse("refusé pour l'instant", StartSchedules.started(s, listOf(e)))
        e.refuses = false
        assertTrue(StartSchedules.started(s, listOf(e)))
        assertEquals(listOf("a"), e.resumed)
    }

    /** A transfer deleted takes its start with it; one not read yet after a launch does not. */
    @Test fun aDeletedTransferTakesItsStartWithIt() {
        val e = Engine()
        val s = StartSchedules.Schedule(NetworkId.BITTORRENT, "a", "essai")
        val missing = HashMap<StartSchedules.Schedule, Long>()
        fun gone(minute: Int) = StartSchedules.gone(listOf(s), listOf(e), missing, minute * 60_000L)
        assertEquals(emptySet<StartSchedules.Schedule>(), gone(0))
        assertEquals("réseau arrêté : rien à dire", emptySet<StartSchedules.Schedule>(), gone(60))
        e.status.value = EngineStatus(true, "")
        assertEquals(emptySet<StartSchedules.Schedule>(), gone(61))
        assertEquals(emptySet<StartSchedules.Schedule>(), gone(70))
        assertEquals(setOf(s), gone(71))
    }
}
