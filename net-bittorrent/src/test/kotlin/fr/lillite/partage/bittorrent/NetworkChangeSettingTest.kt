package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.net.NetworkMove
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** CX-65: what the engine is told of a change of network (patch 0026). */
class NetworkChangeSettingTest {
    private fun move(vararg a: String, v4: Boolean = true, v6: Boolean = true) =
        NetworkMove.Move(a.map { InetAddress.getByName(it) }.toSet(), v4, v6, 30)

    @Test fun theEngineKnowsTheSetting() = assertTrue(NetworkChangeSetting.known)

    @Test fun addressesAndFamilies() {
        assertEquals("7 30 46 10.1.2.3 127.0.0.1 ::1", NetworkChangeSetting.value(move("10.1.2.3"), 7))
        assertEquals("8 30 6 10.1.2.3 127.0.0.1 ::1", NetworkChangeSetting.value(move("10.1.2.3", v4 = false), 8))
        assertEquals("nobody is cut when the addresses are unknown", "9 30 46", NetworkChangeSetting.value(move().copy(trusted = null), 9))
        assertEquals("no address kept", "9 30 46 127.0.0.1 ::1", NetworkChangeSetting.value(move(), 9))
    }
}
