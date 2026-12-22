package fr.lillite.partage.bittorrent.vuze

import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * What other nodes store at ours, as every DHT node does for the keys close to its id. Bounded so a
 * phone never fills up: [maxKeys] keys, [maxPerKey] values per key (one per originator, the newest
 * kept), [maxPerSender] values written by one address in all, [maxBytes] in all; each value kept
 * its own life when it gives one (at most 24 h), else 8 h.
 */
class VuzeStore(
    private val maxKeys: Int = MAX_KEYS,
    private val maxPerKey: Int = MAX_PER_KEY,
    private val maxPerSender: Int = MAX_PER_SENDER,
    private val maxBytes: Int = MAX_BYTES,
) {
    private class Held(val value: VuzeValue, val until: Long, val sender: InetAddress?) {
        val size = value.wireSize() + HELD_OVERHEAD
    }

    private val keys = LinkedHashMap<String, MutableList<Held>>(16, 0.75f, true)
    private val bySender = HashMap<InetAddress?, Int>()
    private var bytes = 0
    private val secret = ByteArray(20).also { SecureRandom().nextBytes(it) }

    /**
     * The anti-spoofing token we give [requester] in our FIND_NODE replies: only the machine at that
     * address can read it, so only it can then STORE here (DHTControlImpl.generateSpoofID).
     */
    fun tokenFor(requester: InetSocketAddress): Int {
        // our own token, checked only by us: SHA-256 (BiglyBT uses SHA-1, but nothing outside reads it)
        val d = MessageDigest.getInstance("SHA-256")
        d.update(secret)
        d.update(requester.address?.address ?: ByteArray(0))
        d.update(byteArrayOf((requester.port shr 8).toByte(), requester.port.toByte()))
        val h = d.digest()
        return ((h[0].toInt() and 0xff) shl 24) or ((h[1].toInt() and 0xff) shl 16) or ((h[2].toInt() and 0xff) shl 8) or (h[3].toInt() and 0xff)
    }

    /** Keeps [v] under [key], written by [sender] (null: our own value). */
    @Synchronized
    fun put(key: ByteArray, v: VuzeValue, now: Long, sender: InetAddress? = null) {
        val k = VuzeIds.hex(key)
        // one sender cannot fill the store: its oldest value goes first
        if (sender != null && (bySender[sender] ?: 0) >= maxPerSender) dropOldestOf(sender)
        val list = keys.getOrPut(k) { ArrayList() }
        list.filter { it.value.originator.address == v.originator.address || it.until < now }.forEach { remove(list, it) }
        val hours = if (v.lifeHours in 1..MAX_LIFE_HOURS) v.lifeHours else DEFAULT_LIFE_HOURS
        val held = Held(v, now + hours * HOUR_MS, sender)
        list += held
        bytes += held.size
        bySender.merge(sender, 1, Int::plus)
        while (list.size > maxPerKey) remove(list, list[0])
        while (keys.size > maxKeys || bytes > maxBytes) {
            val (oldest, l) = keys.entries.first().let { it.key to it.value }
            l.toList().forEach { remove(l, it) }
            keys.remove(oldest)
        }
    }

    private fun remove(list: MutableList<Held>, h: Held) {
        if (!list.remove(h)) return
        bytes -= h.size
        val n = (bySender[h.sender] ?: 1) - 1
        if (n <= 0) bySender.remove(h.sender) else bySender[h.sender] = n
    }

    private fun dropOldestOf(sender: InetAddress) {
        val oldest = keys.values.flatMap { l -> l.filter { it.sender == sender }.map { l to it } }.minByOrNull { it.second.until } ?: return
        remove(oldest.first, oldest.second)
    }

    /** At most [max] live values of [key], newest first. */
    @Synchronized
    fun get(key: ByteArray, now: Long, max: Int): List<VuzeValue> {
        val k = VuzeIds.hex(key)
        val list = keys[k] ?: return emptyList()
        list.filter { it.until < now }.forEach { remove(list, it) }
        if (list.isEmpty()) keys.remove(k)
        return list.asReversed().take(max).map { it.value }
    }

    @Synchronized
    fun size(): Int = keys.values.sumOf { it.size }

    /** Bytes held in all (bounded by [maxBytes]). */
    @Synchronized
    fun bytes(): Int = bytes

    companion object {
        const val MAX_KEYS = 2_048
        const val MAX_PER_KEY = 32
        const val MAX_PER_SENDER = 64

        /** 2 MiB at most, whatever the others send. */
        const val MAX_BYTES = 2 * 1024 * 1024

        /** Objects around a value in memory (lists, entry, contact), counted with its bytes. */
        const val HELD_OVERHEAD = 160
        const val DEFAULT_LIFE_HOURS = 8
        const val MAX_LIFE_HOURS = 24
        const val HOUR_MS = 3_600_000L
    }
}
