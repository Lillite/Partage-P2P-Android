package fr.lillite.partage.ed2k

import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * AE-1: OP_DIRECTCALLBACKREQ (0x95), asked of us over UDP by a client that wants one of our files
 * while our TCP port is closed: we connect to it. The sender's address can be forged, so what is
 * asked is limited: one a minute per address, [PER_MINUTE] in all, never an address [allowed] refuses.
 */
class DirectCallbacks(private val allowed: (InetAddress) -> Boolean, private val now: () -> Long = System::currentTimeMillis) {
    class Request(val address: InetAddress, val tcpPort: Int, val userHash: ByteArray, val options: Int)

    private val lastBy = LinkedHashMap<InetAddress, Long>()
    private val recent = ArrayDeque<Long>()

    @Volatile var accepted = 0
        private set

    @Volatile var refused = 0
        private set

    /** The request to answer, or null: unreadable, refused or over the limits. */
    @Synchronized
    fun read(p: ByteArray, from: InetSocketAddress): Request? {
        if (p.size < 19) return null
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        val port = b.short.toInt() and 0xFFFF
        val hash = ByteArray(16).also { b.get(it) }
        val options = b.get().toInt() and 0xFF
        val t = now()
        lastBy.values.removeIf { t - it >= EACH }
        while (recent.isNotEmpty() && t - recent.first() >= 60_000) recent.removeFirst()
        val tooMany = from.address in lastBy || recent.size >= PER_MINUTE
        if (port == 0 || tooMany || !allowed(from.address)) {
            refused++
            return null
        }
        lastBy[from.address] = t
        recent.addLast(t)
        accepted++
        return Request(from.address, port, hash, options)
    }

    companion object {
        const val EACH = 60_000L
        const val PER_MINUTE = 20
    }
}
