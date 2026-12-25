package fr.lillite.partage.bittorrent.vuze.i2p

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.i2p.DatagramLink
import fr.lillite.partage.bittorrent.i2p.I2pAddr
import fr.lillite.partage.bittorrent.vuze.VuzeContact
import fr.lillite.partage.bittorrent.vuze.VuzeIds
import fr.lillite.partage.bittorrent.vuze.VuzeStore
import fr.lillite.partage.bittorrent.vuze.VuzeTable
import fr.lillite.partage.bittorrent.vuze.VuzeValue
import fr.lillite.partage.bittorrent.vuze.VuzeWire
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * LF-19 tests: a small I2P in memory, by destination hash, with what a router does to datagrams:
 * a signed one comes with its sender's destination and FROM_PORT, a raw one with nothing; each
 * reaches the port it is sent to only. [Full] is a node of BiglyBT's anonymous DHT that is awake
 * (the I2P plugin's own DHT), as DHTTransportAZ answers: ping, find_node, find_value, store.
 */
internal class I2pNet {
    val sent = CopyOnWriteArrayList<Map<String, Any>>()
    private val nodes = ConcurrentHashMap<String, Endpoint>()

    interface Endpoint {
        val dest: String
        val port: Int

        fun signed(from: String, fromPort: Int, payload: ByteArray)

        fun raw(payload: ByteArray)
    }

    fun link(me: () -> Endpoint) = object : DatagramLink {
        override fun sendRepliable(dest: String, toPort: Int, payload: ByteArray) {
            record(payload)
            val t = resolve(dest) ?: return
            if (toPort == t.port) t.signed(me().dest, me().port, payload)
        }

        override fun sendRaw(dest: String, toPort: Int, payload: ByteArray) {
            record(payload)
            val t = resolve(dest) ?: return
            if (toPort == t.port + 1) t.raw(payload)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun record(p: ByteArray) {
        (runCatching { Bencode.decode(p) }.getOrNull() as? Map<String, Any>)?.let { sent += it }
    }

    fun add(e: Endpoint) {
        nodes[VuzeIds.hex(I2pAddr.hashOf(e.dest)!!)] = e
    }

    private fun resolve(dest: String): Endpoint? {
        val hash = if (dest.endsWith(".b32.i2p")) nodes.keys.firstOrNull { I2pAddr.b32(hex(it)) == dest } else I2pAddr.hashOf(dest)?.let(VuzeIds::hex)
        return hash?.let { nodes[it] }
    }

    fun node(port: Int = VuzeI2pNode.CHAT_PORT): VuzeI2pNode {
        var n: VuzeI2pNode? = null
        val d = destination()
        val e = object : Endpoint {
            override val dest = d
            override val port = port

            override fun signed(from: String, fromPort: Int, payload: ByteArray) = n!!.onRepliable(from, fromPort, payload)

            override fun raw(payload: ByteArray) = n!!.onRaw(payload)
        }
        n = VuzeI2pNode(link { e }, d, port, timeoutMs = 3_000)
        add(e)
        return n
    }

    /** An awake node of BiglyBT's anonymous DHT, as its plugin's DHTTransportAZ answers. */
    inner class Full(override val port: Int = 30_000 + Random.nextInt(20_000)) : Endpoint {
        override val dest = destination()
        private val hash = I2pAddr.hashOf(dest)!!
        val nid = ByteArray(20).also { n ->
            Random.nextBytes(n)
            System.arraycopy(hash, 0, n, 0, 6)
            n[4] = (n[4].toInt() xor (port shr 8)).toByte()
            n[5] = (n[5].toInt() xor port).toByte()
        }
        val contact: VuzeContact = VuzeAz.contactOf(nid, hash, port, VuzeAz.VERSION, dest)
        val table = VuzeTable(nid)
        val store = VuzeStore()
        val token = Random.nextBytes(8)
        val tokensSeen = CopyOnWriteArrayList<ByteArray?>()
        val methods = CopyOnWriteArrayList<Int>()

        /** False: answers like an i2psnark node (no « AZ » version), which the Vuze DHT refuses. */
        @Volatile var vuze = true
        private val link = link { this }

        override fun signed(from: String, fromPort: Int, payload: ByteArray) {
            @Suppress("UNCHECKED_CAST")
            val m = Bencode.decode(payload) as Map<String, Any>
            val a = m["a"] as Map<String, Any>
            val t = m["t"] as ByteArray
            val q = (m["q"] as ByteArray).toString(Charsets.US_ASCII)
            val r: MutableMap<String, Any> = mutableMapOf("id" to nid)
            if (vuze) r["_v"] = "AZ4"
            when (q) {
                "find_node" -> r["nodes"] = table.all().fold(ByteArray(0)) { acc, c -> acc + c.id + c.i2p!!.hashBytes + byteArrayOf((c.address.port shr 8).toByte(), c.address.port.toByte()) }

                "azrequest" -> {
                    tokensSeen += a["token"] as? ByteArray
                    val p = a["p"] as Map<String, Any>
                    val method = (p["_m"] as Long).toInt()
                    methods += method
                    val from = VuzeAz.contactOf(a["id"] as ByteArray, I2pAddr.hashOf(from)!!, fromPort, VuzeAz.version(a["_v"]), from)
                    if ((p["_f"] as Long) and VuzeAz.FLAG_SLEEPING.toLong() == 0L) table.seen(from, System.currentTimeMillis())
                    if (method == VuzeAz.DATA) return
                    r["p"] = answer(method, p) + mapOf("_i" to 7L, "_f" to 0L)
                    r["token"] = token
                }

                else -> return
            }
            link.sendRaw(from, fromPort + 1, Bencode.encode(mapOf("y" to "r", "t" to t, "r" to r)))
        }

        @Suppress("UNCHECKED_CAST")
        private fun answer(method: Int, p: Map<String, Any>): Map<String, Any> = when (method) {
            VuzeAz.FIND_NODE -> mapOf("c" to table.closest(p["h"] as ByteArray).map(VuzeAz::encodeContact))

            VuzeAz.FIND_VALUE -> {
                val values = store.get(p["h"] as ByteArray, System.currentTimeMillis(), (p["m"] as Long).toInt())
                if (values.isEmpty()) {
                    mapOf("c" to table.closest(p["h"] as ByteArray).map(VuzeAz::encodeContact))
                } else {
                    mapOf("v" to values.map(VuzeAz::encodeValue), "d" to VuzeWire.DIV_NONE.toLong())
                }
            }

            VuzeAz.STORE -> {
                val keys = p["k"] as List<ByteArray>
                val values = p["v"] as List<List<Any>>
                keys.zip(values).forEach { (k, vs) -> vs.mapNotNull(VuzeAz::value).forEach { v: VuzeValue -> store.put(k, v, System.currentTimeMillis()) } }
                mapOf("d" to ByteArray(keys.size) { VuzeWire.DIV_NONE.toByte() })
            }

            else -> emptyMap()
        }

        override fun raw(payload: ByteArray) = Unit
    }

    companion object {
        /** A destination of 387 random bytes, as I2P writes one in base 64 (I2pAddr only hashes it). */
        fun destination(): String = I2pAddr.encode64(Random.nextBytes(391))

        private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}
