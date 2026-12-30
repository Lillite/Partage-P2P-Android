package fr.lillite.partage.automation

import android.content.Context
import fr.lillite.partage.Engines
import fr.lillite.partage.Prefs
import fr.lillite.partage.R
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.backup.BackupArchive
import fr.lillite.partage.core.backup.Handover
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Moving to a new phone (CF-65) and syncing two devices (CF-90), app side. The old phone (or
 * the device shown the QR code) offers; the other one reads the QR code and fetches.
 */
object Handovers {
    private const val TAG = "Passage"

    data class Progress(val text: String, val done: Long = 0, val total: Long = 0, val finished: Boolean = false, val error: String? = null)

    internal val current = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = current

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Passage"))

    /** Held while the networks stop or start for a passage. */
    private val networks = Any()

    @Volatile private var server: Handover.Server? = null

    /** A code is shown and can still be used. */
    val offering: Boolean get() = server?.closed == false

    /** The networks this phone stopped to offer its transfers: started again if the passage does not end (PN-5). */
    private var stoppedToOffer = false

    /** A « partagep2p://passage » link opened from the camera: shown on the page, used only on confirmation. */
    val pendingLink = MutableStateFlow<String?>(null)

    /** A « partagep2p://piloter » link (CF-89): another Partage P2P to add, on confirmation. */
    val pendingRemote = MutableStateFlow<String?>(null)

    /**
     * The phone's address on the home network: the Wi-Fi (or cable) interface only, never mobile
     * data (carriers also hand out 10.x addresses) nor a VPN. Null when not on such a network.
     */
    @Suppress("DEPRECATION") // allNetworks: the only way to look at the Wi-Fi while a VPN is the default network
    fun localAddress(context: Context): java.net.InetAddress? = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        cm.allNetworks.firstNotNullOfOrNull { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@firstNotNullOfOrNull null
            val lan = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
            if (!lan || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return@firstNotNullOfOrNull null
            cm.getLinkProperties(n)?.linkAddresses?.map { it.address }?.filterIsInstance<java.net.Inet4Address>()?.firstOrNull { it.isSiteLocalAddress }
        }
    }.getOrNull()

    // ---- The old phone ----

    /** Files of the transfers in progress, by name in the offer → file on this phone. The networks are stopped: read from what they saved. */
    private fun transferFiles(engines: Engines): Map<String, File> {
        val out = LinkedHashMap<String, File>()
        fun add(kind: String, folder: File, file: File, path: String) {
            val inside = file.canonicalPath.takeIf { it.startsWith(folder.path + File.separator) }?.removePrefix(folder.path + File.separator)
            // a file kept in another folder goes under its own name, in a folder of its own if it is taken
            val name = generateSequence(1) { it + 1 }.map { "transferts/$kind/" + (if (it == 1) "" else "$it/") + (inside ?: path) }
                .first { out[it] == null || out[it] == file }
            out[name] = file
        }
        val bt = engines.btFolder().canonicalFile
        runCatching { engines.torrent.savedUnfinishedFiles() }.onFailure { Journal.w(TAG, "Torrents en cours illisibles", it) }
            .getOrDefault(emptyList()).forEach { add("bt", bt, it.file, it.path) }
        val em = engines.emuleFolder().canonicalFile
        runCatching { engines.ed2k.savedUnfinishedFiles() }.onFailure { Journal.w(TAG, "Téléchargements eMule en cours illisibles", it) }
            .getOrDefault(emptySet()).forEach { add("ed2k", em, it, it.name) }
        return out
    }

    /** Offers this phone's data (mode « move ») or the shared lists (mode « sync »). Returns the QR code's link. */
    fun offer(context: Context, engines: Engines, prefs: Prefs, mode: String, withTransfers: Boolean, at: java.net.InetAddress? = localAddress(context)): String = synchronized(networks) {
        server?.close()
        server = null
        // Moving with the transfers: they stop here first, so their files no longer change while they are sent.
        val stops = mode == "move" && withTransfers && at != null
        if (stops) {
            stoppedToOffer = stoppedToOffer || engines.started
            runCatching { engines.stop() }
        }
        try {
            open(context, engines, prefs, mode, stops, at ?: error("Connecte le téléphone au Wi-Fi de la maison"))
        } finally {
            if (server == null || !stops) startAgain(engines)
        }
    }

    private fun open(context: Context, engines: Engines, prefs: Prefs, mode: String, withTransfers: Boolean, address: java.net.InetAddress): String {
        val transfers = if (withTransfers) transferFiles(engines) else emptyMap()
        val backup by lazy {
            BackupArchive.zip(
                if (mode == "sync") {
                    Syncs.collect(engines, prefs)
                } else {
                    // where each file was here: the new phone may put it elsewhere (PN-2)
                    Backups.collect(context, engines, prefs) + (PATHS_PART to Json.encodeToString(PATHS, transfers.mapValues { it.value.path }).toByteArray())
                },
            )
        }
        val s = Handover.Server(
            items = { listOf(Handover.Item("sauvegarde", backup.size.toLong())) + transfers.map { (n, f) -> Handover.Item(n, f.length()) } },
            open = { n -> if (n == "sauvegarde") backup.inputStream() else transfers[n]?.inputStream() },
            receive = if (mode == "sync") { name, bytes -> if (name == "fusion") runCatching { Syncs.apply(engines, prefs, BackupArchive.unzip(bytes)) }.onFailure { Journal.w(TAG, "Synchronisation reçue illisible", it) } } else null,
            bind = address,
        )
        server = s
        val count = 1 + transfers.size
        s.onSent = { n, _ -> current.value = Progress("Envoyé : ${n.substringAfterLast('/')} (${s.served} sur $count)", s.served.toLong(), count.toLong()) }
        s.onFinished = {
            current.value = Progress(if (mode == "sync") "Synchronisation faite dans les deux sens" else "Tout est passé sur le nouveau téléphone", 1, 1, finished = true)
            // its transfers go on over there: they stay stopped here
            synchronized(networks) {
                stoppedToOffer = false
                if (server === s) server = null
            }
        }
        s.onExpired = {
            Journal.i(TAG, "Offre fermée : plus aucun signe de l'autre appareil")
            current.value = Progress(appText(R.string.panne_passage_expire), finished = true)
            if (server === s) close(engines)
        }
        current.value = Progress(if (mode == "sync") "En attente de l'autre appareil…" else "En attente du nouveau téléphone…")
        Journal.i(TAG, "Offre ouverte ($mode), ${s.ttlMs / 60_000} minutes sans activité au plus")
        return s.offer(address.hostAddress ?: error("adresse inconnue"), mode).link()
    }

    /** Ends the offer; when nothing passed, this phone's networks start again (PN-5). */
    fun close(engines: Engines) {
        val ended = server
        if (ended?.closed == false) current.value = null
        ended?.close()
        scope.launch {
            synchronized(networks) {
                // a new offer may have been opened since
                if (server !== ended) return@launch
                server = null
                startAgain(engines)
            }
        }
    }

    /** Under [networks]. */
    private fun startAgain(engines: Engines) {
        if (!stoppedToOffer) return
        stoppedToOffer = false
        Journal.i(TAG, "Passage non terminé : les réseaux de ce téléphone repartent")
        runCatching { engines.start() }.onFailure { Journal.e(TAG, "Redémarrage des réseaux", it) }
    }

    /** In the backup of a passage: where each transfer file was on the old phone, by its name in the offer. */
    internal const val PATHS_PART = "passage/chemins.json"
    internal val PATHS = MapSerializer(String.serializer(), String.serializer())
}

/**
 * What two devices share when synced (CF-90): friends, saved searches, wish list and followed
 * shows, and the common settings (search and display choices). Lists are merged (nothing is
 * lost on either side); for a common setting, the most recent change wins.
 */
object Syncs {
    /** Common settings: what the user chooses once for all their devices. */
    val COMMON = listOf(
        "theme", "dynamicColor", "blockedWords", "hideFakes", "liveSearch", "countSearchSources", "countSearchSourcesDht", "fluxEnrich", "showOrigins", "searchHistoryOff", "searchSort", "hideOwned",
        "searchEmule", "searchBittorrent", "searchI2p", "emuleSearchMode", "disabledSources", "mediaDbsOff", "savedSearchHours", "wishHours", "savedFilters",
        "startTab", "tabOrder", "barSize", "quietHours", "quietFrom", "quietTo", "transferNotifications", "privateLockScreen",
    )

    /** Lists that are added together (nothing removed on either side), whatever their dates. */
    private val MERGED = setOf("blockedWords", "disabledSources", "savedFilters")

    private val DATES = kotlinx.serialization.builtins.MapSerializer(String.serializer(), Long.serializer())

    /** PF-D4: each Json is built once. */
    private val writeJson = kotlinx.serialization.json.Json { encodeDefaults = true }
    private val readJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    fun collect(engines: Engines, prefs: Prefs): Map<String, ByteArray> {
        val json = writeJson
        val out = LinkedHashMap<String, ByteArray>()
        val app = engines.automation
        val all = prefs.toJson(prefs.settings.value)
        val doc = kotlinx.serialization.json.JsonObject(COMMON.mapNotNull { k -> all[k]?.let { k to it } }.toMap())
        out["reglages-communs.json"] = doc.toString().toByteArray()
        // When each common setting last changed here, so the newest wins on both sides.
        val times = COMMON.associateWith { k -> app.history.all().firstOrNull { it.path == k || it.path.startsWith("$k.") }?.at ?: 0L }
        out["reglages-dates.json"] = json.encodeToString(DATES, times).toByteArray()
        out["amis.tsv"] = engines.ed2k.community.friends.value.joinToString("\n") { f -> listOf(f.name, f.host, f.port, f.userHash.orEmpty(), f.group, f.alias).joinToString("\t") { it.toString().replace('\t', ' ') } }.toByteArray()
        out["recherches.json"] = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(fr.lillite.partage.SavedSearch.serializer()), engines.savedSearches.list.value).toByteArray()
        out["souhaits.json"] = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(fr.lillite.partage.wishes.Wish.serializer()), engines.wishes.wishes.value).toByteArray()
        out["series.json"] = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(fr.lillite.partage.wishes.FollowedShow.serializer()), engines.wishes.shows.value).toByteArray()
        return out
    }

    fun apply(engines: Engines, prefs: Prefs, parts: Map<String, ByteArray>) {
        val json = readJson
        parts["amis.tsv"]?.let { b ->
            val mine = engines.ed2k.community.friends.value
            String(b).lines().filter { it.isNotBlank() }.forEach { l ->
                val p = l.split('\t')
                val port = p.getOrNull(2)?.toIntOrNull() ?: return@forEach
                val hash = p.getOrNull(3)?.ifBlank { null }
                if (mine.none { (hash != null && it.userHash == hash) || (it.host == p[1] && it.port == port) }) {
                    runCatching { engines.ed2k.community.addFriend(p[0], p[1], port, hash) }
                    val key = hash ?: "${p[1].trim()}:$port"
                    runCatching { engines.ed2k.community.editFriend(key) { f -> f.copy(group = p.getOrNull(4).orEmpty(), alias = p.getOrNull(5).orEmpty()) } }
                }
            }
        }
        parts["recherches.json"]?.let { b ->
            val theirs = json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(fr.lillite.partage.SavedSearch.serializer()), String(b))
            engines.savedSearches.merge(theirs)
        }
        parts["souhaits.json"]?.let { b ->
            val theirs = json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(fr.lillite.partage.wishes.Wish.serializer()), String(b))
            engines.wishes.changeWishes { mine -> mine + theirs.filter { t -> mine.none { it.id == t.id } } }
        }
        parts["series.json"]?.let { b ->
            val theirs = json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(fr.lillite.partage.wishes.FollowedShow.serializer()), String(b))
            engines.wishes.changeShows { mine -> mine + theirs.filter { t -> mine.none { it.tvmaze == t.tvmaze } } }
        }
        val common = parts["reglages-communs.json"]?.let { kotlinx.serialization.json.Json.parseToJsonElement(String(it)) as? kotlinx.serialization.json.JsonObject } ?: return
        val theirTimes = parts["reglages-dates.json"]?.let { json.decodeFromString(DATES, String(it)) }.orEmpty()
        val history = engines.automation.history.all()
        val newer = COMMON.filter { k ->
            if (k in MERGED || common[k] == null) return@filter false
            val mine = history.firstOrNull { it.path == k || it.path.startsWith("$k.") }?.at ?: 0L
            (theirTimes[k] ?: 0L) > mine
        }
        val merged = MERGED.filter { common[it] is kotlinx.serialization.json.JsonArray }
        prefs.update { cur ->
            var doc = prefs.toJson(cur)
            newer.forEach { k -> doc = kotlinx.serialization.json.JsonObject(doc + (k to common[k]!!)) }
            merged.forEach { k ->
                val mine = doc[k] as? kotlinx.serialization.json.JsonArray ?: kotlinx.serialization.json.JsonArray(emptyList())
                val theirs = common[k] as kotlinx.serialization.json.JsonArray
                doc = kotlinx.serialization.json.JsonObject(doc + (k to kotlinx.serialization.json.JsonArray(mine + theirs.filter { it !in mine })))
            }
            runCatching { prefs.fromJson(doc) }.getOrDefault(cur).let { s ->
                // OA-92: an order sent by a version without the bar size (before the cahier OA) is
                // read as such a version saved it: old default -> new default, own choice kept whole
                if ("tabOrder" in newer && common["barSize"] == null) {
                    val o = fr.lillite.partage.Tabs.organize(s.copy(tabOrder = fr.lillite.partage.Tabs.migrate(s.tabOrder)))
                    // the opening page chosen here stays, unless the other device's choice is newer
                    if ("startTab" in newer) o else o.copy(startTab = cur.startTab)
                } else {
                    s
                }
            }
        }
        if (newer.isEmpty()) return
        Journal.i("Synchronisation", "Réglages communs repris de l'autre appareil : " + newer.joinToString())
    }
}
