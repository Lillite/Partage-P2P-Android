package fr.lillite.partage.tribler

import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress

/** A packet that does not read as IPv8 says: dropped, never a crash (LH-12). */
class WireException(message: String) : Exception(message)

/**
 * LH-1: the IPv8 serializer (py-ipv8 messaging/serialization.py), big-endian. Every read is bounded
 * by the packet: a length that runs past its end is refused, never read as garbage.
 */
class WireReader(private val data: ByteArray, start: Int = 0, private val end: Int = data.size) {
    var pos: Int = start
        private set

    val remaining: Int get() = end - pos

    private fun need(n: Int) {
        if (n < 0 || n > remaining) throw WireException("paquet trop court ($n octets voulus, $remaining restants)")
    }

    fun u8(): Int {
        need(1)
        return data[pos++].toInt() and 0xFF
    }

    fun u16(): Int {
        need(2)
        val v = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
        pos += 2
        return v
    }

    fun u32(): Long {
        need(4)
        var v = 0L
        repeat(4) { v = (v shl 8) or (data[pos + it].toLong() and 0xFF) }
        pos += 4
        return v
    }

    fun u64(): Long {
        need(8)
        var v = 0L
        repeat(8) { v = (v shl 8) or (data[pos + it].toLong() and 0xFF) }
        pos += 8
        return v
    }

    fun bytes(n: Int): ByteArray {
        need(n)
        return data.copyOfRange(pos, pos + n).also { pos += n }
    }

    /** « bits »: eight flags, the first one in the high bit. */
    fun bits(): BooleanArray {
        val b = u8()
        return BooleanArray(8) { (b shr (7 - it)) and 1 == 1 }
    }

    fun varlenH(): ByteArray = bytes(u16())

    fun varlenI(): ByteArray {
        val n = u32()
        if (n > remaining) throw WireException("longueur $n au-delà du paquet")
        return bytes(n.toInt())
    }

    fun utf8H(): String = varlenH().toString(Charsets.UTF_8)

    fun utf8I(): String = varlenI().toString(Charsets.UTF_8)

    /** « ipv4 »: 4 octets and a port. */
    fun ipv4(): InetSocketAddress {
        val ip = InetAddress.getByAddress(bytes(4))
        return InetSocketAddress(ip, u16())
    }

    /** « ip_address » (new style): a type byte, then IPv4 or IPv6, then the port; names are refused. */
    fun address(): InetSocketAddress = when (val type = u8()) {
        ADDRESS_IPV4 -> InetSocketAddress(InetAddress.getByAddress(bytes(4)), u16())
        ADDRESS_IPV6 -> InetSocketAddress(InetAddress.getByAddress(bytes(16)), u16())
        else -> throw WireException("type d'adresse $type inconnu")
    }

    fun rest(): ByteArray = bytes(remaining)

    companion object {
        const val ADDRESS_IPV4 = 1
        const val ADDRESS_IPV6 = 3
    }
}

/** LH-1: writes what [WireReader] reads. */
class WireWriter {
    private val out = ByteArrayOutputStream()

    val size: Int get() = out.size()

    fun u8(v: Int) = apply { out.write(v and 0xFF) }

    fun u16(v: Int) = apply {
        out.write((v shr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    fun u32(v: Long) = apply { for (s in 24 downTo 0 step 8) out.write(((v shr s) and 0xFF).toInt()) }

    fun u64(v: Long) = apply { for (s in 56 downTo 0 step 8) out.write(((v shr s) and 0xFF).toInt()) }

    fun bytes(b: ByteArray) = apply { out.write(b) }

    fun bits(vararg flags: Boolean) = apply {
        require(flags.size == 8)
        var b = 0
        flags.forEachIndexed { i, f -> if (f) b = b or (1 shl (7 - i)) }
        out.write(b)
    }

    fun varlenH(b: ByteArray) = apply {
        require(b.size <= 0xFFFF)
        u16(b.size)
        bytes(b)
    }

    fun varlenI(b: ByteArray) = apply {
        u32(b.size.toLong())
        bytes(b)
    }

    fun utf8H(s: String) = varlenH(s.toByteArray(Charsets.UTF_8))

    fun utf8I(s: String) = varlenI(s.toByteArray(Charsets.UTF_8))

    fun ipv4(a: InetSocketAddress) = apply {
        val ip = a.address as? Inet4Address
        bytes(ip?.address ?: ByteArray(4))
        u16(if (ip == null) 0 else a.port)
    }

    fun address(a: InetSocketAddress) = apply {
        when (val ip = a.address) {
            is Inet6Address -> {
                u8(WireReader.ADDRESS_IPV6)
                bytes(ip.address)
            }
            is Inet4Address -> {
                u8(WireReader.ADDRESS_IPV4)
                bytes(ip.address)
            }
            else -> {
                u8(WireReader.ADDRESS_IPV4)
                bytes(ByteArray(4))
            }
        }
        u16(a.port)
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** The « 0.0.0.0:0 » IPv8 sends when it has no address to give. */
val NO_ADDRESS: InetSocketAddress = InetSocketAddress(InetAddress.getByAddress(ByteArray(4)), 0)

fun InetSocketAddress.isNone(): Boolean = port == 0 && address?.isAnyLocalAddress != false
