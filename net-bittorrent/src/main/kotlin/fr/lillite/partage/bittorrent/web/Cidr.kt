package fr.lillite.partage.bittorrent.web

import java.net.Inet6Address
import java.net.InetAddress

/** An IPv4 or IPv6 network, as written « 192.168.0.0/16 » or « fd00::/8 » (LE-6). */
class Cidr private constructor(private val net: ByteArray, private val bits: Int, val text: String) {
    fun contains(a: InetAddress): Boolean {
        val b = bytesOf(a)
        if (b.size != net.size) return false
        var left = bits
        var i = 0
        while (left > 0) {
            val mask = if (left >= 8) 0xFF else (0xFF shl (8 - left)) and 0xFF
            if ((b[i].toInt() and mask) != (net[i].toInt() and mask)) return false
            left -= 8
            i++
        }
        return true
    }

    override fun toString() = text

    companion object {
        /** Null for a text that is not a network; a bare address is a network of one address. Never a DNS lookup. */
        fun parse(raw: String): Cidr? {
            val s = raw.trim()
            if (s.isEmpty()) return null
            val addr = s.substringBefore('/')
            if (!addr.all { it.isDigit() || it == '.' || it == ':' || it in 'a'..'f' || it in 'A'..'F' }) return null
            if (':' !in addr && addr.count { it == '.' } != 3) return null
            val ip = runCatching { InetAddress.getByName(addr) }.getOrNull() ?: return null
            val b = bytesOf(ip)
            val max = b.size * 8
            val bits = if ('/' in s) s.substringAfter('/').toIntOrNull()?.takeIf { it in 0..max } ?: return null else max
            return Cidr(b, bits, if ('/' in s) s else "$s/$max")
        }

        /** LE-6: the local networks, the default list of allowed addresses. */
        val LOCAL: List<Cidr> = listOf("127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "::1/128", "fc00::/7", "fe80::/10")
            .map { parse(it)!! }

        fun parseList(lines: String): List<Cidr> = lines.split(',', ';', '\n', ' ').mapNotNull { parse(it) }

        /** IPv4 mapped in IPv6 (::ffff:a.b.c.d) is compared as IPv4. */
        private fun bytesOf(a: InetAddress): ByteArray {
            val b = a.address
            if (a is Inet6Address && b.size == 16 && (0 until 10).all { b[it] == 0.toByte() } && b[10] == 0xFF.toByte() && b[11] == 0xFF.toByte()) {
                return b.copyOfRange(12, 16)
            }
            return b
        }
    }
}
