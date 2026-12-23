package fr.lillite.partage.networks

import fr.lillite.partage.EmuleSettings
import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.BtSettings

/**
 * RS-41: « Chercher partout », one switch for every safe source of files: the DHT and its exchanges,
 * the torrents index and all that feeds it, the scrapes, eMule's source exchange, local index and
 * server harvest, the live search, Internet Archive, PeerTube, the Flux read in the background.
 * Each source keeps its own switch: this one only turns them all on at once. Turned off, each goes
 * back to what it was before; when nothing was remembered (on from the start), the extra sources go
 * off and the networks' own discovery (DHT, PEX, LSD, source exchange) stays.
 *
 * Left out on purpose ([LEFT_OUT]): what costs the data plan (the « on mobile data » switches, the
 * user's choice), what a bench showed gains under 10 % (Kad harvest, RS-74), the account sites
 * (private), and the network selector of the search screen.
 */
object SearchEverywhere {

    private class Item(val key: String, val base: Boolean, val get: (UserSettings, BtSettings) -> Boolean, val set: (UserSettings, BtSettings, Boolean) -> Pair<UserSettings, BtSettings>)

    private fun bt(key: String, base: Boolean = false, get: (BtSettings) -> Boolean, set: (BtSettings, Boolean) -> BtSettings) =
        Item(key, base, { _, b -> get(b) }, { s, b, v -> s to set(b, v) })

    private fun emule(key: String, base: Boolean = false, get: (EmuleSettings) -> Boolean, set: (EmuleSettings, Boolean) -> EmuleSettings) =
        Item(key, base, { s, _ -> get(s.emule) }, { s, b, v -> s.copy(emule = set(s.emule, v)) to b })

    private fun app(key: String, get: (UserSettings) -> Boolean, set: (UserSettings, Boolean) -> UserSettings) =
        Item(key, false, { s, _ -> get(s) }, { s, b, v -> set(s, v) to b })

    private val items = listOf(
        bt("dht", base = true, get = { it.dht }) { b, v -> b.copy(dht = v) },
        bt("pex", base = true, get = { it.pex }) { b, v -> b.copy(pex = v) },
        bt("lsd", base = true, get = { it.lsd }) { b, v -> b.copy(lsd = v) },
        bt("dhtIndexer", get = { it.dhtIndexer }) { b, v -> b.copy(dhtIndexer = v) },
        bt("dhtPassiveHarvest", get = { it.dhtPassiveHarvest }) { b, v -> b.copy(dhtPassiveHarvest = v) },
        bt("dhtCrawlBoost", get = { it.dhtCrawlBoost }) { b, v -> b.copy(dhtCrawlBoost = v) },
        bt("dhtScrape", get = { it.dhtScrape }) { b, v -> b.copy(dhtScrape = v) },
        bt("dhtFullPowerForeground", get = { it.dhtFullPowerForeground }) { b, v -> b.copy(dhtFullPowerForeground = v) },
        bt("dhtFastMetadata", get = { it.dhtFastMetadata }) { b, v -> b.copy(dhtFastMetadata = v) },
        bt("indexEverything", get = { it.indexEverything }) { b, v -> b.copy(indexEverything = v) },
        bt("trackerFullScrape", get = { it.trackerFullScrape }) { b, v -> b.copy(trackerFullScrape = v) },
        bt("dhtNames", get = { it.dhtNames }) { b, v -> b.copy(dhtNames = v) },
        emule("sourceExchange", base = true, get = { it.sourceExchange }) { e, v -> e.copy(sourceExchange = v) },
        emule("localIndex", get = { it.localIndex }) { e, v -> e.copy(localIndex = v) },
        emule("serverHarvest", get = { it.serverHarvest }) { e, v -> e.copy(serverHarvest = v) },
        app("liveSearch", { it.liveSearch }) { s, v -> s.copy(liveSearch = v) },
        app("internetArchive", { it.internetArchive }) { s, v -> s.copy(internetArchive = v) },
        app("peertube", { it.peertube }) { s, v -> s.copy(peertube = v) },
        // the Flux's sites read in the background too; off: only while its screen is open
        app("fluxLiveMode", { it.fluxLiveMode == FLUX_ON }) { s, v -> s.copy(fluxLiveMode = if (v) FLUX_ON else FLUX_OFF) },
    )

    /** The settings it turns on, by name (the test checks each is a real setting, and that none is in [LEFT_OUT]). */
    val KEYS: List<String> = items.map { it.key }

    /** The networks' own discovery: kept on when it goes off with nothing remembered. */
    val BASE: List<String> = items.filter { it.base }.map { it.key }

    /** Sources it never touches, and why (see the class). */
    val LEFT_OUT = listOf(
        "dhtIndexerOnMobile", "dhtFullPowerMobile", "harvestMobile", "kadHarvest",
        "searchEmule", "searchBittorrent", "searchI2p", "disabledSources", "indexers",
    )

    private const val FLUX_ON = "continu"
    private const val FLUX_OFF = "ecran"

    /** The sources that are off now, by name. */
    fun off(s: UserSettings, bt: BtSettings): List<String> = items.filterNot { it.get(s, bt) }.map { it.key }

    fun isOn(s: UserSettings, bt: BtSettings): Boolean = off(s, bt).isEmpty()

    /** Every source on; what was off is remembered, to go back to it. */
    fun turnOn(s: UserSettings, bt: BtSettings): UserSettings {
        val was = off(s, bt).toSet()
        val (u, b) = setAll(s, bt, was, true)
        return u.copy(bt = b, everywhereBefore = u.everywhereBefore + was)
    }

    /** Back to what was before; nothing remembered: the extra sources off, the networks' discovery kept. */
    fun turnOff(s: UserSettings, bt: BtSettings): UserSettings {
        val back = s.everywhereBefore.ifEmpty { (KEYS - BASE.toSet()).toSet() }
        val (u, b) = setAll(s, bt, back, false)
        return u.copy(bt = b, everywhereBefore = emptySet())
    }

    /** A new install's BitTorrent settings with every source on (the profile's other choices kept). */
    fun firstLaunch(bt: BtSettings): BtSettings = setAll(UserSettings(), bt, KEYS.toSet(), true).second

    private fun setAll(s: UserSettings, bt: BtSettings, keys: Set<String>, on: Boolean): Pair<UserSettings, BtSettings> =
        items.filter { it.key in keys }.fold(s to bt) { (u, b), item -> item.set(u, b, on) }
}
