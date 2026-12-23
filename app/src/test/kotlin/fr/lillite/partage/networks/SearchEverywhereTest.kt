package fr.lillite.partage.networks

import fr.lillite.partage.EmuleSettings
import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-41: « Chercher partout », one switch for every safe source; each keeps its own. */
class SearchEverywhereTest {
    private val fields = (UserSettings::class.java.declaredFields + EmuleSettings::class.java.declaredFields + BtSettings::class.java.declaredFields)
        .map { it.name }.toSet()

    @Test fun rs41EveryKeyIsARealSettingAndNoneIsLeftOutOnPurpose() {
        SearchEverywhere.KEYS.forEach { assertTrue(it, it in fields) }
        SearchEverywhere.LEFT_OUT.forEach { assertTrue(it, it in fields) }
        assertTrue(SearchEverywhere.KEYS.intersect(SearchEverywhere.LEFT_OUT.toSet()).isEmpty())
        // the measured exception (RS-74) and the data plan stay the user's
        assertFalse("kadHarvest" in SearchEverywhere.KEYS)
        assertFalse("dhtIndexerOnMobile" in SearchEverywhere.KEYS)
    }

    @Test fun rs41OnFromTheStartWhateverTheProfile() {
        BtProfile.entries.forEach { p ->
            val bt = SearchEverywhere.firstLaunch(BtSettings.preset(p))
            assertTrue(p.name, SearchEverywhere.isOn(UserSettings(bt = bt), bt))
            // the profile's other choices stay
            assertEquals(p.name, BtSettings.preset(p).dhtIndexerOnMobile, bt.dhtIndexerOnMobile)
            assertEquals(p.name, BtSettings.preset(p).connectionsLimit, bt.connectionsLimit)
        }
    }

    @Test fun rs41OnTurnsEverySourceOnAndOffPutsBackWhatWasBefore() {
        val bt = BtSettings.preset(BtProfile.BALANCED).copy(trackerFullScrape = false)
        val s = UserSettings(bt = bt, peertube = false, emule = EmuleSettings(serverHarvest = false))
        assertEquals(setOf("dhtIndexer", "trackerFullScrape", "peertube", "serverHarvest"), SearchEverywhere.off(s, bt).toSet())
        val on = SearchEverywhere.turnOn(s, bt)
        assertTrue(SearchEverywhere.isOn(on, on.bt!!))
        assertTrue(on.bt!!.dhtIndexer && on.peertube && on.emule.serverHarvest)
        val back = SearchEverywhere.turnOff(on, on.bt!!)
        assertEquals(SearchEverywhere.off(s, bt).toSet(), SearchEverywhere.off(back, back.bt!!).toSet())
        assertTrue(back.everywhereBefore.isEmpty())
        // what was on before stays on
        assertTrue(back.bt!!.dhtScrape && back.internetArchive && back.liveSearch)
    }

    @Test fun rs41OffWithNothingRememberedKeepsTheNetworksDiscovery() {
        val bt = SearchEverywhere.firstLaunch(BtSettings.preset(BtProfile.MAX_SPEED))
        val off = SearchEverywhere.turnOff(UserSettings(bt = bt), bt)
        val b = off.bt!!
        assertTrue(b.dht && b.pex && b.lsd && off.emule.sourceExchange)
        assertFalse(b.dhtIndexer || b.trackerFullScrape || off.peertube || off.liveSearch)
        assertEquals("ecran", off.fluxLiveMode)
        assertEquals(SearchEverywhere.KEYS.size - SearchEverywhere.BASE.size, SearchEverywhere.off(off, b).size)
    }

    @Test fun rs41EachSourceKeepsItsOwnSwitch() {
        val bt = SearchEverywhere.firstLaunch(BtSettings.preset(BtProfile.MAX_SPEED))
        val one = UserSettings(bt = bt.copy(dhtNames = false))
        assertFalse(SearchEverywhere.isOn(one, one.bt!!))
        assertEquals(listOf("dhtNames"), SearchEverywhere.off(one, one.bt!!))
        // a second turn on does not forget what the first remembered
        val first = SearchEverywhere.turnOn(one, one.bt!!)
        val again = SearchEverywhere.turnOn(first.copy(bt = first.bt!!.copy(dhtScrape = false)), first.bt!!.copy(dhtScrape = false))
        assertEquals(setOf("dhtNames", "dhtScrape"), again.everywhereBefore)
    }
}
