package fr.lillite.partage.ed2k

import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Tickets #254 and #306: did aMule ever try the source the fake server gave it? Every TCP
 * socket that ends at [port] (the source's port) is sampled every 200 ms from the kernel's
 * tables, and each change is kept with its time. A connection, and an attempt nothing answers
 * (« SYN_SENT »), show here even when the listening side never sees them. A refused attempt
 * lasts well under a millisecond and is seldom caught: « no socket » alone does not prove aMule
 * never tried (the box's forwarding log of AmulePortTest records refusals).
 */
class AmuleSourceTrail(private val port: Int) : AutoCloseable {
    private val changes = ConcurrentLinkedQueue<String>()

    private val sampler = Thread({
        var last = ""
        while (!Thread.currentThread().isInterrupted) {
            val now = sockets()
            if (now != last) {
                changes += java.time.LocalTime.now().toString() + "\n" + now.ifEmpty { "(aucun socket)" }
                last = now
            }
            try { Thread.sleep(200) } catch (_: InterruptedException) { break }
        }
    }, "trace-source-amule").apply {
        isDaemon = true
        start()
    }

    /** The sockets towards [port] right now, one per line: local address, remote address, state. */
    internal fun sockets(): String = listOf("/proc/net/tcp", "/proc/net/tcp6").flatMap { n ->
        runCatching { File(n).readLines().drop(1) }.getOrDefault(emptyList())
    }.map { it.trim().split(Regex("\\s+")) }
        .filter { p -> p.size > 3 && p[2].substringAfterLast(':').toIntOrNull(16) == port }
        .map { p -> "${address(p[1])} -> ${address(p[2])} ${STATES[p[3].uppercase()] ?: p[3]}" }
        .sorted().joinToString("\n")

    /** Every change seen, oldest first. */
    fun report(): String = changes.joinToString("\n").ifEmpty { "aucun socket vers le port $port" }

    override fun close() = sampler.interrupt()

    companion object {
        private val STATES = mapOf(
            "01" to "ESTABLISHED", "02" to "SYN_SENT", "03" to "SYN_RECV", "04" to "FIN_WAIT1", "05" to "FIN_WAIT2",
            "06" to "TIME_WAIT", "07" to "CLOSE", "08" to "CLOSE_WAIT", "09" to "LAST_ACK", "0A" to "LISTEN", "0B" to "CLOSING",
        )

        /** The prefix of an IPv4-mapped address (::ffff:a.b.c.d) in /proc/net/tcp6. */
        private const val MAPPED = "0000000000000000FFFF0000"

        /**
         * « 0400A8C0:1F90 » (IPv4, little-endian in the kernel's table) to « 192.168.0.4:8080 ».
         * A dual-stack Java socket shows in /proc/net/tcp6 as ::ffff:a.b.c.d: read as its IPv4.
         */
        internal fun address(hex: String): String {
            val host = hex.substringBefore(':').uppercase()
            val port = hex.substringAfter(':').toInt(16)
            val v4 = when {
                host.length == 8 -> host
                host.length == 32 && host.startsWith(MAPPED) -> host.substring(24)
                else -> return "[$host]:$port"
            }
            val ip = (0 until 4).map { i -> v4.substring(6 - 2 * i, 8 - 2 * i).toInt(16) }.joinToString(".")
            return "$ip:$port"
        }
    }
}
