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
        // RS-26: the DHT count added 1 point at its bench; RS-27 (public trackers) is turned on
        assertFalse("countSearchSourcesDht" in SearchEverywhere.KEYS)
        assertTrue("countSearchSources" in SearchEverywhere.KEYS)
        assertFalse("dhtIndexerOnMobile" in SearchEverywhere.KEYS)
    }

    @Test fun rs41OnFromTheStartWhateverTheProfile() {
        BtProfile.entries.forEach { p ->
            val preset = BtSettings.preset(p)
            val first = SearchEverywhere.firstLaunch(UserSettings(), preset)
            val bt = first.bt!!
            assertTrue(p.name, SearchEverywhere.isOn(first, bt))
            // the profile's other choices stay
            assertEquals(p.name, preset.dhtIndexerOnMobile, bt.dhtIndexerOnMobile)
            assertEquals(p.name, preset.connectionsLimit, bt.connectionsLimit)
            // turned off, a profile that had sources off gets them back, the default sources stay on
            // (a profile with all on remembers nothing: off is then the extras off, see below)
            val before = SearchEverywhere.off(UserSettings(bt = preset), preset)
            if (before.isNotEmpty()) {
                val off = SearchEverywhere.turnOff(first, bt)
                assertEquals(p.name, before, SearchEverywhere.off(off, off.bt!!))
                assertTrue(p.name, off.liveSearch && off.peertube && off.bt!!.dhtScrape)
            }
        }
    }

    @Test fun rs41OnlyANewInstallGetsItAtFirstLaunch() {
        assertTrue(fr.lillite.partage.freshSettings().everywherePending)
        // settings saved before, imported or reset: their own sources stay
        assertFalse(UserSettings().everywherePending)
    }

    @Test fun rs41TheFluxComesBackToItsOwnValue() {
        val bt = SearchEverywhere.firstLaunch(UserSettings(), BtSettings.preset(BtProfile.MAX_SPEED)).bt!!
        val coupe = UserSettings(bt = bt, fluxLiveMode = "coupe")
        val on = SearchEverywhere.turnOn(coupe, bt)
        assertEquals("continu", on.fluxLiveMode)
        assertEquals("coupe", SearchEverywhere.turnOff(on, on.bt!!).fluxLiveMode)
        // an unknown old value reads as continuous, as the Flux reads it: on, untouched
        val old = UserSettings(bt = bt, fluxLiveMode = "ancien")
        assertTrue(SearchEverywhere.isOn(old, bt))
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
        // everything turned on by hand: nothing remembered
        val bt = SearchEverywhere.firstLaunch(UserSettings(), BtSettings.preset(BtProfile.MAX_SPEED)).bt!!
        val off = SearchEverywhere.turnOff(UserSettings(bt = bt), bt)
        val b = off.bt!!
        assertTrue(b.dht && b.pex && b.lsd && off.emule.sourceExchange)
        assertFalse(b.dhtIndexer || b.trackerFullScrape || off.peertube || off.liveSearch)
        assertEquals("ecran", off.fluxLiveMode)
        assertEquals(SearchEverywhere.KEYS.size - SearchEverywhere.BASE.size, SearchEverywhere.off(off, b).size)
    }

    @Test fun rs41EachSourceKeepsItsOwnSwitch() {
        val bt = SearchEverywhere.firstLaunch(UserSettings(), BtSettings.preset(BtProfile.MAX_SPEED)).bt!!
        val one = UserSettings(bt = bt.copy(dhtNames = false))
        assertFalse(SearchEverywhere.isOn(one, one.bt!!))
        assertEquals(listOf("dhtNames"), SearchEverywhere.off(one, one.bt!!))
        // a second turn on does not forget what the first remembered
        val first = SearchEverywhere.turnOn(one, one.bt!!)
        val again = SearchEverywhere.turnOn(first.copy(bt = first.bt!!.copy(dhtScrape = false)), first.bt!!.copy(dhtScrape = false))
        assertEquals(setOf("dhtNames", "dhtScrape"), again.everywhereBefore)
    }
}
