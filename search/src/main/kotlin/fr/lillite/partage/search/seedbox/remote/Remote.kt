package fr.lillite.partage.search.seedbox.remote

import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxKind
import fr.lillite.partage.search.seedbox.Seedboxes
import okhttp3.OkHttpClient

/**
 * LE-37..LE-45: driving a torrent client of a PC, a NAS or a seedbox from the phone, through its own
 * Web API: qBittorrent (Web API 2.x, also another phone running Partage P2P, which speaks the same
 * API since LE-14) and Transmission (JSON-RPC 2.0 of 4.1, the older RPC before). Pure Kotlin, no
 * Android: the future desktop version uses it as it is.
 */
enum class RemoteState {
    DOWNLOADING, SEEDING, STOPPED, QUEUED, CHECKING, STALLED, METADATA, MOVING, ERROR, UNKNOWN;

    /** Stopped by the user (start shown), as opposed to running or waiting. */
    val stopped: Boolean get() = this == STOPPED
}

/** One torrent on the remote client. [progress] 0..1, rates in bytes/s, [eta] in seconds (null: unknown or none). */
data class RemoteTorrent(
    val hash: String,
    val name: String,
    val size: Long,
    val progress: Double,
    val down: Long,
    val up: Long,
    val state: RemoteState,
    val eta: Long? = null,
    val peers: Int = 0,
    val seeds: Int = 0,
    val ratio: Double = 0.0,
    val addedOn: Long = 0,
    val category: String = "",
    val error: String = "",
) {
    /** Whole on the remote disk: what LE-45 waits for. */
    val complete: Boolean get() = progress >= 1.0 && state != RemoteState.CHECKING && state != RemoteState.METADATA
}

/** The client as a whole: its version, current rates, global limits (0 = none) and the alternative speed (« tortue »). */
data class RemoteStatus(
    val version: String,
    val down: Long,
    val up: Long,
    val downLimit: Long = 0,
    val upLimit: Long = 0,
    val altSpeed: Boolean = false,
    val freeSpace: Long? = null,
    /** The protocol spoken, shown next to the version (« JSON-RPC 2.0 » for Transmission 4.1 and later). */
    val protocol: String = "",
)

enum class RemotePriority { SKIP, LOW, NORMAL, HIGH }

data class RemoteFile(val index: Int, val name: String, val size: Long, val progress: Double, val priority: RemotePriority)

/** A tracker's state, in the order qBittorrent numbers them; the page translates it. */
enum class RemoteTrackerState { DISABLED, NOT_CONTACTED, WORKING, UPDATING, NOT_WORKING, UNKNOWN }

data class RemoteTracker(val url: String, val status: RemoteTrackerState, val peers: Int, val seeds: Int, val message: String)

data class RemotePeer(val address: String, val client: String, val progress: Double, val down: Long, val up: Long, val flags: String)

/** LE-39 and LE-40: everything the page « Clients distants » does on one client. Limits are bytes/s, 0 = none. */
@Suppress("TooManyFunctions") // the verbs of a client's API, each with its own call
interface RemoteClient {
    /** The file priorities this client knows (qBittorrent has no « low »). */
    val priorities: List<RemotePriority> get() = RemotePriority.entries

    suspend fun status(): RemoteStatus

    suspend fun torrents(): List<RemoteTorrent>

    suspend fun addMagnet(magnet: String, options: fr.lillite.partage.search.seedbox.SendOptions)

    suspend fun addTorrent(bytes: ByteArray, fileName: String, options: fr.lillite.partage.search.seedbox.SendOptions)

    suspend fun start(hashes: List<String>)

    suspend fun stop(hashes: List<String>)

    suspend fun remove(hashes: List<String>, deleteFiles: Boolean)

    suspend fun recheck(hashes: List<String>)

    suspend fun reannounce(hashes: List<String>)

    suspend fun setTorrentLimits(hashes: List<String>, down: Long, up: Long)

    suspend fun setGlobalLimits(down: Long, up: Long)

    suspend fun setAltSpeed(on: Boolean)

    suspend fun files(hash: String): List<RemoteFile>

    suspend fun setPriority(hash: String, indexes: List<Int>, priority: RemotePriority)

    suspend fun trackers(hash: String): List<RemoteTracker>

    suspend fun peers(hash: String): List<RemotePeer>
}

object Remotes {
    /** The kinds of client that can be driven (the others only receive torrents, as before). */
    val DRIVEN = setOf(SeedboxKind.QBITTORRENT, SeedboxKind.TRANSMISSION)

    /**
     * The client for [config], or null when its kind cannot be driven. [pin] is the SHA-256 of a
     * certificate the user trusted (LE-44); the connection goes through the app's proxy and VPN cut
     * like every other request ([Seedboxes.defaultHttp]).
     */
    fun client(config: SeedboxConfig, pin: String = config.certPin, http: OkHttpClient = Seedboxes.defaultHttp): RemoteClient? {
        val base = Seedboxes.baseUrl(config.url)
        val h = RemoteTls.pinned(http, pin)
        return when (config.kind) {
            SeedboxKind.QBITTORRENT -> QbtRemote(config, base, h)
            SeedboxKind.TRANSMISSION -> TransmissionRemote(config, base, h)
            else -> null
        }
    }
}
