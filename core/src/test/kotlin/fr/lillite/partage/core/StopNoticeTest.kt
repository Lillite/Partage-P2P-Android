package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** DG-62 : « BitTorrent arrêté » n'est écrit que s'il dure, jamais pour l'appli qui démarre. */
class StopNoticeTest {
    private fun told(vararg looks: Pair<String?, Boolean>): List<String> {
        val n = StopNotice()
        return looks.filter { (why, mayPass) -> n.say(why, mayPass) }.mapNotNull { it.first }
    }

    @Test fun aStartIsNotAStop() = assertEquals(emptyList<String>(), told("arrêté" to true, null to false, "arrêté" to true, null to false))

    @Test fun aStopThatLastsIsWrittenOnce() = assertEquals(listOf("arrêté"), told("arrêté" to true, "arrêté" to true, "arrêté" to true))

    @Test fun theOtherReasonsAreWrittenAtOnce() =
        assertEquals(listOf("VPN absent", "réglage", "VPN absent"), told("VPN absent" to false, "VPN absent" to false, "réglage" to false, null to false, "VPN absent" to false))
}
