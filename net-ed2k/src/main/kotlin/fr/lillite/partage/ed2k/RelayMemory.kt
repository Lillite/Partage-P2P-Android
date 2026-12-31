package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import org.dkf.jed2k.protocol.Endpoint
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * TM-2: the Kad relays (« buddies ») that were good, asked first next time, and those that did not
 * answer or dropped us, left alone for an hour. At most [MAX] good ones, for [KEEP] at most.
 */
class RelayMemory(private val file: File?) {
    private val good = LinkedHashMap<InetSocketAddress, Long>()
    private val aside = HashMap<Int, Long>()

    init {
        runCatching {
            file?.takeIf { it.isFile && it.length() < 10_000 }?.readLines()?.takeLast(MAX)?.forEach { l ->
                val (ip, port, at) = l.split(' ')
                require(ip.all { it.isDigit() || it == '.' })
                good[InetSocketAddress(InetAddress.getByName(ip), port.toInt())] = at.toLong()
            }
        }.onFailure { Journal.debug(TAG) { "Relais Kad connus illisibles : ${it.message}" } }
    }

    val size: Int get() = synchronized(this) { good.size }

    /** This relay has served us long enough. Written at most once an hour for the same one. */
    fun good(ip: InetAddress?, kadPort: Int, now: Long) {
        if (ip !is Inet4Address || kadPort !in 1..65535) return
        val text = synchronized(this) {
            val at = InetSocketAddress(ip, kadPort)
            if (now - (good[at] ?: 0) < SAVE_EVERY) return
            good.keys.removeIf { it.address == ip }
            good[at] = now
            while (good.size > MAX) good.remove(good.keys.first())
            good.entries.joinToString("\n") { (a, t) -> "${a.address.hostAddress} ${a.port} $t" }
        }
        runCatching { file?.writeTextAtomically(text) }.onFailure { Journal.debug(TAG) { "Relais Kad non enregistrés : ${it.message}" } }
    }

    /** The good ones, latest first, without those set aside. */
    fun toAsk(now: Long): List<InetSocketAddress> = synchronized(this) {
        good.entries.filter { now - it.value < KEEP && !isAside(Endpoint.fromInet(it.key).ip, now) }.sortedByDescending { it.value }.map { it.key }
    }

    fun aside(ip: Int, now: Long) = synchronized(this) {
        if (aside.size > 256) aside.values.removeIf { it < now }
        if (aside.size <= 256) aside[ip] = now + ASIDE
    }

    fun isAside(ip: Int, now: Long): Boolean = synchronized(this) { (aside[ip] ?: 0) > now }

    /** Another network: they did not answer the old one. */
    fun forgive() = synchronized(this) { aside.clear() }

    companion object {
        private const val TAG = "eMule Kad"
        const val MAX = 10
        const val KEEP = 7 * 24 * 3_600_000L
        const val ASIDE = 3_600_000L
        const val SAVE_EVERY = 3_600_000L
    }
}
