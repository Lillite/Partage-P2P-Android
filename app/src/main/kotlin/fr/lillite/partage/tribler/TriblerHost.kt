package fr.lillite.partage.tribler

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.TriblerStopReason
import fr.lillite.partage.bittorrent.triblerStopReason
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.security.PrivateStore
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/** LH-11: why the Tribler node is stopped, for its section of « Connexion avancée ». */
enum class TriblerStopKind { BT_STOPPED, KILL_SWITCH, SETTINGS, NO_INTERFACE, NO_IPV4, PORT_BUSY }

data class TriblerBlock(val kind: TriblerStopKind, val text: String, val reason: TriblerStopReason? = null, val port: Int = 0)

/** What the screen shows: the node's status when it runs, else why it is stopped. */
data class TriblerView(val status: TriblerNode.Status?, val block: TriblerBlock?, val tunnels: TunnelView? = null)

/**
 * LH-17: the tunnels as the screen shows them: off (and why), or what runs. [ourRate] is what our
 * circuits carry now, [carriedRate] what we carry for others (both bytes per second).
 */
data class TunnelView(
    val running: Boolean,
    val missing: String? = null,
    val counts: fr.lillite.partage.tribler.tunnels.TunnelCounts = fr.lillite.partage.tribler.tunnels.TunnelCounts(),
    val flags: Int = 0,
    val hold: fr.lillite.partage.tribler.tunnels.RelayHold? = fr.lillite.partage.tribler.tunnels.RelayHold.OFF,
    val ourRate: Long = 0,
    val carriedRate: Long = 0,
    /** LH-18: searches leave through a circuit (tunnels running and the setting on). */
    val searchThroughTunnels: Boolean = false,
)

/**
 * LH-7 to LH-11: the Tribler node of the app. Runs while BitTorrent runs and the settings allow it;
 * stopped at once by the kill switch (its gate also refuses every packet meanwhile); its key and its
 * port are drawn once and kept, so that Tribler peers know us again from one start to the next.
 * The key is sealed by the Android Keystore (« partage-tribler »); a lost seal draws a new key.
 */
class TriblerHost(
    private val dir: File,
    private val settings: () -> BtSettings,
    private val btRunning: () -> Boolean,
    private val killSwitch: () -> String?,
    private val takenPorts: () -> Set<Int>,
    private val prepare: (DatagramSocket) -> Unit,
    /** Where to listen: BitTorrent's chosen interface (its IPv4 address), or null for any; empty: the chosen interface is absent. */
    private val bindAddress: () -> List<InetAddress?>,
    /** The chosen interface, as written in BitTorrent's settings (a change restarts the node). */
    private val chosenInterface: () -> String,
    private val version: String,
    private val sealer: fr.lillite.partage.ed2k.SecretSealer?,
    /** LH-16: on Wi-Fi or Ethernet now, and charging: the relay for others needs both by default. */
    private val onWifi: () -> Boolean = { false },
    private val charging: () -> Boolean = { false },
    /** DG-62: the networks are starting: BitTorrent not up yet is no stop to write down. */
    private val starting: () -> Boolean = { false },
    /** LH-13: the socket the gate opened, as a file descriptor the tunnel engine takes over (Android: a dup). */
    private val descriptor: ((DatagramSocket) -> Int)? = null,
    /** LH-14: the tunnel engine of the node now (null: none), for the anonymous BitTorrent sessions. */
    private val onTunnels: (fr.lillite.partage.tribler.tunnels.TunnelTransport?) -> Unit = {},
) {
    /** LH-16: what we do for others, from the settings, the network, the charger and the ceiling. */
    private val policy = fr.lillite.partage.tribler.tunnels.RelayPolicy()

    @Volatile private var relayFlags = 0

    /** LH-17: the rate of our circuits, from their byte sums between two looks. */
    @Volatile private var ourRate = 0L

    private var lastOur = -1L

    private var lastOurAt = 0L

    @Volatile private var node: TriblerNode? = null

    @Volatile private var block: TriblerBlock? = null

    private val notice = fr.lillite.partage.core.StopNotice()

    @Volatile private var running: Want? = null

    /** What the running node was started with: any change restarts it. */
    private data class Want(val port: Int, val storeSize: Int, val maxPeers: Int, val bind: InetAddress?, val chosen: String, val tunnels: Boolean)

    fun view(): TriblerView {
        val n = node
        return TriblerView(n?.status()?.takeIf { it.running }, block, tunnelView(n))
    }

    private fun tunnelView(n: TriblerNode?): TunnelView {
        val missing = fr.lillite.partage.tribler.tunnels.TunnelTransports.unavailable()?.let { it.message ?: it.javaClass.simpleName }
        val engine = n?.tunnelEngine() ?: return TunnelView(false, missing)
        return TunnelView(true, null, engine.counts(), relayFlags, policy.hold, ourRate, policy.carriedPerSecond, settings().triblerSearchThroughTunnels)
    }

    /** LH-16, LH-17: the relay's flags again, and our circuits' rate (every [apply], so every 15 s). */
    private fun followTunnels(s: BtSettings) {
        val engine = node?.tunnelEngine()
        val counts = engine?.counts() ?: fr.lillite.partage.tribler.tunnels.TunnelCounts()
        val now = System.currentTimeMillis()
        val rules = fr.lillite.partage.tribler.tunnels.RelayRules(s.triblerRelay, s.triblerExit, s.triblerRelayWifiCharging, s.triblerRelayCeilingKiB)
        relayFlags = policy.flags(rules, onWifi(), charging(), counts, now)
        if (lastOur >= 0 && now > lastOurAt) ourRate = (counts.ourBytes - lastOur).coerceAtLeast(0) * 1000 / (now - lastOurAt)
        lastOur = counts.ourBytes
        lastOurAt = now
    }

    /** The running node, for the search; null when stopped. */
    fun current(): TriblerNode? = node

    @Synchronized fun apply() {
        val s = settings()
        val binds = bindAddress()
        val why = blocked(s, binds)
        val n = node
        val tunnels = s.triblerTunnels && fr.lillite.partage.tribler.tunnels.TunnelTransports.unavailable() == null
        val want = Want(port(s), s.triblerStoreSize, s.triblerMaxPeers, binds.firstOrNull { it == null || it is java.net.Inet4Address }, chosenInterface(), tunnels)
        followTunnels(s)
        if (n != null && (why != null || want != running)) {
            runCatching { onTunnels(null) }
            runCatching { n.close() }
            node = null
            running = null
        }
        if (!starting() && notice.say(why?.text, why?.kind == TriblerStopKind.BT_STOPPED)) Journal.i("Tribler", "Nœud Tribler à l'arrêt : ${why?.text}")
        block = why
        if (why == null && node == null) start(want)
    }

    private fun blocked(s: BtSettings, binds: List<InetAddress?>): TriblerBlock? {
        val kill = killSwitch()
        val reason = s.triblerStopReason()
        // IPv8 speaks IPv4 here: an interface with IPv6 only (or BitTorrent set to IPv6 only) gives it nothing
        return when {
            !btRunning() -> TriblerBlock(TriblerStopKind.BT_STOPPED, "BitTorrent arrêté")
            kill != null -> TriblerBlock(TriblerStopKind.KILL_SWITCH, kill)
            reason != null -> TriblerBlock(TriblerStopKind.SETTINGS, reason.text, reason)
            binds.isEmpty() -> TriblerBlock(TriblerStopKind.NO_INTERFACE, "interface choisie pour BitTorrent absente : en attente")
            binds.none { it == null || it is java.net.Inet4Address } -> TriblerBlock(TriblerStopKind.NO_IPV4, "aucune adresse IPv4 sur l'interface choisie")
            else -> null
        }
    }

    private fun start(want: Want) {
        val port = want.port
        val gate = object : Ipv8Gate {
            override fun canSend() = killSwitch() == null
            override fun socket(port: Int): DatagramSocket {
                val socket = DatagramSocket(null)
                try {
                    prepare(socket)
                    socket.bind(InetSocketAddress(want.bind, port))
                } catch (e: java.io.IOException) {
                    socket.close()
                    throw e
                }
                return socket
            }
        }
        // LH-13: with the tunnels, one socket for both (the engine takes it over); our flags follow the relay rules
        // LH-18: searches through a circuit of the same length as an anonymous torrent's, while the setting says so
        val tunnels = if (want.tunnels) {
            fr.lillite.partage.tribler.TunnelOptions(
                flags = { relayFlags },
                descriptor = descriptor,
                searchThroughTunnels = { settings().triblerSearchThroughTunnels },
                searchHops = { settings().triblerHops },
            )
        } else {
            null
        }
        val n = TriblerNode(key(), port, gate, answerOthers = { settings().triblerAnswer }, version = version, storeCapacity = want.storeSize, maxPeers = want.maxPeers, tunnels = tunnels, storeFile = File(dir, STORE_FILE))
        runCatching { n.start() }
            .onSuccess {
                node = n
                running = want
                failures = 0
                lastOur = -1
                Journal.i("Tribler", "Nœud Tribler en marche sur le port UDP $port" + if (tunnels != null) ", tunnels anonymes prêts" else "")
                runCatching { onTunnels(n.tunnelEngine()) }
            }
            .onFailure { e ->
                runCatching { n.close() }
                // only a port really taken counts towards drawing another (an absent network does not)
                // a VPN address gone between the check and bind() also says BindException: not a taken port
                val stillThere = want.bind == null || runCatching { java.net.NetworkInterface.getByInetAddress(want.bind) != null }.getOrDefault(false)
                val busy = e is java.net.BindException && stillThere
                block = if (busy) {
                    TriblerBlock(TriblerStopKind.PORT_BUSY, "port UDP $port indisponible", port = port)
                } else {
                    TriblerBlock(TriblerStopKind.NO_INTERFACE, "réseau de l'interface choisie indisponible : ${e.message}")
                }
                if (busy && ++failures >= REDRAW_AFTER && settings().triblerPort == 0) {
                    failures = 0
                    kept = null
                    File(dir, PORT_FILE).delete()
                }
                Journal.w("Tribler", "Nœud Tribler non démarré sur le port $port", e)
            }
    }

    @Volatile private var failures = 0

    @Volatile private var kept: Int? = null

    /** The chosen port, or one drawn once (free, away from the other networks') and kept in a file. */
    private fun port(s: BtSettings): Int {
        if (s.triblerPort in 1..65_535) return s.triblerPort
        kept?.let { return it }
        val file = File(dir, PORT_FILE)
        val taken = takenPorts() - setOfNotNull(running?.port)
        val k = file.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()?.takeIf { it in fr.lillite.partage.i2p.I2pPorts.RANGE && it !in taken }
        if (k != null) return k.also { kept = it }
        val p = fr.lillite.partage.i2p.I2pPorts.draw(taken)
        runCatching { file.writeTextAtomically(p.toString()) }.onFailure { Journal.w("Tribler", "Port de Tribler non enregistré (gardé jusqu'à la fermeture de l'appli)", it) }
        kept = p
        return p
    }

    private fun key(): Ipv8PrivateKey {
        val file = File(dir, KEY_FILE)
        fun read() = runCatching {
            val raw = file.readBytes()
            Ipv8PrivateKey.fromBin(sealer?.open(raw) ?: raw)
        }.getOrNull()
        read()?.let { return it }
        val k = Ipv8PrivateKey.generate()
        runCatching {
            // sealed first: with the Keystore still failing, the old key stays where it is
            val bytes = sealer?.seal(k.bin) ?: k.bin
            // sealing works: so may opening, after an error that has passed
            read()?.let { return it }
            if (file.isFile) Journal.w("Tribler", "Clé Tribler illisible : une nouvelle est tirée")
            check(PrivateStore.keepUnreadable(file)) { "ancienne clé illisible, gardée" }
            file.writeBytesAtomically(bytes)
        }.onFailure { Journal.w("Tribler", "Clé Tribler non enregistrée", it) }
        return k
    }

    /** The VPN came, went or changed: a socket tied to an interface is opened again on the network of now. */
    @Synchronized fun networkChanged() {
        // apply() restarts only when the address to listen on changed: the store and peers stay otherwise
        apply()
    }

    @Synchronized fun close() {
        runCatching { onTunnels(null) }
        runCatching { node?.close() }
        node = null
        running = null
    }

    companion object {
        const val KEY_FILE = "tribler-cle.bin"
        const val PORT_FILE = "tribler-port.txt"

        /** BD-4: the torrents Tribler told us, kept between two runs (compressed, about 3 Mio for 20 000). */
        const val STORE_FILE = "tribler-torrents.bin"
        private const val REDRAW_AFTER = 3
    }
}
