package fr.lillite.partage.bittorrent.vuze

import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** A peer read from the Vuze DHT (DHTTrackerPlugin's value « [ip:]tcp[;flags][;udp] »). */
data class VuzePeer(val address: InetSocketAddress, val udpPort: Int, val cryptoOnly: Boolean, val seed: Boolean, val i2p: Boolean = false)

/** Values of the DHT tracker (BiglyBT's DHTTrackerPlugin): how a torrent's peers are written and read. */
object VuzePeers {
    const val DOWNLOADING = 1
    const val SEEDING = 2

    /** Our value: our TCP port, our UDP port when it is not the DHT's, « C » if we only accept encrypted links. */
    fun encode(tcpPort: Int, udpPort: Int, dhtPort: Int, cryptoOnly: Boolean): ByteArray {
        val s = StringBuilder().append(tcpPort)
        if (cryptoOnly) s.append(";C")
        if (udpPort != dhtPort && udpPort > 0) s.append(';').append(udpPort)
        return s.toString().toByteArray(Charsets.ISO_8859_1)
    }

    /** A peer from one value; its IP is the value's author's unless the value names one. Null if unreadable. */
    fun parse(v: VuzeValue): VuzePeer? {
        val tokens = String(v.bytes, Charsets.ISO_8859_1).split(';')
        val first = tokens[0].trim()
        val ip = first.substringBefore(':', "").ifEmpty { null }
        val tcp = first.substringAfter(':').toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
        var udp = v.originator.address.port
        var flags = ""
        tokens.drop(1).map { it.trim() }.filter { it.isNotEmpty() }.forEach { t ->
            if (t[0].isDigit()) t.toIntOrNull()?.takeIf { it in 1..65_535 }?.let { udp = it } else flags = t
        }
        val host = ip?.let { runCatching { InetAddress.getByName(it) }.getOrNull() ?: return null } ?: v.originator.address.address
        return VuzePeer(InetSocketAddress(host, tcp), udp, 'C' in flags, v.flags and SEEDING != 0, 'I' in flags)
    }
}

/**
 * The Vuze/BiglyBT DHT as BitTorrent uses it: joined from seeds, then a torrent's peers read
 * (get) and ours written (put) under the SHA-1 of its infohash, with BiglyBT's diversification of
 * very popular keys followed.
 */
class VuzeDht(val node: VuzeNode, private val lookup: VuzeLookup = VuzeLookup(node)) {
    /** Pings [seeds], then looks up our own id to fill the table; the number of contacts known. */
    fun join(seeds: List<InetSocketAddress>): Int {
        seeds.map { node.ask(it, VuzeAsk.Ping) }.forEach { runCatching { it.get(VuzeNode.TIMEOUT_MS + 1_000, TimeUnit.MILLISECONDS) } }
        if (node.table.size() == 0) return 0
        lookup.findNode(node.id)
        return node.table.size()
    }

    /** The peers of [infohash], from every node close to its key and its diversified keys. */
    fun peers(infohash: ByteArray): List<VuzePeer> {
        val key = VuzeIds.key(infohash)
        val first = lookup.findValue(key)
        val more = when (first.diversification) {
            VuzeWire.DIV_FREQUENCY -> listOf(Random.nextInt(DIV_WIDTH))
            VuzeWire.DIV_SIZE -> (0 until DIV_WIDTH).shuffled().take(DIV_GET)
            else -> emptyList()
        }.flatMap { i -> lookup.findValue(VuzeIds.diversified(key, i)).values }
        return (first.values + more).mapNotNull(VuzePeers::parse).distinctBy { it.address }
    }

    /** Writes our [value] for [infohash] at the closest nodes; how many took it. */
    fun announce(infohash: ByteArray, value: ByteArray, flags: Int): Int {
        val key = VuzeIds.key(infohash)
        val now = node.now()
        val v = VuzeValue((now / 1_000).toInt(), now, value, VuzeContact(node.external, VuzeWire.VERSION), flags)
        node.store.put(key, v, now)
        val targets = lookup.findNode(key).closest
        val stored = targets.map { f ->
            node.ask(f.contact.address, VuzeAsk.Store(f.token, listOf(key), listOf(listOf(v))), version = minOf(f.contact.version, VuzeWire.VERSION))
        }
        return stored.count { f -> runCatching { f.get(VuzeNode.TIMEOUT_MS + 1_000, TimeUnit.MILLISECONDS)?.answer is VuzeAnswer.Store }.getOrDefault(false) }
    }

    companion object {
        /** BiglyBT's DHTPluginStorageManager: 10 derived keys, 2 read for a key spread by size. */
        const val DIV_WIDTH = 10
        const val DIV_GET = 2
        const val SEED_PORT = 6881
        const val SEED_V4 = "dht.biglybt.com"
        const val SEED_V6 = "dht6.biglybt.com"
    }
}
