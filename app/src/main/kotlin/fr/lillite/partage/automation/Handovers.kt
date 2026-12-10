package fr.lillite.partage.automation

import android.content.Context
import fr.lillite.partage.Engines
import fr.lillite.partage.Prefs
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.backup.BackupArchive
import fr.lillite.partage.core.backup.Handover
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Moving to a new phone (CF-65) and syncing two devices (CF-90), app side. The old phone (or
 * the device shown the QR code) offers; the other one reads the QR code and fetches.
 */
object Handovers {
    private const val TAG = "Passage"

    data class Progress(val text: String, val done: Long = 0, val total: Long = 0, val finished: Boolean = false, val error: String? = null)

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress

    @Volatile private var server: Handover.Server? = null

    /** A « partagep2p://passage » link opened from the camera: shown on the page, used only on confirmation. */
    val pendingLink = MutableStateFlow<String?>(null)

    /** A « partagep2p://piloter » link (CF-89): another Partage P2P to add, on confirmation. */
    val pendingRemote = MutableStateFlow<String?>(null)

    /** The phone's address on the home network (Wi-Fi), or null when not on one. */
    fun localAddress(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<java.net.Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    // ---- The old phone ----

    /** Files of the transfers in progress, by name in the offer → file on this phone. */
    private fun transferFiles(engines: Engines): Map<String, File> {
        val out = LinkedHashMap<String, File>()
        val bt = engines.btFolder().canonicalFile
        engines.torrent.torrents.value.filter { it.progress < 1f }.forEach { t ->
            val top = File(t.savePath, t.name).canonicalFile
            if (!top.path.startsWith(bt.path + File.separator)) return@forEach
            top.walkTopDown().filter { it.isFile }.forEach { f -> out["transferts/bt/" + f.path.removePrefix(bt.path + File.separator)] = f }
        }
        val em = engines.emuleFolder().canonicalFile
        runCatching { engines.ed2k.unfinishedFiles() }.getOrDefault(emptySet()).map { File(it).canonicalFile }.forEach { f ->
            if (f.isFile && f.path.startsWith(em.path + File.separator)) out["transferts/ed2k/" + f.path.removePrefix(em.path + File.separator)] = f
        }
        return out
    }

    /** Offers this phone's data (mode « move ») or the shared lists (mode « sync »). Returns the QR code's link. */
    fun offer(context: Context, engines: Engines, prefs: Prefs, mode: String, withTransfers: Boolean): String {
        close()
        val host = localAddress() ?: error("Connecte le téléphone au Wi-Fi de la maison")
        val backup by lazy { BackupArchive.zip(if (mode == "sync") Syncs.collect(engines, prefs) else Backups.collect(context, engines, prefs)) }
        val transfers = if (mode == "move" && withTransfers) transferFiles(engines) else emptyMap()
        val s = Handover.Server(
            items = { listOf(Handover.Item("sauvegarde", backup.size.toLong())) + transfers.map { (n, f) -> Handover.Item(n, f.length()) } },
            open = { n -> if (n == "sauvegarde") backup.inputStream() else transfers[n]?.inputStream() },
            receive = if (mode == "sync") { name, bytes -> if (name == "fusion") runCatching { Syncs.apply(engines, prefs, BackupArchive.unzip(bytes)) }.onFailure { Journal.w(TAG, "Synchronisation reçue illisible", it) } } else null,
        )
        server = s
        s.onSent = { n, size -> _progress.value = Progress("Envoyé : ${n.substringAfterLast('/')}", s.served.toLong(), size) }
        _progress.value = Progress(if (mode == "sync") "En attente de l'autre appareil…" else "En attente du nouveau téléphone…")
        Journal.i(TAG, "Offre ouverte ($mode), 15 minutes")
        return s.offer(host, mode).link()
    }

    fun close() { server?.close(); server = null }

    // ---- The new phone ----

    /**
     * Fetches everything from [link], restores it, then the caller restarts the app. Transfers
     * are written straight into this phone's download folders (same places as on the old one).
     */
    fun receive(context: Context, engines: Engines, prefs: Prefs, link: String): Boolean {
        val offer = Handover.Offer.parse(link) ?: error("Code QR non reconnu ou hors du réseau local")
        val c = Handover.Client(offer)
        _progress.value = Progress("Connexion à l'autre appareil…")
        return runCatching {
            val items = c.list()
            val total = items.sumOf { it.size }
            var done = 0L
            val parts = HashMap<String, ByteArray>()
            items.forEachIndexed { i, item ->
                _progress.value = Progress("Reçu : ${item.name.substringAfterLast('/')}", done, total)
                when {
                    item.name == "sauvegarde" -> { val bo = java.io.ByteArrayOutputStream(); c.fetch(item, i, bo); parts.putAll(BackupArchive.unzip(bo.toByteArray())) }
                    item.name.startsWith("transferts/") -> transferTarget(engines, item.name)?.let { c.fetchToFile(item, i, it) }
                }
                done += item.size
            }
            if (offer.mode == "sync") {
                Syncs.apply(engines, prefs, parts)
                c.send("fusion", BackupArchive.zip(Syncs.collect(engines, prefs)))
                _progress.value = Progress("Synchronisation faite dans les deux sens", total, total, finished = true)
            } else {
                Backups.restore(context, engines, prefs, parts)
                _progress.value = Progress("Tout est récupéré : l'appli redémarre", total, total, finished = true)
            }
            true
        }.getOrElse { e ->
            Journal.w(TAG, "Passage interrompu", e)
            _progress.value = Progress("Interrompu", error = e.message ?: e.javaClass.simpleName)
            false
        }
    }

    private fun transferTarget(engines: Engines, name: String): File? {
        val base = when {
            name.startsWith("transferts/bt/") -> engines.btFolder()
            name.startsWith("transferts/ed2k/") -> engines.emuleFolder()
            else -> return null
        }.canonicalFile
        val f = File(base, name.substringAfter('/').substringAfter('/')).canonicalFile
        return f.takeIf { it.path.startsWith(base.path + File.separator) }
    }

    /** A transfer file that came inside a backup (small ones only). */
    fun placeTransfer(context: Context, engines: Engines, name: String, bytes: ByteArray) {
        val f = transferTarget(engines, name) ?: return
        f.parentFile?.mkdirs(); f.writeBytes(bytes)
    }
}

/**
 * What two devices share when synced (CF-90): friends, saved searches, wish list and followed
 * shows, and the common settings (search and display choices). Lists are merged (nothing is
 * lost on either side); for a common setting, the most recent change wins.
 */
object Syncs {
    /** Common settings: what the user chooses once for all their devices. */
    val COMMON = listOf(
        "theme", "dynamicColor", "blockedWords", "hideFakes", "liveSearch", "showOrigins", "searchHistoryOff", "searchSort", "hideOwned",
        "searchEmule", "searchBittorrent", "emuleSearchMode", "disabledSources", "mediaDbsOff", "savedSearchHours", "wishHours", "savedFilters",
        "startTab", "tabOrder", "quietHours", "quietFrom", "quietTo", "transferNotifications", "privateLockScreen", "profiles", "autoRules",
    )

    fun collect(engines: Engines, prefs: Prefs): Map<String, ByteArray> {
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val out = LinkedHashMap<String, ByteArray>()
        val app = engines.automation
        val all = prefs.toJson(prefs.settings.value)
        val doc = kotlinx.serialization.json.JsonObject(COMMON.mapNotNull { k -> all[k]?.let { k to it } }.toMap())
        out["reglages-communs.json"] = doc.toString().toByteArray()
        // When each common setting last changed here, so the newest wins on both sides.
        val times = COMMON.associateWith { k -> app.history.all().firstOrNull { it.path == k || it.path.startsWith("$k.") }?.at ?: 0L }
        out["reglages-dates.json"] = json.encodeToString(kotlinx.serialization.builtins.MapSerializer(kotlinx.serialization.builtins.serializer<String>(), kotlinx.serialization.builtins.serializer<Long>()), times).toByteArray()
        out["amis.tsv"] = engines.ed2k.community.friends.value.joinToString("\n") { f -> listOf(f.name, f.host, f.port, f.userHash.orEmpty(), f.group, f.alias).joinToString("\t") { it.toString().replace('\t', ' ') } }.toByteArray()
        out["recherches.json"] = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(fr.lillite.partage.SavedSearch.serializer()), engines.savedSearches.list.value).toByteArray()
        out["souhaits.json"] = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(fr.lillite.partage.wishes.Wish.serializer()), engines.wishes.wishes.value).toByteArray()
        out["series.json"] = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(fr.lillite.partage.wishes.FollowedShow.serializer()), engines.wishes.shows.value).toByteArray()
        return out
    }

    fun apply(engines: Engines, prefs: Prefs, parts: Map<String, ByteArray>) {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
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
        val theirTimes = parts["reglages-dates.json"]?.let { json.decodeFromString(kotlinx.serialization.builtins.MapSerializer(kotlinx.serialization.builtins.serializer<String>(), kotlinx.serialization.builtins.serializer<Long>()), String(it)) }.orEmpty()
        val history = engines.automation.history.all()
        val newer = COMMON.filter { k ->
            val mine = history.firstOrNull { it.path == k || it.path.startsWith("$k.") }?.at ?: 0L
            (theirTimes[k] ?: 0L) > mine && common[k] != null
        }
        if (newer.isEmpty()) return
        prefs.update { cur ->
            var doc = prefs.toJson(cur)
            newer.forEach { k -> doc = kotlinx.serialization.json.JsonObject(doc + (k to common[k]!!)) }
            runCatching { prefs.fromJson(doc) }.getOrDefault(cur)
        }
        Journal.i("Synchronisation", "Réglages communs repris de l'autre appareil : " + newer.joinToString())
    }
}
