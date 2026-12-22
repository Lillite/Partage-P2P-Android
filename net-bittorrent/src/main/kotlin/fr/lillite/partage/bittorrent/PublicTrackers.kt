package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.trackers.CatalogLoader
import fr.lillite.partage.core.trackers.FamilyChoice
import fr.lillite.partage.core.trackers.NetworkContext
import fr.lillite.partage.core.trackers.ProbeResult
import fr.lillite.partage.core.trackers.TrackerCatalog
import fr.lillite.partage.core.trackers.TrackerEntry
import fr.lillite.partage.core.trackers.TrackerHealth
import fr.lillite.partage.core.trackers.TrackerProbe
import fr.lillite.partage.core.trackers.TrackerRest
import fr.lillite.partage.core.trackers.TrackerSelection
import fr.lillite.partage.core.trackers.TrackerState
import fr.lillite.partage.core.trackers.TrackerUrl
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * Every working public tracker, for public torrents only (cahier des charges « trackers publics »,
 * 9 Dec. 2026): the catalogue our robot checks each day ([CatalogLoader]), the trackers the app
 * finds itself in torrents and magnets (tested here before use), what each tracker does from this
 * phone ([TrackerHealth]) and the per-torrent rest of trackers that do not know a torrent
 * ([TrackerRest]). The engine asks [select] what to add and reports every tracker reply.
 *
 * Private torrents never reach this class: the engine checks [fr.lillite.partage.core.PrivateTrackers]
 * first, everywhere.
 */
class PublicTrackers(
    private val dataDir: File,
    /** The proxy the app's own requests go through (see BtSettings.sideProxy); null: none made. */
    private val route: () -> java.net.Proxy? = { java.net.Proxy.NO_PROXY },
) {
    private val loader = CatalogLoader(
        File(dataDir, "trackers-catalogue.json"),
        fetch = { url -> route()?.let { CatalogLoader.httpsGet(url, it) } },
        log = { Journal.i(TAG, it) },
    )
    @Volatile var catalog: TrackerCatalog = CatalogLoader.bundled() ?: TrackerCatalog(origin = Texts.get("bt.publicTrackers.vide"))
        private set
    val health = TrackerHealth()
    val rest = TrackerRest()

    /** Trackers this app added to each torrent (so that only those are ever rested or taken back). */
    private val added = ConcurrentHashMap<String, MutableSet<String>>()
    private val addedFile = File(dataDir, "trackers-ajoutes.json")

    /** Trackers the user took off a torrent: never added to it again. */
    private val removedByUser = ConcurrentHashMap<String, MutableSet<String>>()
    private val removedFile = File(dataDir, "trackers-retires.json")

    /** Trackers found in torrents and magnets, with our test result: used once they passed it. */
    private val harvested = ConcurrentHashMap<String, TrackerEntry>()
    /** Keys ([TrackerUrl.key]) of [harvested]. */
    private val harvestedKeys = ConcurrentHashMap.newKeySet<String>()
    private val harvestFile = File(dataDir, "trackers-recoltes.json")
    private val json = Json { ignoreUnknownKeys = true }

    init {
        runCatching {
            if (addedFile.isFile) {
                json.decodeFromString(MapSerializer(String.serializer(), ListSerializer(String.serializer())), addedFile.readText())
                    .forEach { (k, v) -> added[k] = ConcurrentHashMap.newKeySet<String>().apply { addAll(v) } }
            }
        }.onFailure { Journal.w(TAG, "Liste des trackers ajoutés illisible", it) }
        runCatching {
            if (removedFile.isFile) {
                json.decodeFromString(MapSerializer(String.serializer(), ListSerializer(String.serializer())), removedFile.readText())
                    .forEach { (k, v) -> removedByUser[k] = ConcurrentHashMap.newKeySet<String>().apply { addAll(v) } }
            }
        }.onFailure { Journal.w(TAG, "Liste des trackers retirés illisible", it) }
        runCatching {
            if (harvestFile.isFile) {
                json.decodeFromString(ListSerializer(TrackerEntry.serializer()), harvestFile.readText()).forEach {
                    harvested[it.url] = it
                    TrackerUrl.parse(it.url)?.let { t -> harvestedKeys += t.key }
                }
            }
        }.onFailure { Journal.w(TAG, "Récolte de trackers illisible", it) }
        loader.cached()?.let { catalog = it }
    }

    /** Downloads a newer catalogue when the cached one is older than 6 hours. Blocking (network). */
    fun refresh(force: Boolean = false): Boolean {
        val before = catalog
        catalog = runCatching { loader.load(force = force) }.getOrElse {
            Journal.w(TAG, "Catalogue des trackers non rafraîchi", it); before
        }
        val changed = catalog.generatedAt != before.generatedAt || catalog.entries.size != before.entries.size
        if (changed) index = null
        if (changed) Journal.i(TAG, "Catalogue des trackers (${catalog.origin}) : ${catalog.usable.size} utilisables sur ${catalog.entries.size}")
        return changed
    }

    /** What the « Trackers publics » screen shows. */
    data class Status(
        val origin: String,
        /** Epoch seconds of the catalogue (robot run), 0 when unknown. */
        val generatedAt: Long,
        val known: Int,
        val usable: Int,
        val refused: Int,
        val listsRead: Int,
        val listsFailed: List<String>,
        val harvested: Int,
        val harvestedAlive: Int,
        /** Trackers resting on this device after 10 failures in a row. */
        val paused: Int,
    )

    fun status(): Status {
        val c = catalog
        return Status(
            origin = c.origin, generatedAt = c.generatedAt, known = c.entries.size, usable = c.usable.size,
            refused = c.entries.count { it.state in TrackerCatalog.REFUSED },
            listsRead = c.sources.count { it.ok }, listsFailed = c.sources.filter { !it.ok }.map { it.id },
            harvested = harvested.size, harvestedAlive = harvested.values.count { it.state == TrackerState.ALIVE },
            paused = health.snapshot().count { it.value.third },
        )
    }

    val usableCount: Int get() = catalog.usable.size + harvested.values.count { it.state == TrackerState.ALIVE }

    /** Keys of the catalogue, rebuilt when it changes. */
    private class Index(val all: Set<String>, val refused: Set<String>)

    @Volatile private var index: Index? = null

    private fun index(): Index = index ?: catalog.entries.let { es ->
        Index(
            all = es.mapNotNull { TrackerUrl.parse(it.url)?.key }.toSet(),
            refused = es.filter { it.state in TrackerCatalog.REFUSED }.mapNotNull { TrackerUrl.parse(it.url)?.key }.toSet(),
        )
    }.also { index = it }

    /** Known as harmful, inventing peers, registered-only… : never added from a torrent or a peer. */
    fun isRefused(url: String): Boolean {
        val key = TrackerUrl.parse(url)?.key ?: return true
        return key in index().refused
    }

    /** The trackers to add to a public torrent, best first. */
    fun select(net: NetworkContext, choice: FamilyChoice): List<String> {
        val extra = harvested.values.filter { it.state == TrackerState.ALIVE }
        val merged = if (extra.isEmpty()) catalog else catalog.copy(entries = catalog.entries + extra)
        return TrackerSelection.select(merged, net, choice, health)
    }

    fun recordAdded(id: String, urls: Collection<String>) {
        if (urls.isEmpty()) return
        added.getOrPut(id) { ConcurrentHashMap.newKeySet() }.addAll(urls)
        saveAdded()
    }

    fun addedTo(id: String): Set<String> = added[id].orEmpty()

    fun forget(id: String) {
        rest.forget(id)
        if (added.remove(id) != null) saveAdded()
        if (removedByUser.remove(id) != null) saveRemoved()
    }

    /** The user took [url] off torrent [id]: the app never puts it back there. */
    fun userRemoved(id: String, url: String) {
        removedByUser.getOrPut(id) { ConcurrentHashMap.newKeySet() }.add(url)
        added[id]?.remove(url)
        saveAdded(); saveRemoved()
    }

    fun isUserRemoved(id: String, url: String): Boolean = removedByUser[id]?.contains(url) == true

    @Synchronized private fun saveRemoved() {
        runCatching {
            val tmp = File(removedFile.path + ".tmp")
            tmp.writeText(json.encodeToString(MapSerializer(String.serializer(), ListSerializer(String.serializer())), removedByUser.mapValues { it.value.toList() }))
            tmp.renameTo(removedFile)
        }.onFailure { Journal.w(TAG, "Liste des trackers retirés non enregistrée", it) }
    }

    fun removedFrom(id: String, urls: Collection<String>) {
        added[id]?.removeAll(urls.toSet())
        saveAdded()
    }

    @Synchronized private fun saveAdded() {
        runCatching {
            val tmp = File(addedFile.path + ".tmp")
            tmp.writeText(json.encodeToString(MapSerializer(String.serializer(), ListSerializer(String.serializer())), added.mapValues { it.value.toList() }))
            tmp.renameTo(addedFile)
        }.onFailure { Journal.w(TAG, "Liste des trackers ajoutés non enregistrée", it) }
    }

    /**
     * Trackers met in a torrent or magnet (search results, files, RSS): remembered as candidates.
     * Private sites' trackers never get here ([TrackerUrl.parse] refuses them).
     */
    @Synchronized
    fun harvest(urls: Collection<String>) {
        var changed = false
        val nowSec = System.currentTimeMillis() / 1000
        for (u in urls) {
            val t = TrackerUrl.parse(u) ?: continue
            if (isRefused(t.url)) continue
            if (t.key in index().all) continue
            if (!harvestedKeys.add(t.key)) continue
            harvested[t.url] = TrackerEntry(t.url, t.family, harvested = true, firstSeen = nowSec)
            changed = true
        }
        if (changed) saveHarvest()
    }

    /** Tests at most [max] harvested trackers not tested in the last 24 hours. Blocking. */
    fun testHarvested(max: Int = 20): Int {
        val now = System.currentTimeMillis() / 1000
        val due = harvested.values.filter { now - it.lastTested > 86_400 && it.state != TrackerState.FAKE_PEERS }.take(max)
        due.forEach { e ->
            val proxy = route() ?: return 0
            val r = runCatching { TrackerProbe.probe(e.url, TrackerProbe.Options(proxy = proxy)) }.getOrElse { ProbeResult(ProbeResult.Verdict.NO_ANSWER) }
            // not testable from here (I2P, WebTorrent, UDP through a proxy): not asked again for a day,
            // or such entries would take every turn from the others
            harvested[e.url] = fr.lillite.partage.core.trackers.CatalogBuilder.applyProbe(e, r, now)
                .let { if (r.verdict == ProbeResult.Verdict.NOT_TESTED) it.copy(lastTested = now) else it }
        }
        if (due.isNotEmpty()) saveHarvest()
        return due.size
    }

    fun harvestedEntries(): List<TrackerEntry> = harvested.values.sortedBy { it.url }

    @Synchronized private fun saveHarvest() {
        runCatching {
            val tmp = File(harvestFile.path + ".tmp")
            tmp.writeText(json.encodeToString(ListSerializer(TrackerEntry.serializer()), harvested.values.toList()))
            tmp.renameTo(harvestFile)
        }.onFailure { Journal.w(TAG, "Récolte de trackers non enregistrée", it) }
    }

    companion object {
        private const val TAG = "Trackers"

        /**
         * What the device reaches: IPv6 when an interface has a global IPv6 address, Yggdrasil
         * when one is in 200::/7 (a Yggdrasil app runs on the phone).
         */
        fun interfaces(): Pair<Boolean, Boolean> {
            var v6 = false
            var ygg = false
            runCatching {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }.forEach { ni ->
                    ni.inetAddresses.toList().filterIsInstance<Inet6Address>().forEach { a ->
                        val b0 = a.address[0].toInt() and 0xFF
                        when {
                            b0 == 0x02 || b0 == 0x03 -> ygg = true
                            a.isLinkLocalAddress || a.isLoopbackAddress || a.isSiteLocalAddress -> {}
                            (b0 and 0xFE) == 0xFC -> {} // unique local
                            (b0 and 0xE0) == 0x20 -> v6 = true // 2000::/3, global unicast
                        }
                    }
                }
            }.onFailure { Journal.w(TAG, "Interfaces réseau illisibles", it) }
            return v6 to ygg
        }
    }
}
