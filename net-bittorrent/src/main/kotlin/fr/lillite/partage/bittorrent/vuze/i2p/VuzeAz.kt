package fr.lillite.partage.bittorrent.vuze.i2p

import fr.lillite.partage.bittorrent.i2p.I2pAddr
import fr.lillite.partage.bittorrent.i2p.I2pDht
import fr.lillite.partage.bittorrent.vuze.VuzeAnswer
import fr.lillite.partage.bittorrent.vuze.VuzeAsk
import fr.lillite.partage.bittorrent.vuze.VuzeContact
import fr.lillite.partage.bittorrent.vuze.VuzeI2pRef
import fr.lillite.partage.bittorrent.vuze.VuzeValue
import fr.lillite.partage.bittorrent.vuze.VuzeWire
import java.net.InetSocketAddress

/**
 * LF-19: the Vuze DHT as BiglyBT's I2P plugin carries it (DHTTransportAZ): each request is a bencoded
 * map inside an « azrequest » query of the I2P DHT, each reply a map inside its answer. `_m` names
 * the request, `_i` the sender's instance, `_t` its clock, `_f` its flags; contacts are
 * {v, h, p, i} (version, destination hash, query port, NID), values {v, t, w, o, f, l}.
 */
@Suppress("TooManyFunctions") // one codec for every request, reply, contact and value of the AZ maps
internal object VuzeAz {
    const val PING = 0
    const val FIND_NODE = 1
    const val FIND_VALUE = 2
    const val STORE = 3
    const val DATA = 4

    /** DHTUtilsI2P: 4 = alternative contacts, the current one; 2 = Vuze messages, the oldest that carries this DHT. */
    const val VERSION = 4
    const val MIN_VERSION = 2

    /** DHTTransport.GF_DHT_SLEEPING: we answer nothing but msg-sync's data, as BiglyBT's chat client (DHTAZClient). */
    const val FLAG_SLEEPING = 1

    const val MAX_CONTACTS = 64
    const val MAX_VALUES = 255
    const val MAX_VALUE_BYTES = 4096

    fun method(ask: VuzeAsk): Int = when (ask) {
        VuzeAsk.Ping -> PING
        is VuzeAsk.FindNode -> FIND_NODE
        is VuzeAsk.FindValue -> FIND_VALUE
        is VuzeAsk.Store -> STORE
        is VuzeAsk.Data -> DATA
    }

    /** The map of [ask], without the `_` fields. */
    fun encode(ask: VuzeAsk): MutableMap<String, Any> = when (ask) {
        VuzeAsk.Ping -> mutableMapOf()

        is VuzeAsk.FindNode -> mutableMapOf("h" to ask.id)

        is VuzeAsk.FindValue -> mutableMapOf("h" to ask.key, "m" to ask.max.toLong(), "f" to ask.flags.toLong())

        is VuzeAsk.Store -> mutableMapOf("k" to ask.keys, "v" to ask.values.map { vs -> vs.map(::encodeValue) })

        is VuzeAsk.Data -> mutableMapOf(
            "c" to 0L, "p" to ask.type.toLong(), "z" to ask.transferKey, "r" to ask.key,
            "d" to ask.data, "s" to ask.start.toLong(), "l" to ask.length.toLong(), "t" to ask.total.toLong(),
        )
    }

    /** The answer to [ask] in the reply map [p], or null when it is not one. */
    fun answer(ask: VuzeAsk, p: Map<*, *>, me: ByteArray): VuzeAnswer? = when (ask) {
        VuzeAsk.Ping -> VuzeAnswer.Ping

        is VuzeAsk.FindNode -> VuzeAnswer.FindNode(0, contacts(p["c"], me))

        is VuzeAsk.FindValue -> when {
            (p["b"] as? Long) == 1L -> VuzeAnswer.FindValue(null, emptyList())
            p["v"] is List<*> -> VuzeAnswer.FindValue(values(p["v"]), emptyList(), ((p["d"] as? Long) ?: VuzeWire.DIV_NONE.toLong()).toInt())
            else -> VuzeAnswer.FindValue(null, contacts(p["c"], me))
        }

        // a blocked key (« b » = 1) is a refusal, as DHTTransportAZ's keyBlockRequest
        is VuzeAsk.Store -> if ((p["b"] as? Long) == 1L) null else VuzeAnswer.Store((p["d"] as? ByteArray) ?: ByteArray(ask.keys.size) { VuzeWire.DIV_NONE.toByte() })

        is VuzeAsk.Data -> null
    }

    /** A DATA request's packet and its connection, or null. */
    @Suppress("ReturnCount") // each missing or out-of-range field ends the reading
    fun data(p: Map<*, *>): Pair<VuzeAsk.Data, Long>? {
        val c = p["c"] as? Long ?: return null
        val type = (p["p"] as? Long)?.toInt()?.takeIf { it in VuzeWire.DATA_READ_REQUEST..VuzeWire.DATA_WRITE_REPLY } ?: return null
        val tk = (p["z"] as? ByteArray)?.takeIf { it.size <= MAX_KEY } ?: return null
        val rk = (p["r"] as? ByteArray)?.takeIf { it.size <= MAX_KEY } ?: return null
        val d = (p["d"] as? ByteArray)?.takeIf { it.size <= MAX_DATA } ?: return null
        val s = (p["s"] as? Long)?.takeIf { it in 0..Int.MAX_VALUE }?.toInt() ?: return null
        val l = (p["l"] as? Long)?.takeIf { it in 0..Int.MAX_VALUE }?.toInt() ?: return null
        val t = (p["t"] as? Long)?.takeIf { it in 0..Int.MAX_VALUE }?.toInt() ?: return null
        return VuzeAsk.Data(type, tk, rk, s, l, t, d) to c
    }

    fun encodeContact(c: VuzeContact): Map<String, Any> {
        val ref = requireNotNull(c.i2p)
        return mapOf("v" to c.version.toLong(), "h" to ref.hashBytes, "p" to c.address.port.toLong(), "i" to ref.nidBytes)
    }

    /** A contact of the anonymous DHT: a secure NID (it starts with its destination's hash and holds its port), version 2 or more. */
    @Suppress("ReturnCount") // each missing or out-of-range field ends the reading
    fun contact(m: Any?): VuzeContact? {
        val map = m as? Map<*, *> ?: return null
        val v = (map["v"] as? Long)?.takeIf { it in MIN_VERSION..255 }?.toInt() ?: return null
        val h = (map["h"] as? ByteArray)?.takeIf { it.size == 32 } ?: return null
        val port = (map["p"] as? Long)?.takeIf { it in 1..65_534 }?.toInt() ?: return null
        val nid = (map["i"] as? ByteArray)?.takeIf { it.size == 20 } ?: return null
        if (!I2pDht.Node.valid(nid, h, port)) return null
        return contactOf(nid, h, port, v)
    }

    fun contactOf(nid: ByteArray, hash: ByteArray, port: Int, version: Int, dest: String? = null): VuzeContact =
        VuzeContact(InetSocketAddress.createUnresolved(I2pAddr.b32(hash), port), version, VuzeI2pRef(hex(nid), hex(hash)).also { it.dest = dest })

    private fun contacts(l: Any?, me: ByteArray): List<VuzeContact> =
        (l as? List<*>).orEmpty().take(MAX_CONTACTS).mapNotNull(::contact).filter { !it.id.contentEquals(me) }

    fun encodeValue(v: VuzeValue): Map<String, Any> = mapOf(
        "v" to v.version.toLong(), "t" to v.created, "w" to v.bytes, "o" to encodeContact(v.originator),
        "f" to v.flags.toLong(), "l" to v.lifeHours.toLong(),
    )

    @Suppress("ReturnCount") // each missing or out-of-range field ends the reading
    fun value(m: Any?): VuzeValue? {
        val map = m as? Map<*, *> ?: return null
        val version = (map["v"] as? Long)?.toInt() ?: return null
        val created = map["t"] as? Long ?: return null
        val bytes = (map["w"] as? ByteArray)?.takeIf { it.size <= MAX_VALUE_BYTES } ?: return null
        // an « anonymous contact » (zero hash) writes values nobody can reach: left out
        val o = contact(map["o"]) ?: return null
        val flags = (map["f"] as? Long)?.toInt()?.and(0xff) ?: return null
        val life = (map["l"] as? Long)?.toInt()?.and(0xff) ?: 0
        return VuzeValue(version, created, bytes, o, flags, life)
    }

    private fun values(l: Any?): List<VuzeValue> = (l as? List<*>).orEmpty().take(MAX_VALUES).mapNotNull(::value)

    /** « AZ4 » → 4; i2psnark's « 0.9.x » or nothing → 0 (DHTTransportI2PRealImpl.decodeVersion). */
    fun version(v: Any?): Int {
        val s = (v as? ByteArray)?.toString(Charsets.ISO_8859_1) ?: return 0
        return if (s.startsWith("AZ")) s.substring(2).toIntOrNull()?.coerceIn(0, 255) ?: 0 else 0
    }

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    private const val MAX_KEY = 255
    private const val MAX_DATA = 16 * 1024
}
