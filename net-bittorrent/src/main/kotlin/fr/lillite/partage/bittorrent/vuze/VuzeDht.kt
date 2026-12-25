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
        // an IPv4 literal only (BiglyBT writes nothing else): a name would make us ask the DNS for what a stranger chose
        val host = if (ip == null) v.originator.address.address else ipv4Literal(ip) ?: return null
        return VuzePeer(InetSocketAddress(host, tcp), udp, 'C' in flags, v.flags and SEEDING != 0, 'I' in flags)
    }
}

/** [s] as an IPv4 address if it is written as one (four numbers 0 to 255), never looked up. */
internal fun ipv4Literal(s: String): InetAddress? {
    val parts = s.split('.')
    val numbers = parts.map { p -> p.takeIf { it.length in 1..3 && it.all(Char::isDigit) }?.toInt()?.takeIf { it <= 255 } }
    if (parts.size != 4 || numbers.any { it == null }) return null
    return InetAddress.getByAddress(ByteArray(4) { parts[it].toInt().toByte() })
}

/**
 * The Vuze/BiglyBT DHT as BitTorrent uses it: joined from seeds, then a torrent's peers read
 * (get) and ours written (put) under the SHA-1 of its infohash, with BiglyBT's diversification of
 * very popular keys followed.
 */
class VuzeDht(val node: VuzeNet, private val lookup: VuzeLookup = VuzeLookup(node)) {
    /** Pings [seeds], then looks up our own id to fill the table; the number of contacts known. */
    fun join(seeds: List<InetSocketAddress>): Int = joinContacts(seeds.map { VuzeContact(it, VuzeWire.VERSION) })

    /** LF-19: [join] from contacts (an I2P contact cannot be told by its address alone). */
    fun joinContacts(seeds: List<VuzeContact>): Int {
        seeds.map { node.ask(it, VuzeAsk.Ping) }.forEach { runCatching { it.get(node.timeoutMs + 1_000, TimeUnit.MILLISECONDS) } }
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
        // our own value comes back from the nodes we wrote it to: never a peer of ours
        return (first.values + more).filter { it.originator.address != node.self.address }.mapNotNull(VuzePeers::parse).distinctBy { it.address }
    }

    /** LF-13: the raw values written under [userKey] (one per writer), from the closest nodes and the derived keys. */
    fun values(userKey: ByteArray): List<ByteArray> {
        val key = VuzeIds.key(userKey)
        val first = lookup.findValue(key)
        val more = if (first.diversification == VuzeWire.DIV_NONE) emptyList() else (0 until DIV_WIDTH).shuffled().take(DIV_GET).flatMap { i -> lookup.findValue(VuzeIds.diversified(key, i)).values }
        return (first.values + more).map { it.bytes }.distinctBy { it.toList() }
    }

    /** LF-18: the values under [userKey] with the contact that wrote each (a chat room's nodes), as [values] reads them. */
    fun entries(userKey: ByteArray): List<VuzeValue> {
        val key = VuzeIds.key(userKey)
        val first = lookup.findValue(key)
        val more = if (first.diversification == VuzeWire.DIV_NONE) emptyList() else (0 until DIV_WIDTH).shuffled().take(DIV_GET).flatMap { i -> lookup.findValue(VuzeIds.diversified(key, i)).values }
        return (first.values + more).distinctBy { it.originator.address }
    }

    /** Fixed derived keys of each key spread « by size » we write to (DHTPluginStorageManager.fixed_put_offsets). */
    private val putOffsets = java.util.concurrent.ConcurrentHashMap<String, List<Int>>()

    /**
     * Writes our [value] for [infohash] at the closest nodes; how many took it. A node that answers
     * the key is spread (diversified) gets it at the derived keys too, as BiglyBT writes: all 10 for a
     * key read too often, 2 fixed ones for a key holding too many values.
     */
    fun announce(infohash: ByteArray, value: ByteArray, flags: Int): Int {
        val key = VuzeIds.key(infohash)
        val targets = lookup.findNode(key).closest
        // built after the lookup: our address may have been learnt during it
        val now = node.now()
        val v = VuzeValue((now / 1_000).toInt(), now, value, node.self, flags)
        node.store.put(key, v, now)
        val replies = store(targets, key, v)
        val spread = replies.mapNotNull { (it?.answer as? VuzeAnswer.Store)?.diversifications?.firstOrNull()?.toInt() }.firstOrNull { it != VuzeWire.DIV_NONE }
        val derived = when (spread) {
            VuzeWire.DIV_FREQUENCY -> (0 until DIV_WIDTH).toList()
            VuzeWire.DIV_SIZE -> putOffsets.getOrPut(VuzeIds.hex(key)) { (0 until DIV_WIDTH).shuffled().take(DIV_GET) }
            else -> emptyList()
        }
        derived.forEach { i ->
            val d = VuzeIds.diversified(key, i)
            store(lookup.findNode(d).closest, d, v)
        }
        return replies.count { it?.answer is VuzeAnswer.Store }
    }

    private fun store(targets: List<VuzeLookup.Found>, key: ByteArray, v: VuzeValue): List<VuzeReply?> = targets.map { f ->
        node.ask(f.contact, VuzeAsk.Store(f.token, listOf(key), listOf(listOf(v))))
    }.map { f -> runCatching { f.get(node.timeoutMs + 1_000, TimeUnit.MILLISECONDS) }.getOrNull() }

    companion object {
        /** BiglyBT's DHTPluginStorageManager: 10 derived keys, 2 read for a key spread by size. */
        const val DIV_WIDTH = 10
        const val DIV_GET = 2
        const val SEED_PORT = 6881
        const val SEED_V4 = "dht.biglybt.com"
        const val SEED_V6 = "dht6.biglybt.com"
    }
}
