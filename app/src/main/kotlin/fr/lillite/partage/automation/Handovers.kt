package fr.lillite.partage.automation

import android.content.Context
import fr.lillite.partage.Engines
import fr.lillite.partage.Prefs
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.MovedTorrents
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.backup.BackupArchive
import fr.lillite.partage.core.backup.BackupContent
import fr.lillite.partage.core.backup.Handover
import fr.lillite.partage.core.backup.OfferNames
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.i18n.Texts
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
@Suppress("TooManyFunctions") // one offer, from its code to its end
object Handovers {
    private const val TAG = "Passage"

    data class Progress(val text: String, val done: Long = 0, val total: Long = 0, val finished: Boolean = false, val error: String? = null)

    internal val current = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = current

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Passage"))

    /** Held while the networks stop or start for a passage. */
    private val networks = Any()

    @Volatile private var server: Handover.Server? = null

    /** The big parts of the backup, copied for an offer. */
    @Volatile private var sent: File? = null

    /** A code is shown and can still be used. */
    val offering: Boolean get() = server?.closed == false

    private val shown = MutableStateFlow<String?>(null)

    /** The link of the code on screen, null when no offer is open: it outlives the page, made again when the phone turns. */
    val code: StateFlow<String?> = shown

    /** An offer is being prepared: its code is not there yet. */
    val preparing = MutableStateFlow(false)

    /** Counts the times the user closed the page or the code: an offer still being prepared then is of no use. */
    private val closings = java.util.concurrent.atomic.AtomicInteger()

    /** A « partagep2p://passage » link opened from the camera: shown on the page, used only on confirmation. */
    val pendingLink = MutableStateFlow<String?>(null)

    /** The link being typed: kept when the screen turns. */
    val typedLink = MutableStateFlow("")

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

    /** What goes with the settings. */
    enum class Files { NONE, UNFINISHED, ALL }

    /** PN-26: what the finished files still shared weigh, for the user to choose. */
    fun finishedBytes(engines: Engines): Long = finished(engines).run { first.sumOf { it.file.length() } + second.sumOf { it.length() } }

    private fun finished(engines: Engines) =
        runCatching { engines.torrent.savedFinishedFiles() }.onFailure { Journal.w(TAG, "Torrents terminés illisibles", it) }.getOrDefault(emptyList()) to
            runCatching { engines.ed2k.savedFinishedFiles() }.onFailure { Journal.w(TAG, "Téléchargements eMule terminés illisibles", it) }.getOrDefault(emptySet())

    /** Files of the transfers in progress, and with [all] of the finished ones, by name in the offer → file on this phone. The networks are stopped: read from what they saved. */
    private fun transferFiles(engines: Engines, all: Boolean): Map<String, File> {
        val names = OfferNames()
        val (torrents, downloads) = if (all) finished(engines) else emptyList<MovedTorrents.Unfinished>() to emptySet()
        val bt = engines.btFolder()
        runCatching { engines.torrent.savedUnfinishedFiles() }.onFailure { Journal.w(TAG, "Torrents en cours illisibles", it) }
            .getOrDefault(emptyList()).plus(torrents).groupBy { it.torrent }.values.forEach { files -> names.add("bt", bt, files.map { it.file to it.path }) }
        val em = engines.emuleFolder()
        runCatching { engines.ed2k.savedUnfinishedFiles() }.onFailure { Journal.w(TAG, "Téléchargements eMule en cours illisibles", it) }
            .getOrDefault(emptySet()).plus(downloads).forEach { names.add("ed2k", em, listOf(it to it.name)) }
        return names.all
    }

    /** Offers this phone's data (mode « move ») or the shared lists (mode « sync »). Returns the QR code's link, null when it was closed meanwhile. */
    fun offer(context: Context, engines: Engines, prefs: Prefs, mode: String, files: Files, fixed: java.net.InetAddress? = null): String? {
        val at = fixed ?: localAddress(context)
        val before = closings.get()
        return synchronized(networks) {
            preparing.value = true
            server?.close()
            server = null
            shown.value = null
            // Moving with the transfers: they stop here first, so their files no longer change while they are sent.
            val sent = if (mode == "move" && at != null) files else Files.NONE
            val stops = sent != Files.NONE
            if (stops) runCatching { engines.holdForPassage() }
            var link: String? = null
            try {
                link = open(context, engines, prefs, mode, sent, at ?: error(appText(R.string.sv_passage_wifi)))
                if (closings.get() != before) link = null
            } finally {
                if (link == null) abandon()
                if (link == null || !stops) startAgain(engines)
                preparing.value = false
            }
            shown.value = link
            // closed at this very moment: its code is of no use
            if (closings.get() != before) shown.value = null
            if (fixed == null) server?.let { follow(context, it, mode, at) }
            link
        }
    }

    /** The offer could not be opened, or is of no use any more. */
    private fun abandon() {
        server?.close()
        server = null
        clearSent()
        current.value = null
    }

    /** PN-25: the Wi-Fi came back, maybe with another address: the offer goes on there, with a code to read again if it changed. */
    private fun follow(context: Context, s: Handover.Server, mode: String, first: java.net.InetAddress?) {
        scope.launch {
            var at = first
            var lost = false
            while (!s.closed) {
                kotlinx.coroutines.delay(FOLLOW_MS)
                val now = localAddress(context)
                lost = lost || now != at
                if (now == null || !lost || !s.move(now)) continue
                lost = false
                Journal.i(TAG, if (now == at) "Wi-Fi revenu : l'offre continue" else "Wi-Fi revenu avec une autre adresse : nouveau code affiché")
                at = now
                if (server === s && shown.value != null) shown.value = s.offer(now.hostAddress.orEmpty(), mode).link()
            }
        }
    }

    private const val FOLLOW_MS = 3_000L

    /** What the backup sent could not take. */
    @Volatile private var lacking: List<String> = emptyList()

    private fun passed(missing: List<String>) =
        if (missing.isEmpty()) appText(R.string.sv_passage_fini) else appText(R.string.prot_passage_incomplet, Backups.lacks(missing))

    private fun open(context: Context, engines: Engines, prefs: Prefs, mode: String, files: Files, address: java.net.InetAddress): String {
        val transfers = if (files == Files.NONE) emptyMap() else transferFiles(engines, files == Files.ALL)
        sent = sentFolder(context)
        clearSent()
        lacking = emptyList()
        val offered = Offered(transfers, mode == "sync") {
            if (mode == "sync") BackupContent(Syncs.collect(engines, prefs)) else Backups.collect(context, engines, prefs, sentFolder(context)).also { lacking = it.missing }
        }
        // before the code is shown: the other phone, which reads it, only waits 30 seconds for the list
        current.value = Progress(appText(R.string.passage_preparation))
        offered.items(apart = true)
        val s = Handover.Server(
            items = offered::items,
            open = offered::open,
            receive = if (mode == "sync") { name, bytes -> if (name == "fusion") Syncs.takeBack(engines, prefs, bytes) } else null,
            bind = address,
        )
        server = s
        s.onSent = { n, _ ->
            val count = 1 + offered.files.size
            current.value = Progress(appText(R.string.sv_passage_envoye, n.substringAfterLast('/'), s.served, count), s.served.toLong(), count.toLong())
        }
        s.onFinished = {
            // its transfers go on over there: nothing starts again by itself here
            synchronized(networks) {
                // a new offer may have been opened since
                if (server === s) {
                    current.value = Progress(if (mode == "sync") appText(R.string.sv_synchro_faite) else passed(lacking), 1, 1, finished = true)
                    shown.value = null
                    server = null
                    clearSent()
                    engines.releaseAfterPassage()
                }
            }
        }
        s.onExpired = {
            Journal.i(TAG, "Offre fermée : plus aucun signe de l'autre appareil")
            if (server === s) {
                current.value = Progress(appText(R.string.panne_passage_expire), finished = true)
                end(engines)
            }
        }
        current.value = Progress(if (mode == "sync") appText(R.string.sv_attente_appareil) else appText(R.string.sv_attente_telephone))
        Journal.i(TAG, "Offre ouverte ($mode), ${s.ttlMs / 60_000} minutes sans activité au plus")
        return s.offer(address.hostAddress ?: error(appText(R.string.sv_passage_adresse)), mode).link()
    }

    /** What an offer gives: the backup, and beside it the transfers and its big parts (PN-15). */
    private class Offered(private val transfers: Map<String, File>, private val sync: Boolean, collect: () -> BackupContent) {
        private val content by lazy(collect)

        /** The other phone takes the big parts apart; an earlier version finds them in the backup. */
        @Volatile private var apart = true
        private val small by lazy { zip(emptyMap()) }
        private val whole by lazy { zip(content.files.mapValues { it.value.readBytes() }) }
        private val backup get() = if (apart) small else whole
        val files: Map<String, File> get() = if (apart) content.files.mapKeys { BIG + it.key } + transfers else transfers

        private fun zip(big: Map<String, ByteArray>): ByteArray {
            // where each file was here: the new phone may put it elsewhere (PN-2)
            val paths = if (sync) emptyMap() else mapOf(PATHS_PART to Json.encodeToString(PATHS, transfers.mapValues { it.value.path }).toByteArray())
            return BackupArchive.zip(content.parts + paths + big)
        }

        fun items(apart: Boolean): List<Handover.Item> {
            this.apart = apart
            return listOf(Handover.Item(BACKUP, backup.size.toLong())) + files.map { (n, f) -> Handover.Item(n, f.length(), f.lastModified()) }
        }

        fun open(name: String): java.io.InputStream? = if (name == BACKUP) backup.inputStream() else files[name]?.inputStream()
    }

    /** The user closes the offer; when nothing passed, this phone's networks start again (PN-5). */
    fun close(engines: Engines) {
        closings.incrementAndGet()
        end(engines)
    }

    private fun end(engines: Engines) {
        shown.value = null
        val ended = server ?: return
        if (!ended.closed) current.value = null
        ended.close()
        scope.launch {
            synchronized(networks) {
                // a new offer may have been opened since
                if (server !== ended) return@launch
                server = null
                clearSent()
                if (ended.finished) engines.releaseAfterPassage() else startAgain(engines)
            }
        }
    }

    private fun sentFolder(context: Context) = File(context.filesDir, "passage/envoi")

    private fun clearSent() {
        sent?.deleteTree()
    }

    /** Deletes the copies made for an offer that the end of the app cut. */
    fun cleanLeftovers(context: Context) = synchronized(networks) { if (server == null) sentFolder(context).deleteTree() }

    /** Under [networks]. */
    private fun startAgain(engines: Engines) {
        if (!engines.releaseAfterPassage()) return
        Journal.i(TAG, "Passage non terminé : les réseaux de ce téléphone repartent")
        runCatching { engines.start() }.onFailure { Journal.e(TAG, "Redémarrage des réseaux", it) }
    }

    private const val BACKUP = "sauvegarde"

    /** Before the name of a big part of the backup, sent beside it. */
    internal const val BIG = "volumineux/"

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
        "theme", "dynamicColor", "blockedWords", "hideFakes", "liveSearch", "furtherQueries", "countSearchSources", "countSearchSourcesDht", "fluxEnrich", "showOrigins", "searchHistoryOff", "searchSort", "hideOwned",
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

    /** What the other device sends back; a failure is said here, and there too (its request fails): never « done » on both sides. */
    internal fun takeBack(engines: Engines, prefs: Prefs, bytes: ByteArray) {
        runCatching {
            // what is no backup has no part, and no error either
            apply(engines, prefs, BackupArchive.unzip(bytes).also { require(it.isNotEmpty()) { Texts.get("handover.damaged") } })
        }.onFailure {
            Journal.w("Synchronisation", "Données reçues illisibles", it)
            Handovers.current.value = Handovers.Progress(appText(R.string.sv_interrompu), error = it.message ?: it.javaClass.simpleName)
        }.getOrThrow()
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
