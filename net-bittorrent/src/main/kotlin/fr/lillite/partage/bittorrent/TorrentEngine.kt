package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.EngineStatus
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.TransferEngine
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.libtorrent4j.AlertListener
import org.libtorrent4j.AnnounceEntry
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.Vectors
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import org.libtorrent4j.swig.add_torrent_params
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.session_handle
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * BitTorrent engine. Keeps the DHT routing table and every torrent's resume data
 * on disk, so a restart resumes at once without re-checking or re-bootstrapping.
 */
class TorrentEngine(
    private val dataDir: File,
    private val downloadDir: File,
    settings: BtSettings = BtSettings(),
) : TransferEngine {
    override val network = NetworkId.BITTORRENT

    private val session = SessionManager(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var ticker: Job? = null
    private val resumeDir = File(dataDir, "resume").apply { mkdirs() }
    private val stateFile = File(dataDir, "session.state")
    private val errors = ConcurrentHashMap<String, String>()
    private val lastBoost = ConcurrentHashMap<String, Long>()
    private val boosted = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var fallback: List<String> = Trackers.builtIn
    @Volatile var settings: BtSettings = settings
        private set

    /** Port actually used this session (differs from the setting when it is 0 or random). */
    @Volatile private var sessionPort: Int = 0

    private val _status = MutableStateFlow(EngineStatus(false, "BitTorrent arrêté"))
    override val status: StateFlow<EngineStatus> = _status.asStateFlow()
    private val _transfers = MutableStateFlow<List<TransferInfo>>(emptyList())
    override val transfers: StateFlow<List<TransferInfo>> = _transfers.asStateFlow()

    private val listener = object : AlertListener {
        override fun types() = intArrayOf(
            AlertType.ADD_TORRENT.swig(),
            AlertType.SAVE_RESUME_DATA.swig(),
            AlertType.TORRENT_ERROR.swig(),
            AlertType.TORRENT_FINISHED.swig(),
            AlertType.METADATA_RECEIVED.swig(),
            AlertType.TORRENT_REMOVED.swig(),
        )

        override fun alert(alert: Alert<*>) {
            when (alert) {
                is AddTorrentAlert -> {
                    val err = alert.error()
                    if (err.isError) return
                    val h = alert.handle()
                    if (h.isValid) {
                        applyPerTorrent(h)
                        h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                    }
                }
                is SaveResumeDataAlert -> writeResume(alert)
                is TorrentErrorAlert -> errors[idOf(alert.handle())] = alert.error().message
                else -> {
                    val h = (alert as? org.libtorrent4j.alerts.TorrentAlert<*>)?.handle()
                    if (h != null && h.isValid && alert.type() != AlertType.TORRENT_REMOVED) {
                        h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                    }
                }
            }
        }
    }

    override fun start() {
        if (session.isRunning) return
        dataDir.mkdirs(); downloadDir.mkdirs()
        val params = if (stateFile.isFile) runCatching { SessionParams(stateFile.readBytes()) }.getOrNull() else null
        val sp = params ?: SessionParams()
        sessionPort = when {
            settings.randomPortOnStart || settings.listenPort == 0 -> (49152..65535).random()
            else -> settings.listenPort
        }
        sp.settings = effectivePack()
        session.addListener(listener)
        session.start(sp)
        session.applySettings(effectivePack())
        restoreTorrents()
        scope.launch(Dispatchers.IO) { fallback = Trackers.load(File(dataDir, "trackers.txt"), settings.fallbackTrackersUrl) }
        ticker = scope.launch { tick() }
    }

    override fun stop() {
        if (!session.isRunning) return
        ticker?.cancel()
        saveAllResume()
        runCatching { stateFile.writeBytes(session.saveState()) }
        session.removeListener(listener)
        session.stop()
        _status.value = EngineStatus(false, "BitTorrent arrêté")
    }

    fun close() { stop(); scope.cancel() }

    fun apply(newSettings: BtSettings) {
        val portChanged = newSettings.listenPort != settings.listenPort && newSettings.listenPort != 0
        settings = newSettings
        if (portChanged) sessionPort = newSettings.listenPort
        if (session.isRunning) {
            session.applySettings(effectivePack())
            forEachHandle { applyPerTorrent(it) }
        }
    }

    private fun effectivePack() = settings.copy(listenPort = sessionPort).toSettingsPack()

    /** Limits that libtorrent keeps per torrent rather than per session. */
    private fun applyPerTorrent(h: TorrentHandle) {
        h.swig().set_max_connections(settings.connectionsPerTorrent)
        h.swig().set_max_uploads(settings.uploadSlotsPerTorrent)
    }

    private fun forEachHandle(block: (TorrentHandle) -> Unit) {
        session.swig().get_torrents().map { TorrentHandle(it) }.filter { it.isValid }.forEach { runCatching { block(it) } }
    }

    override fun accepts(link: ParsedLink) = link is ParsedLink.Magnet || link is ParsedLink.TorrentUrl

    override suspend fun add(link: ParsedLink): String = withContext(Dispatchers.IO) {
        check(session.isRunning) { "BitTorrent n'est pas démarré" }
        when (link) {
            is ParsedLink.Magnet -> {
                val ec = error_code()
                val atp = libtorrent.parse_magnet_uri(link.raw, ec)
                if (ec.value() != 0) error("Lien magnet invalide : " + ec.message())
                addParams(atp)
            }
            is ParsedLink.TorrentUrl -> addTorrentBytes(fetchTorrent(link.url))
            else -> error("Lien non pris en charge par BitTorrent")
        }
    }

    /** Adds a .torrent file's content (opened from the phone or downloaded). */
    suspend fun addTorrentBytes(data: ByteArray): String = withContext(Dispatchers.IO) {
        check(session.isRunning) { "BitTorrent n'est pas démarré" }
        require(data.size <= 10 * 1024 * 1024 && data.firstOrNull() == 'd'.code.toByte()) { "Ce n'est pas un fichier .torrent" }
        val ec = error_code()
        val atp = add_torrent_params.load_torrent_buffer(Vectors.bytes2byte_vector(data), ec)
        if (ec.value() != 0) error("Fichier .torrent invalide : " + ec.message())
        addParams(atp)
    }

    private fun addParams(atp: add_torrent_params): String {
        atp.save_path = downloadDir.absolutePath
        var flags = atp.flags.or_(TorrentFlags.AUTO_MANAGED).or_(TorrentFlags.APPLY_IP_FILTER)
            .and_(TorrentFlags.PAUSED.inv())
        if (!settings.pex) flags = flags.or_(TorrentFlags.DISABLE_PEX)
        atp.flags = flags
        // v1 hash, or the truncated v2 hash for v2-only torrents: libtorrent's own torrent id.
        val hash = atp.info_hashes.get_best().to_hex()
        if (session.find(Sha1Hash.parseHex(hash))?.isValid == true) return hash
        session.swig().async_add_torrent(atp)
        return hash
    }

    override fun pause(id: String) { handle(id)?.let { it.unsetFlags(TorrentFlags.AUTO_MANAGED); it.pause(); it.saveResumeData(TorrentHandle.SAVE_INFO_DICT) } }

    override fun resume(id: String) { handle(id)?.let { it.setFlags(TorrentFlags.AUTO_MANAGED); it.resume() } }

    override fun remove(id: String, deleteFiles: Boolean) {
        val h = handle(id) ?: return
        if (deleteFiles) session.remove(h, session_handle.delete_files) else session.remove(h)
        File(resumeDir, "$id.resume").delete()
        errors.remove(id); lastBoost.remove(id); boosted.remove(id)
    }

    /** Downloads the pieces in order, so a video can be played while it arrives. */
    fun setSequential(id: String, on: Boolean) {
        handle(id)?.let { if (on) it.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD) else it.unsetFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD) }
    }

    fun magnetOf(id: String): String? = handle(id)?.makeMagnetUri()

    private fun handle(id: String): TorrentHandle? = runCatching { session.find(Sha1Hash.parseHex(id)) }.getOrNull()?.takeIf { it.isValid }

    private fun idOf(h: TorrentHandle): String = h.swig().info_hashes().get_best().to_hex()

    private suspend fun tick() {
        var n = 0
        while (scope.isActive) {
            runCatching { refresh(boost = n % 30 == 0) }
            if (n % 300 == 299) saveAllResume()
            n++
            delay(1000)
        }
    }

    private fun refresh(boost: Boolean) {
        val handles = session.swig().get_torrents().map { TorrentHandle(it) }.filter { it.isValid }
        val list = handles.map { h ->
            val s = h.status()
            val id = idOf(h)
            if (boost) boostIfStarving(id, h, s)
            TransferInfo(
                id = id,
                network = NetworkId.BITTORRENT,
                name = s.name().ifBlank { id },
                state = stateOf(s, id),
                totalBytes = s.totalWanted(),
                doneBytes = s.totalWantedDone(),
                downRate = s.downloadPayloadRate().toLong(),
                upRate = s.uploadPayloadRate().toLong(),
                peers = s.numPeers(),
                seeds = s.numSeeds(),
                etaSeconds = s.downloadPayloadRate().takeIf { it > 0 }?.let { (s.totalWanted() - s.totalWantedDone()) / it },
                error = errors[id],
            )
        }
        _transfers.value = list
        _status.value = EngineStatus(
            running = true,
            headline = "BitTorrent actif · ${session.dhtNodes()} nœuds DHT",
            details = listOf(
                "Réception " + Format.rate(session.downloadRate()) + " · envoi " + Format.rate(session.uploadRate()),
                if (session.isFirewalled) "Port entrant fermé : les pairs ne peuvent pas vous contacter directement" else "Port entrant ouvert",
                "Port $sessionPort · profil « ${settings.profile.label} » · chiffrement " + when (settings.encryption) {
                    Encryption.DISABLED -> "désactivé"
                    Encryption.PREFERRED -> "préféré"
                    Encryption.REQUIRED -> "obligatoire"
                },
            ),
        )
    }

    private fun stateOf(s: TorrentStatus, id: String): TransferState {
        if (errors.containsKey(id)) return TransferState.ERROR
        val paused = s.flags().and_(TorrentFlags.PAUSED).non_zero()
        return when (s.state()) {
            TorrentStatus.State.CHECKING_FILES, TorrentStatus.State.CHECKING_RESUME_DATA -> TransferState.CHECKING
            TorrentStatus.State.DOWNLOADING_METADATA -> if (paused) TransferState.PAUSED else TransferState.METADATA
            TorrentStatus.State.DOWNLOADING -> when {
                paused -> TransferState.PAUSED
                s.downloadPayloadRate() == 0 && s.numPeers() == 0 -> TransferState.STALLED
                else -> TransferState.DOWNLOADING
            }
            TorrentStatus.State.FINISHED, TorrentStatus.State.SEEDING -> if (paused) TransferState.FINISHED else TransferState.SEEDING
            else -> TransferState.QUEUED
        }
    }

    /**
     * A torrent with few peers: announce again on the DHT, local discovery and every
     * tracker, and — for public torrents only — add well-known public trackers.
     * Respects a 5-minute pause between attempts so trackers do not ban us.
     */
    private fun boostIfStarving(id: String, h: TorrentHandle, s: TorrentStatus) {
        val downloading = s.state() == TorrentStatus.State.DOWNLOADING || s.state() == TorrentStatus.State.DOWNLOADING_METADATA
        if (!downloading || s.flags().and_(TorrentFlags.PAUSED).non_zero()) return
        if (s.numPeers() >= settings.boostBelowPeers) return
        val now = System.currentTimeMillis()
        if (now - (lastBoost[id] ?: 0) < settings.boostIntervalMinutes.coerceAtLeast(1) * 60_000L) return
        lastBoost[id] = now
        val isPrivate = h.torrentFile()?.isPrivate == true
        if (!isPrivate && settings.addFallbackTrackers && boosted.add(id)) {
            val existing = h.trackers().map { it.url() }.toSet()
            fallback.filter { it !in existing }.forEach { h.addTracker(AnnounceEntry(it)) }
        }
        h.forceDHTAnnounce()
        h.forceLSDAnnounce()
        h.forceReannounce(0, -1, TorrentHandle.IGNORE_MIN_INTERVAL)
    }

    private fun writeResume(alert: SaveResumeDataAlert) {
        runCatching {
            val id = idOf(alert.handle())
            val bytes = org.libtorrent4j.AddTorrentParams.writeResumeDataBuf(alert.params())
            val tmp = File(resumeDir, "$id.tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(File(resumeDir, "$id.resume"))
        }
    }

    private fun saveAllResume() {
        forEachHandle { if (it.needSaveResumeData()) it.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
    }

    private fun restoreTorrents() {
        resumeDir.listFiles { f -> f.name.endsWith(".resume") }?.forEach { f ->
            val ec = error_code()
            val atp = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(f.readBytes()), ec)
            if (ec.value() == 0) {
                if (atp.save_path.isNullOrEmpty()) atp.save_path = downloadDir.absolutePath
                session.swig().async_add_torrent(atp)
            } else {
                f.renameTo(File(f.path + ".bad"))
            }
        }
    }

    /** Fetches a .torrent over HTTP(S) with strict limits: no redirects to other schemes, 10 MiB max. */
    private fun fetchTorrent(url: String): ByteArray {
        var target = URI(url)
        repeat(5) {
            require(target.scheme == "https" || target.scheme == "http") { "Adresse non prise en charge" }
            val c = target.toURL().openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "PartageP2P")
            try {
                when (c.responseCode) {
                    in 300..399 -> {
                        val loc = c.getHeaderField("Location") ?: error("Redirection sans adresse")
                        if (loc.startsWith("magnet:")) error("Ce lien mène à un magnet : ajoutez-le directement")
                        target = target.resolve(loc)
                        return@repeat
                    }
                    200 -> {
                        val data = c.inputStream.use { it.readNBytes(10 * 1024 * 1024 + 1) }
                        require(data.size <= 10 * 1024 * 1024) { "Fichier .torrent trop gros" }
                        require(data.isNotEmpty() && data[0] == 'd'.code.toByte()) { "Ce n'est pas un fichier .torrent" }
                        return data
                    }
                    else -> error("Le serveur a répondu HTTP ${c.responseCode}")
                }
            } finally {
                c.disconnect()
            }
        }
        error("Trop de redirections")
    }
}
