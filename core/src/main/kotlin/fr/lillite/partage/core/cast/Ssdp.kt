package fr.lillite.partage.core.cast

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * LG-12: finding the TVs of the local network that play what they are sent (UPnP MediaRenderer):
 * an SSDP M-SEARCH to 239.255.255.250:1900, and the answers' LOCATION (their description).
 */
object Ssdp {
    const val RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
    const val GROUP = "239.255.255.250"
    const val PORT = 1900
    private const val CRLF = "\r\n"

    data class Answer(val location: String, val usn: String, val server: String, val from: InetAddress)

    fun search(target: String = RENDERER, waitSeconds: Int = 2): String =
        listOf(
            "M-SEARCH * HTTP/1.1", "HOST: $GROUP:$PORT", """MAN: "ssdp:discover"""", "MX: $waitSeconds", "ST: $target",
            "USER-AGENT: Android/1 UPnP/1.1 PartageP2P/1", "", "",
        ).joinToString(CRLF)

    /** One answer (HTTP/1.1 200 OK with LOCATION), or null for anything else. */
    fun parse(text: String, from: InetAddress): Answer? {
        val lines = text.split("\r\n", "\n")
        if (!lines.firstOrNull().orEmpty().startsWith("HTTP/1.1 200", ignoreCase = true) &&
            !lines.firstOrNull().orEmpty().startsWith("NOTIFY", ignoreCase = true)
        ) {
            return null
        }
        val h = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
        val location = h["location"]?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return null
        return Answer(location, h["usn"].orEmpty(), h["server"].orEmpty(), from)
    }

    /**
     * Asks on [local] (the Wi-Fi or Ethernet address, never a VPN one, LG-14) and gathers the
     * answers for [waitMs]. Only answers whose description is on the sender's own address are kept.
     */
    fun discover(local: InetAddress, waitMs: Int = 3_000, target: String = RENDERER, bind: (DatagramSocket) -> Unit = {}): List<Answer> {
        val found = LinkedHashMap<String, Answer>()
        DatagramSocket(InetSocketAddress(local, 0)).use { s ->
            bind(s)
            s.soTimeout = 300
            val ask = search(target).toByteArray()
            val group = InetAddress.getByName(GROUP)
            repeat(2) { s.send(DatagramPacket(ask, ask.size, group, PORT)) }
            val end = System.currentTimeMillis() + waitMs
            val buf = ByteArray(8 * 1024)
            while (System.currentTimeMillis() < end) {
                val p = DatagramPacket(buf, buf.size)
                val got = try {
                    s.receive(p)
                    true
                } catch (_: SocketTimeoutException) {
                    false
                }
                val a = if (got) parse(String(p.data, 0, p.length, Charsets.UTF_8), p.address) else null
                if (a != null && sameHost(a.location, p.address)) found.putIfAbsent(a.usn.ifEmpty { a.location }, a)
            }
        }
        return found.values.toList()
    }

    /** A description must come from the device that answered (no redirection to another host). */
    fun sameHost(location: String, from: InetAddress): Boolean =
        runCatching { InetAddress.getByName(java.net.URI(location).host) == from }.getOrDefault(false)
}
