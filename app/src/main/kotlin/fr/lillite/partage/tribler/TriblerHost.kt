package fr.lillite.partage.tribler

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.TriblerStopReason
import fr.lillite.partage.bittorrent.triblerStopReason
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/** LH-11: why the Tribler node is stopped, for its section of « Connexion avancée ». */
enum class TriblerStopKind { BT_STOPPED, KILL_SWITCH, SETTINGS, PORT_BUSY }

data class TriblerBlock(val kind: TriblerStopKind, val text: String, val reason: TriblerStopReason? = null, val port: Int = 0)

/** What the screen shows: the node's status when it runs, else why it is stopped. */
data class TriblerView(val status: TriblerNode.Status?, val block: TriblerBlock?)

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
    private val bindAddress: () -> InetAddress?,
    private val version: String,
    private val sealer: fr.lillite.partage.ed2k.SecretSealer?,
) {
    @Volatile private var node: TriblerNode? = null

    @Volatile private var block: TriblerBlock? = null

    @Volatile private var running: Triple<Int, Int, Int>? = null // port, store size, peers

    fun view() = TriblerView(node?.status()?.takeIf { it.running }, block)

    /** The running node, for the search; null when stopped. */
    fun current(): TriblerNode? = node

    @Synchronized fun apply() {
        val s = settings()
        val why = blocked(s)
        val n = node
        val want = Triple(port(s), s.triblerStoreSize, s.triblerMaxPeers)
        if (n != null && (why != null || want != running)) {
            runCatching { n.close() }
            node = null
            running = null
        }
        if (why != null && why.text != block?.text) Journal.i("Tribler", "Nœud Tribler à l'arrêt : ${why.text}")
        block = why
        if (why == null && node == null) start(want)
    }

    private fun blocked(s: BtSettings): TriblerBlock? {
        val kill = killSwitch()
        val reason = s.triblerStopReason()
        return when {
            !btRunning() -> TriblerBlock(TriblerStopKind.BT_STOPPED, "BitTorrent arrêté")
            kill != null -> TriblerBlock(TriblerStopKind.KILL_SWITCH, kill)
            reason != null -> TriblerBlock(TriblerStopKind.SETTINGS, reason.text, reason)
            else -> null
        }
    }

    private fun start(want: Triple<Int, Int, Int>) {
        val (port, storeSize, maxPeers) = want
        val gate = object : Ipv8Gate {
            override fun canSend() = killSwitch() == null
            override fun socket(port: Int): DatagramSocket {
                val socket = DatagramSocket(null)
                try {
                    prepare(socket)
                    socket.bind(InetSocketAddress(bindAddress(), port))
                } catch (e: java.io.IOException) {
                    socket.close()
                    throw e
                }
                return socket
            }
        }
        val n = TriblerNode(key(), port, gate, answerOthers = { settings().triblerAnswer }, version = version, storeCapacity = storeSize, maxPeers = maxPeers)
        runCatching { n.start() }
            .onSuccess {
                node = n
                running = want
                failures = 0
                Journal.i("Tribler", "Nœud Tribler en marche sur le port UDP $port")
            }
            .onFailure { e ->
                runCatching { n.close() }
                block = TriblerBlock(TriblerStopKind.PORT_BUSY, "port UDP $port indisponible", port = port)
                if (++failures >= REDRAW_AFTER && settings().triblerPort == 0) {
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
        val taken = takenPorts() - setOfNotNull(running?.first)
        val k = file.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()?.takeIf { it in fr.lillite.partage.i2p.I2pPorts.RANGE && it !in taken }
        if (k != null) return k.also { kept = it }
        val p = fr.lillite.partage.i2p.I2pPorts.draw(taken)
        runCatching { file.writeTextAtomically(p.toString()) }.onFailure { Journal.w("Tribler", "Port de Tribler non enregistré (gardé jusqu'à la fermeture de l'appli)", it) }
        kept = p
        return p
    }

    private fun key(): Ipv8PrivateKey {
        val file = File(dir, KEY_FILE)
        val read = runCatching {
            val raw = file.readBytes()
            Ipv8PrivateKey.fromBin(sealer?.open(raw) ?: raw)
        }.getOrNull()
        if (read != null) return read
        if (file.isFile) Journal.w("Tribler", "Clé Tribler illisible : une nouvelle est tirée")
        val k = Ipv8PrivateKey.generate()
        runCatching { file.writeBytesAtomically(sealer?.seal(k.bin) ?: k.bin) }.onFailure { Journal.w("Tribler", "Clé Tribler non enregistrée", it) }
        return k
    }

    @Synchronized fun close() {
        runCatching { node?.close() }
        node = null
        running = null
    }

    companion object {
        const val KEY_FILE = "tribler-cle.bin"
        const val PORT_FILE = "tribler-port.txt"
        private const val REDRAW_AFTER = 3
    }
}
