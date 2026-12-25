package fr.lillite.partage.bittorrent.vuze

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * LD-40 (BU-169): the wire format of the Vuze/BiglyBT DHT (Azureus DHT over UDP), written from the
 * protocol as BiglyBT 4.2 speaks it (core/dht/transport/udp/impl, see docs/specs/PP-07-dht-vuze.md).
 * Everything is big-endian. A request starts with a connection id whose top bit is set (so that the
 * same port can tell requests from replies), a reply with its action.
 */
object VuzeWire {
    const val PING = 1024
    const val STORE = 1026
    const val FIND_NODE = 1028
    const val FIND_VALUE = 1030
    const val ERROR = 1032

    /** LF-18: a piece of a transfer between two nodes (DHTUDPPacketData); a request with no reply packet. */
    const val DATA = 1035

    /** Reply action of a request action. */
    fun replyOf(action: Int): Int = action + 1

    /** Our version: 54, Vuze's level (flags2, processing time); BiglyBT speaks 55, 51 is the oldest accepted. */
    const val VERSION = 54
    const val MIN_VERSION = 51

    // versions at which fields appear (DHTTransportUDP.PROTOCOL_VERSION_*)
    const val V_DIV_AND_CONT = 6
    const val V_ANTI_SPOOF = 7
    const val V_NETWORKS = 9
    const val V_VIVALDI = 10
    const val V_ADD_VALUE_VERSION = 11
    const val V_XFER_STATUS = 12
    const val V_SIZE_ESTIMATE = 13
    const val V_VENDOR_ID = 14
    const val V_GENERIC_NETPOS = 15
    const val V_VIVALDI_FINDVALUE = 16
    const val V_MORE_NODE_STATUS = 22
    const val V_LONGER_LIFE = 23
    const val V_REPLICATION_CONTROL = 24
    const val V_PACKET_FLAGS = 51
    const val V_ALT_CONTACTS = 52
    const val V_PACKET_FLAGS2 = 53
    const val V_PROC_TIME = 54

    /** Networks: 0 = Vuze and BiglyBT over IPv4, 3 = the same over IPv6. */
    const val NETWORK_V4 = 0
    const val NETWORK_V6 = 3

    /** We claim no vendor (BiglyBT and Vuze send 0, « Aelitis »). */
    const val VENDOR_NONE = 0xff
    const val NODE_ROUTABLE = 1
    const val CONTACT_UDP = 1

    /** A DHT packet never exceeds this (DHTUDPPacketHelper.PACKET_MAX_BYTES). */
    const val MAX_PACKET = 1400
    const val MAX_VALUE = 512
    const val MAX_KEYS = 255
    const val ERROR_ADDRESS_WRONG = 1

    /** Kinds of [VuzeAsk.Data] (DHTUDPPacketData.PT_*). */
    const val DATA_READ_REQUEST = 0
    const val DATA_READ_REPLY = 1
    const val DATA_WRITE_REQUEST = 2
    const val DATA_WRITE_REPLY = 3

    /**
     * Most bytes of data we put in one [DATA] packet. BiglyBT's DHTUDPPacketData.MAX_DATA_SIZE takes off a
     * reply's header (1400 − 26 − 57 = 1317), so its own DATA requests can reach about 1420 bytes; ours take
     * off the request header with an IPv6 address (56): 1287, and the whole packet stays within 1400.
     */
    const val MAX_DATA = MAX_PACKET - 56 - 1 - 21 - 21 - 14

    /** Diversification of a key (DHT.DT_*): none, by frequency, by size. */
    const val DIV_NONE = 1
    const val DIV_FREQUENCY = 2
    const val DIV_SIZE = 3

    /** A request's first byte has its top bit set; a reply's (an action, 1025..) has not. */
    fun isRequest(packet: ByteArray, length: Int): Boolean = length >= 1 && packet[0].toInt() and 0x80 != 0
}

/** A node as the wire carries it: its version and address; its id comes from the address. */
data class VuzeContact(val address: InetSocketAddress, val version: Int, val i2p: VuzeI2pRef? = null) {
    /** UDP: from the address (DHTTransportUDPContactImpl); I2P: the node's own 20-byte NID. */
    val id: ByteArray by lazy { i2p?.nidBytes ?: VuzeIds.nodeId(address, version) }
}

/**
 * LF-19: an I2P contact of BiglyBT's anonymous DHT (DHTTransportContactI2P): its [nid] and the SHA-256
 * [hash] of its destination, both in hex so that two contacts compare by value. Its address is
 * « <b32>.b32.i2p:port », unresolved. [dest], its full destination once known, saves a lookup; it is
 * not part of the identity.
 */
data class VuzeI2pRef(val nid: String, val hash: String) {
    @Volatile var dest: String? = null

    val nidBytes: ByteArray get() = unhex(nid)
    val hashBytes: ByteArray get() = unhex(hash)

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}

/** A stored value (DHTTransportValue). */
class VuzeValue(
    val version: Int,
    val created: Long,
    val bytes: ByteArray,
    val originator: VuzeContact,
    val flags: Int,
    val lifeHours: Int = 0,
    val replication: Int = 0xff,
)

/** The header of a request, after the connection id, action and transaction id. */
data class VuzeRequestHeader(
    val version: Int,
    val vendor: Int,
    val network: Int,
    val originatorVersion: Int,
    val originator: InetSocketAddress,
    val instanceId: Int,
    val time: Long,
    val flags: Int = 0,
    val flags2: Int = 0,
)

/** The header of a reply, after its action, transaction id and connection id. */
data class VuzeReplyHeader(
    val version: Int,
    val vendor: Int,
    val network: Int,
    val instanceId: Int,
    val flags: Int = 0,
    val flags2: Int = 0,
    val processingMs: Int = 0,
)

/** Readers and writers of the base types (DHTUDPUtils). */
internal class VuzeOut(val version: Int) {
    private val bytes = ByteArrayOutputStream(VuzeWire.MAX_PACKET)
    val out = DataOutputStream(bytes)

    fun length(n: Int, max: Int) {
        if (n > max) throw IOException("longueur $n > $max")
        when {
            max < 256 -> out.writeByte(n)
            max < 65_536 -> out.writeShort(n)
            else -> out.writeInt(n)
        }
    }

    fun array(b: ByteArray, max: Int) {
        length(b.size, max)
        out.write(b)
    }

    fun address(a: InetSocketAddress) {
        array(a.address?.address ?: ByteArray(4), 16)
        out.writeShort(if (a.address == null) 0 else a.port)
    }

    fun contact(c: VuzeContact) {
        out.writeByte(VuzeWire.CONTACT_UDP)
        out.writeByte(c.version)
        address(c.address)
    }

    fun contacts(list: List<VuzeContact>) {
        length(list.size, 65_535)
        list.forEach(::contact)
    }

    fun value(v: VuzeValue) {
        out.writeInt(if (version >= VuzeWire.V_ADD_VALUE_VERSION) v.version else 0)
        out.writeLong(v.created)
        array(v.bytes, VuzeWire.MAX_VALUE)
        contact(v.originator)
        out.writeByte(v.flags)
        if (version >= VuzeWire.V_LONGER_LIFE) out.writeByte(v.lifeHours)
        if (version >= VuzeWire.V_REPLICATION_CONTROL) out.writeByte(v.replication)
    }

    fun values(list: List<VuzeValue>) {
        length(list.size, 65_535)
        list.forEach(::value)
    }

    /** Network positions (Vivaldi): optional since version 51, we send none. */
    fun noPositions() {
        if (version >= VuzeWire.V_GENERIC_NETPOS) out.writeByte(0)
    }

    fun bytes(): ByteArray {
        out.flush()
        // BiglyBT reads 8 KiB at most and never sends more than 1400 bytes: neither do we
        if (bytes.size() > VuzeWire.MAX_PACKET) throw IOException("paquet de ${bytes.size()} octets > ${VuzeWire.MAX_PACKET}")
        return bytes.toByteArray()
    }
}

internal class VuzeIn(packet: ByteArray, length: Int, var version: Int = VuzeWire.VERSION) {
    val input = DataInputStream(ByteArrayInputStream(packet, 0, length))

    fun length(max: Int): Int {
        val n = when {
            max < 256 -> input.readUnsignedByte()
            max < 65_536 -> input.readUnsignedShort()
            else -> input.readInt()
        }
        if (n < 0 || n > max) throw IOException("longueur $n > $max")
        return n
    }

    fun array(max: Int): ByteArray = ByteArray(length(max)).also { input.readFully(it) }

    /** A node id or a key: always a SHA-1 (20 bytes); anything else is a broken or hostile packet. */
    fun id(max: Int = 64): ByteArray = array(max).also { if (it.size != VuzeIds.SIZE) throw IOException("identifiant de ${it.size} octets") }

    fun address(): InetSocketAddress {
        val ip = array(16)
        val port = input.readUnsignedShort()
        if (ip.size != 4 && ip.size != 16) throw IOException("adresse de ${ip.size} octets")
        return InetSocketAddress(InetAddress.getByAddress(ip), port)
    }

    fun contact(): VuzeContact {
        val type = input.readUnsignedByte()
        if (type != VuzeWire.CONTACT_UDP) throw IOException("type de contact $type")
        val v = input.readUnsignedByte()
        return VuzeContact(address(), v)
    }

    /** Contacts with port 0 are skipped, as BiglyBT does. */
    fun contacts(): List<VuzeContact> = List(length(65_535)) { contact() }.filter { it.address.port > 0 }

    fun value(): VuzeValue {
        val v = if (version >= VuzeWire.V_ADD_VALUE_VERSION) input.readInt() else -1
        val created = input.readLong()
        val bytes = array(VuzeWire.MAX_VALUE)
        val originator = contact()
        val flags = input.readUnsignedByte()
        val life = if (version >= VuzeWire.V_LONGER_LIFE) input.readUnsignedByte() else 0
        val rep = if (version >= VuzeWire.V_REPLICATION_CONTROL) input.readUnsignedByte() else 0xff
        return VuzeValue(v, created, bytes, originator, flags, life, rep)
    }

    fun values(): List<VuzeValue> = List(length(65_535)) { value() }

    /** Skips the network positions of a reply (types we do not use are skipped by their size). */
    fun skipPositions() {
        if (version < VuzeWire.V_GENERIC_NETPOS) {
            // Vivaldi v1 alone: 4 floats
            input.readFully(ByteArray(16))
            return
        }
        repeat(input.readUnsignedByte()) {
            input.readUnsignedByte()
            input.readFully(ByteArray(input.readUnsignedByte()))
        }
    }

    /** Alternative contacts (version 52+): read and dropped, we ask for none. */
    fun skipAltContacts() {
        repeat(length(64)) {
            input.readUnsignedByte()
            input.readUnsignedByte()
            input.readUnsignedShort()
            array(65_535)
        }
    }

    fun left(): Int = input.available()
}

/** Room a value takes in a packet (DHTUDPUtils.serialiseTransportValue): its bytes and a v4 or v6 originator. */
internal fun VuzeValue.wireSize(): Int = VALUE_OVERHEAD + bytes.size + (originator.address.address?.address?.size ?: 4)

/** Version, creation time, length, contact type, version, address length and port, flags, life, replication. */
private const val VALUE_OVERHEAD = 4 + 8 + 1 + 1 + 1 + 1 + 2 + 1 + 1 + 1

/**
 * The values that fit a FIND_VALUE reply under [VuzeWire.MAX_PACKET] (DHTTransportUDPImpl caps
 * replies at 1400 bytes too): a small request never gets a big answer (no amplification).
 */
internal fun fittingReply(values: List<VuzeValue>): List<VuzeValue> {
    var room = VuzeWire.MAX_PACKET - REPLY_HEADER_ROOM
    return values.takeWhile { v -> (room - v.wireSize()).also { room = it } >= 0 }
}

/** Reply header and FIND_VALUE fields: action, transaction, connection, version, vendor, network, instance, flags, time, more, has values, div, count. */
private const val REPLY_HEADER_ROOM = 64
