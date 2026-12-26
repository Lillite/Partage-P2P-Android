package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.swig.add_torrent_params
import org.libtorrent4j.swig.settings_pack.bool_types
import org.libtorrent4j.swig.settings_pack.int_types
import org.libtorrent4j.swig.settings_pack.string_types
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * LH-14, LH-15: what the tunnels of the Tribler network give the anonymous BitTorrent sessions.
 * The app links it to its Tribler node; the engine stays free of IPv8.
 */
interface AnonymousTunnels {
    /** Port of a SOCKS5 server on 127.0.0.1 whose traffic goes through [hops] relays; 0 while there is none. */
    fun socksPort(hops: Int): Int

    /** LH-15: also look for (or offer, when [seeding]) [infohash] through hidden services; false when the engine refused. */
    fun joinSwarm(infohash: ByteArray, hops: Int, seeding: Boolean): Boolean

    fun leaveSwarm(infohash: ByteArray)
}

/**
 * LH-14: the anonymous torrents, one libtorrent session per number of relays (as Tribler does), each
 * one behind the SOCKS5 server of its circuits: µTP only (the tunnels carry UDP), no TCP, no local
 * discovery, no port opening, anonymous mode, every peer, tracker and DHT packet through the proxy.
 * A session listens on 127.0.0.1 only: nothing of ours is reachable but through the tunnels.
 *
 * Which torrents are anonymous, and through how many relays, is kept in « anonymes.txt » (« id hops »
 * per line), so that a restart puts them back in their session, never in the clear one; until the
 * tunnels are ready they wait ([pending]), never added elsewhere.
 */
@Suppress("TooManyFunctions") // one owner for every anonymous session, its list and its waiting torrents
internal class AnonymousSessions(
    dataDir: File,
    /** The engine's alert handler, given only the alerts of a torrent (never a session's own: its port is not ours). */
    private val torrentAlerts: AlertListener,
) {
    private val file = File(dataDir, FILE)

    /** id to number of relays, for every anonymous torrent (added or waiting). */
    private val hops = ConcurrentHashMap<String, Int>().also { m ->
        runCatching {
            if (file.isFile) file.readLines().forEach { line ->
                val parts = line.trim().split(' ')
                val n = parts.getOrNull(1)?.toIntOrNull()
                val valid = parts.size == 2 && ID.matches(parts[0])
                if (valid && n != null && n in HOPS) m[parts[0]] = n
            }
        }.onFailure { Journal.w(TAG, "Liste des torrents anonymes illisible", it) }
    }

    private val sessions = ConcurrentHashMap<Int, SessionManager>()

    /** The SOCKS5 port each session was started with: a new one (tunnels restarted) restarts it. */
    private val socksOf = ConcurrentHashMap<Int, Int>()

    /** Torrents restored or added before their tunnels were ready: added as soon as they are. */
    private val pending = ConcurrentHashMap<String, add_torrent_params>()

    /** Every alert of a torrent goes to the engine, nothing else (listen ports, DHT of the session…). */
    private val filter = object : AlertListener {
        override fun types(): IntArray? = torrentAlerts.types()

        override fun alert(alert: Alert<*>) {
            if (alert is TorrentAlert<*>) torrentAlerts.alert(alert)
        }
    }

    fun isAnonymous(id: String) = hops.containsKey(id)

    fun hopsOf(id: String): Int = hops[id] ?: 0

    fun ids(): Set<String> = hops.keys.toSet()

    fun waiting(): Set<String> = pending.keys.toSet()

    /** LH-17: the torrents waiting for their tunnels, with what is known of them (name, size). */
    fun waitingParams(): Map<String, add_torrent_params> = HashMap(pending)

    /** Marks [id] anonymous through [n] relays (kept on disk at once). */
    fun mark(id: String, n: Int) {
        require(n in HOPS) { "nombre de relais entre 1 et 3" }
        hops[id] = n
        save()
    }

    /**
     * A magnet's id changed when its file list came (v1 to the truncated v2 of a hybrid torrent): the
     * list follows, so that a restart still puts it behind the tunnels.
     */
    fun rename(old: String, new: String) {
        if (old == new) return
        val n = hops.remove(old) ?: return
        hops[new] = n
        pending.remove(old)?.let { pending[new] = it }
        save()
    }

    /** [id] was removed: forgotten everywhere. */
    fun forget(id: String) {
        pending.remove(id)
        if (hops.remove(id) != null) save()
    }

    private fun save() {
        runCatching { file.writeTextAtomically(hops.entries.sortedBy { it.key }.joinToString("") { "${it.key} ${it.value}\n" }) }
            .onFailure { Journal.w(TAG, "Liste des torrents anonymes non enregistrée", it) }
    }

    /** The torrent [id] in whichever anonymous session holds it (all of them are looked at, whatever the list says). */
    fun find(id: String): TorrentHandle? {
        val hash = runCatching { Sha1Hash.parseHex(id) }.getOrNull() ?: return null
        return sessions.values.filter { it.isRunning }.firstNotNullOfOrNull { s -> runCatching { s.find(hash) }.getOrNull()?.takeIf { it.isValid } }
    }

    private fun holder(h: TorrentHandle): SessionManager? = sessions.values.firstOrNull { s ->
        s.isRunning && runCatching { s.find(h.infoHash())?.isValid == true }.getOrDefault(false)
    }

    /** Every torrent of the anonymous sessions. */
    fun all(): List<TorrentHandle> = sessions.values.filter { it.isRunning }.flatMap { s -> runCatching { TorrentHandle.all(s.swig()) }.getOrDefault(emptyList()) }.filter { it.isValid }

    /**
     * Adds [atp] (an anonymous torrent through [n] relays) to its session, started first when the tunnels
     * have a SOCKS5 server for it; otherwise it waits in [pending]. Returns true when it was added now.
     */
    fun add(id: String, atp: add_torrent_params, n: Int, base: BtSettings, tunnels: AnonymousTunnels?): Boolean {
        val s = session(n, base, tunnels)
        if (s == null) {
            pending[id] = atp
            return false
        }
        pending.remove(id)
        s.swig().async_add_torrent(atp)
        return true
    }

    /** Removes [h] from the session that holds it. */
    fun remove(id: String, h: TorrentHandle, deleteFiles: Boolean) {
        val s = holder(h) ?: sessions[hops[id] ?: 0] ?: return
        if (deleteFiles) s.remove(h, org.libtorrent4j.swig.session_handle.delete_files) else s.remove(h)
    }

    /** LH-14: the session of [n] relays for a file list asked through the tunnels; null while they are not ready. */
    fun sessionFor(n: Int, base: BtSettings, tunnels: AnonymousTunnels?): SessionManager? = session(n.coerceIn(HOPS), base, tunnels)

    /** The session of [n] relays, started (or restarted on a new SOCKS5 port) when the tunnels have one; null otherwise. */
    private fun session(n: Int, base: BtSettings, tunnels: AnonymousTunnels?): SessionManager? {
        val socks = tunnels?.let { runCatching { it.socksPort(n) }.getOrDefault(0) } ?: 0
        val running = sessions[n]?.takeIf { it.isRunning }
        if (socks <= 0) return null
        if (running != null && socksOf[n] == socks) return running
        if (running != null) {
            // the tunnels came back on another port: the session follows (its torrents are added again by [refresh])
            Journal.i(TAG, "Tunnels à $n relais sur un nouveau port SOCKS5 : session anonyme rouverte")
            running.applySettings(pack(base, socks, limits))
            socksOf[n] = socks
            return running
        }
        val s = SessionManager(false)
        s.addListener(filter)
        val params = SessionParams()
        params.settings = pack(base, socks, limits)
        CaCertificates.install()
        s.start(params)
        // started while everything is paused (pause button, schedule, network rule): paused too
        if (paused) runCatching { s.pause() }
        sessions[n] = s
        socksOf[n] = socks
        Journal.i(TAG, "Session anonyme à $n relais démarrée (SOCKS5 127.0.0.1:$socks)")
        return s
    }

    /**
     * Once a second from the engine: the waiting torrents go to their session as soon as their tunnels
     * are ready; a session whose tunnels changed port follows them. Returns the ids added now.
     */
    fun refresh(base: BtSettings, tunnels: AnonymousTunnels?): List<String> {
        HOPS.forEach { n -> if (sessions[n]?.isRunning == true) session(n, base, tunnels) }
        if (pending.isEmpty()) return emptyList()
        val added = ArrayList<String>()
        pending.entries.toList().forEach { (id, atp) ->
            val n = hops[id] ?: run {
                pending.remove(id)
                return@forEach
            }
            val s = session(n, base, tunnels) ?: return@forEach
            if (pending.remove(id) != null) {
                s.swig().async_add_torrent(atp)
                added += id
            }
        }
        return added
    }

    /** The settings of each running session again (rates, connections…), proxy kept. */
    fun apply(base: BtSettings) {
        sessions.forEach { (n, s) -> if (s.isRunning) socksOf[n]?.let { s.applySettings(pack(base, it, limits)) } }
    }

    /**
     * Each session's share of the global rates (download, upload in bytes/s; 0 unlimited), set by the
     * engine from its effective limits (schedule, alternative rates, automation): the clear session and the
     * anonymous ones together never go past what the user chose.
     */
    @Volatile var limits: Pair<Int, Int> = 0 to 0
        private set

    fun setLimits(dl: Int, ul: Int) {
        if (limits == dl to ul) return
        limits = dl to ul
        val p = SettingsPack()
        p.setInteger(int_types.download_rate_limit.swigValue(), dl)
        p.setInteger(int_types.upload_rate_limit.swigValue(), ul)
        sessions.values.forEach { if (it.isRunning) runCatching { it.applySettings(p) } }
    }

    /** How many anonymous sessions run (the global rates are shared with them). */
    fun runningCount() = sessions.values.count { it.isRunning }

    @Volatile private var paused = false

    /** LH-14: the general pause (button, schedule, network rules, kill switch) holds the anonymous torrents too. */
    fun pause() {
        paused = true
        sessions.values.forEach { if (it.isRunning) runCatching { it.pause() } }
    }

    fun resume() {
        paused = false
        sessions.values.forEach { if (it.isRunning) runCatching { it.resume() } }
    }

    /** Closes every anonymous session (their resume data were asked for and written by the engine before). */
    fun stop() {
        sessions.values.forEach { s ->
            runCatching { s.removeListener(filter) }
            runCatching { s.stop() }
        }
        sessions.clear()
        socksOf.clear()
        paused = false
    }

    /** Download and upload rates of the anonymous sessions, bytes per second. */
    fun rates(): Pair<Long, Long> = sessions.values.filter { it.isRunning }.fold(0L to 0L) { (d, u), s ->
        (d + runCatching { s.downloadRate() }.getOrDefault(0L)) to (u + runCatching { s.uploadRate() }.getOrDefault(0L))
    }

    companion object {
        const val FILE = "anonymes.txt"
        val HOPS = 1..3
        private const val TAG = "BitTorrent"
        private val ID = Regex("[0-9a-f]{40}")

        /**
         * The settings of an anonymous session: the user's (rates, connections, queue…) with everything that
         * could leave beside the tunnels shut, as Tribler does for its sessions with relays.
         */
        fun pack(base: BtSettings, socks: Int, limits: Pair<Int, Int> = base.downloadLimit to base.uploadLimit): SettingsPack {
            val p = base.copy(
                downloadLimit = limits.first,
                uploadLimit = limits.second,
                proxyType = ProxyType.NONE,
                i2pBuiltIn = false,
                networkInterface = "",
                listenPort = 0,
                anonymousMode = true,
                rawOverrides = emptyMap(),
            ).toSettingsPack()
            fun b(k: bool_types, v: Boolean) = p.setBoolean(k.swigValue(), v)
            fun i(k: int_types, v: Int) = p.setInteger(k.swigValue(), v)
            fun s(k: string_types, v: String) = p.setString(k.swigValue(), v)
            // with a SOCKS5 proxy libtorrent listens through the proxy, not on this address: nothing listens
            // on the Internet either way (µTP is carried by the UDP association of the tunnels)
            s(string_types.listen_interfaces, "127.0.0.1:0")
            s(string_types.outgoing_interfaces, "")
            // libtorrent proxy_type_t: 2 = socks5 (the tunnels ask for no password)
            i(int_types.proxy_type, 2)
            s(string_types.proxy_hostname, "127.0.0.1")
            i(int_types.proxy_port, socks)
            s(string_types.proxy_username, "")
            s(string_types.proxy_password, "")
            b(bool_types.proxy_peer_connections, true)
            b(bool_types.proxy_tracker_connections, true)
            b(bool_types.proxy_hostnames, true)
            b(bool_types.anonymous_mode, true)
            b(bool_types.enable_outgoing_tcp, false)
            b(bool_types.enable_incoming_tcp, false)
            b(bool_types.enable_outgoing_utp, true)
            b(bool_types.enable_incoming_utp, true)
            b(bool_types.enable_lsd, false)
            b(bool_types.enable_upnp, false)
            b(bool_types.enable_natpmp, false)
            b(bool_types.enable_dht, true)
            b(bool_types.allow_i2p_mixed, false)
            // no WebRTC offer at all: a WebTorrent connection would leave beside the circuit (RS-28)
            i(int_types.max_webtorrent_offers, 0)
            // our own address is never offered to peers nor to trackers
            s(string_types.announce_ip, "")
            return p
        }
    }
}
