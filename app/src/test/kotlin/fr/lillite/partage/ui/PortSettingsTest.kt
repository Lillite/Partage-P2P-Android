package fr.lillite.partage.ui

import fr.lillite.partage.EmuleSettings
import fr.lillite.partage.EmuleSettingsCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** CX-31, CX-33, CX-34 and CX-41: the port and socket settings of Réglages › eMule › Connexion. */
class PortSettingsTest {
    // the labels are read from res/values (lot L3): the JVM test reads their French
    @Before fun french() = fr.lillite.partage.i18n.SourceTexts.useFrench()

    @After fun done() {
        fr.lillite.partage.i18n.AppText.forTests = null
    }

    /** Factory values: every method on, a 2 h lease, the 10-minute check on (maximum by default). */
    @Test fun factoryValuesAreTheMaximum() {
        val e = EmuleSettings()
        assertTrue(e.mapPcp && e.mapNatPmp && e.mapUpnp && e.portCheck && e.portConflictMove)
        assertEquals(120, e.portLeaseMinutes)
        assertEquals("PCP · NAT-PMP · UPnP", mapMethodsLabel(e))
        assertEquals("2 h", leaseLabel(e.portLeaseMinutes))
        for (k in listOf("mapPcp", "mapNatPmp", "mapUpnp", "portLeaseMinutes", "portCheck", "portConflictMove")) {
            assertEquals(k, EmuleSettingsCatalog.Kind.TECHNICAL, EmuleSettingsCatalog.entry(k)?.kind)
        }
        assertEquals(3, EmuleSettingsCatalog.forScreen("Méthodes d'ouverture").size)
    }

    /** The method button goes through every non-empty set and comes back; never « none ». */
    @Test fun methodButtonCyclesEverySet() {
        var e = EmuleSettings()
        val seen = mutableSetOf<Triple<Boolean, Boolean, Boolean>>()
        repeat(7) {
            e = nextMapMethods(e)
            val t = Triple(e.mapPcp, e.mapNatPmp, e.mapUpnp)
            assertTrue("jamais aucune méthode", t.first || t.second || t.third)
            seen += t
        }
        assertEquals(7, seen.size)
        assertEquals(Triple(true, true, true), Triple(e.mapPcp, e.mapNatPmp, e.mapUpnp))
        // a set the button does not know (all off, from a restored backup) goes back to all
        val none = nextMapMethods(EmuleSettings(mapPcp = false, mapNatPmp = false, mapUpnp = false))
        assertTrue(none.mapPcp && none.mapNatPmp && none.mapUpnp)
    }

    /** CX-41: a taken port moves, keep-alive on, buffers left to the system by default; the buffer button cycles. */
    @Test fun socketSettings() {
        val e = EmuleSettings()
        assertTrue(e.portBusyNext && e.serverKeepAlive)
        assertEquals(0, e.socketBufferKb)
        for (k in listOf("portBusyNext", "serverKeepAlive", "socketBufferKb")) {
            assertEquals(k, EmuleSettingsCatalog.Kind.TECHNICAL, EmuleSettingsCatalog.entry(k)?.kind)
        }
        assertEquals(listOf(0, 256, 512, 1024, 2048, 4096), BUFFER_CHOICES_KB)
        assertEquals("Système (réglé par Android)", bufferLabel(0))
        assertEquals("512 Kio", bufferLabel(512))
        assertEquals("4 Mio", bufferLabel(4096))
    }

    /** The lease button goes up through 30 min … 24 h, then back to 30 min. */
    @Test fun leaseChoices() {
        assertEquals(listOf(30, 60, 120, 240, 720, 1440), LEASE_CHOICES)
        assertEquals("30 min", leaseLabel(30))
        assertEquals("24 h", leaseLabel(1440))
    }
}
