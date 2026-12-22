package fr.lillite.partage.bittorrent.vuze

import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * What other nodes store at ours, as every DHT node does for the keys close to its id. Bounded so a
 * phone never fills up: [maxKeys] keys, [maxPerKey] values per key (one per originator, the newest
 * kept), each kept [lifeHours] (its own life when it gives one, at most 24 h).
 */
class VuzeStore(private val maxKeys: Int = MAX_KEYS, private val maxPerKey: Int = MAX_PER_KEY) {
    private class Held(val value: VuzeValue, val until: Long)

    private val keys = LinkedHashMap<String, MutableList<Held>>(16, 0.75f, true)
    private val secret = ByteArray(20).also { SecureRandom().nextBytes(it) }

    /**
     * The anti-spoofing token we give [requester] in our FIND_NODE replies: only the machine at that
     * address can read it, so only it can then STORE here (DHTControlImpl.generateSpoofID).
     */
    fun tokenFor(requester: InetSocketAddress): Int {
        val d = MessageDigest.getInstance("SHA-1")
        d.update(secret)
        d.update(requester.address?.address ?: ByteArray(0))
        d.update(byteArrayOf((requester.port shr 8).toByte(), requester.port.toByte()))
        val h = d.digest()
        return ((h[0].toInt() and 0xff) shl 24) or ((h[1].toInt() and 0xff) shl 16) or ((h[2].toInt() and 0xff) shl 8) or (h[3].toInt() and 0xff)
    }

    @Synchronized
    fun put(key: ByteArray, v: VuzeValue, now: Long) {
        val k = VuzeIds.hex(key)
        val list = keys.getOrPut(k) { ArrayList() }
        list.removeAll { it.value.originator.address == v.originator.address || it.until < now }
        val hours = if (v.lifeHours in 1..MAX_LIFE_HOURS) v.lifeHours else DEFAULT_LIFE_HOURS
        list += Held(v, now + hours * HOUR_MS)
        while (list.size > maxPerKey) list.removeAt(0)
        while (keys.size > maxKeys) keys.remove(keys.keys.first())
    }

    /** At most [max] live values of [key], newest first. */
    @Synchronized
    fun get(key: ByteArray, now: Long, max: Int): List<VuzeValue> {
        val list = keys[VuzeIds.hex(key)] ?: return emptyList()
        list.removeAll { it.until < now }
        if (list.isEmpty()) keys.remove(VuzeIds.hex(key))
        return list.asReversed().take(max).map { it.value }
    }

    @Synchronized
    fun size(): Int = keys.values.sumOf { it.size }

    companion object {
        const val MAX_KEYS = 4_096
        const val MAX_PER_KEY = 64
        const val DEFAULT_LIFE_HOURS = 8
        const val MAX_LIFE_HOURS = 24
        const val HOUR_MS = 3_600_000L
    }
}
