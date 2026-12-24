package fr.lillite.partage.bittorrent.vuze

import fr.lillite.partage.core.i18n.Texts
import java.io.IOException
import java.net.InetSocketAddress

/** What a request asks (DHTUDPPacketRequest*). */
sealed interface VuzeAsk {
    data object Ping : VuzeAsk

    class FindNode(val id: ByteArray, val status: Int = 0, val size: Int = 0) : VuzeAsk

    class FindValue(val key: ByteArray, val flags: Int = 0, val max: Int = 255) : VuzeAsk

    /** [randomId]: the token the target gave us in its FIND_NODE reply (anti-spoofing). */
    class Store(val randomId: Int, val keys: List<ByteArray>, val values: List<List<VuzeValue>>) : VuzeAsk

    /**
     * LF-18: a piece of a transfer (DHTUDPPacketData): [type] one of VuzeWire.DATA_*, the handler's
     * [transferKey], the request [key], and bytes [start] to [start] + [length] of [total] in [data].
     * Never answered by a reply packet: the other side answers with its own [Data] packets.
     */
    class Data(
        val type: Int,
        val transferKey: ByteArray,
        val key: ByteArray,
        val start: Int,
        val length: Int,
        val total: Int,
        val data: ByteArray,
    ) : VuzeAsk
}

/** What a reply says (DHTUDPPacketReply*). */
sealed interface VuzeAnswer {
    data object Ping : VuzeAnswer

    class FindNode(val randomId: Int, val contacts: List<VuzeContact>, val status: Int = 0, val size: Int = 0) : VuzeAnswer

    /** Either [values] (with their diversification) or the closer [contacts]. */
    class FindValue(val values: List<VuzeValue>?, val contacts: List<VuzeContact>, val diversification: Int = VuzeWire.DIV_NONE, val more: Boolean = false) : VuzeAnswer

    /** One diversification byte per stored key. */
    class Store(val diversifications: ByteArray) : VuzeAnswer

    /** Type 1: the address we gave is not the one seen; [seen] is it. */
    class Error(val type: Int, val seen: InetSocketAddress?) : VuzeAnswer
}

class VuzeRequest(val connectionId: Long, val transactionId: Int, val header: VuzeRequestHeader, val ask: VuzeAsk) {
    val action: Int get() = actionOf(ask)
}

class VuzeReply(val action: Int, val transactionId: Int, val connectionId: Long, val header: VuzeReplyHeader, val answer: VuzeAnswer)

internal fun actionOf(ask: VuzeAsk): Int = when (ask) {
    VuzeAsk.Ping -> VuzeWire.PING
    is VuzeAsk.FindNode -> VuzeWire.FIND_NODE
    is VuzeAsk.FindValue -> VuzeWire.FIND_VALUE
    is VuzeAsk.Store -> VuzeWire.STORE
    is VuzeAsk.Data -> VuzeWire.DATA
}

/** Encoding and decoding of whole packets. Requests other than these five are not decoded (no reply). */
object VuzeCodec {
    fun encode(r: VuzeRequest): ByteArray {
        val h = r.header
        val o = VuzeOut(h.version)
        o.out.writeLong(r.connectionId)
        o.out.writeInt(r.action)
        o.out.writeInt(r.transactionId)
        o.out.writeByte(h.version)
        if (h.version >= VuzeWire.V_VENDOR_ID) o.out.writeByte(h.vendor)
        if (h.version >= VuzeWire.V_NETWORKS) {
            o.out.writeInt(h.network)
            o.out.writeByte(h.originatorVersion)
        }
        o.address(h.originator)
        o.out.writeInt(h.instanceId)
        o.out.writeLong(h.time)
        if (h.version >= VuzeWire.V_PACKET_FLAGS) o.out.writeByte(h.flags)
        if (h.version >= VuzeWire.V_PACKET_FLAGS2) o.out.writeByte(h.flags2)
        encodeAsk(o, r.ask)
        return o.bytes()
    }

    private fun encodeAsk(o: VuzeOut, ask: VuzeAsk) {
        when (ask) {
            // no alternative contacts asked
            VuzeAsk.Ping -> if (o.version >= VuzeWire.V_ALT_CONTACTS) o.length(0, 16)

            is VuzeAsk.FindNode -> {
                o.array(ask.id, 64)
                if (o.version >= VuzeWire.V_MORE_NODE_STATUS) {
                    o.out.writeInt(ask.status)
                    o.out.writeInt(ask.size)
                }
            }

            is VuzeAsk.FindValue -> {
                o.array(ask.key, 64)
                o.out.writeByte(ask.flags)
                o.out.writeByte(ask.max)
            }

            is VuzeAsk.Store -> {
                if (o.version >= VuzeWire.V_ANTI_SPOOF) o.out.writeInt(ask.randomId)
                o.length(ask.keys.size, VuzeWire.MAX_KEYS)
                ask.keys.forEach { o.array(it, VuzeWire.MAX_KEYS) }
                o.length(ask.values.size, VuzeWire.MAX_KEYS)
                ask.values.forEach(o::values)
            }

            is VuzeAsk.Data -> {
                o.out.writeByte(ask.type)
                o.array(ask.transferKey, MAX_TRANSFER_KEY)
                o.array(ask.key, if (o.version >= VuzeWire.V_REPLICATION_CONTROL) VuzeWire.MAX_KEYS else MAX_TRANSFER_KEY)
                o.out.writeInt(ask.start)
                o.out.writeInt(ask.length)
                o.out.writeInt(ask.total)
                o.array(ask.data, MAX_DATA_ARRAY)
            }
        }
    }

    fun encode(r: VuzeReply): ByteArray {
        val h = r.header
        val o = VuzeOut(h.version)
        o.out.writeInt(r.action)
        o.out.writeInt(r.transactionId)
        o.out.writeLong(r.connectionId)
        o.out.writeByte(h.version)
        if (h.version >= VuzeWire.V_VENDOR_ID) o.out.writeByte(h.vendor)
        if (h.version >= VuzeWire.V_NETWORKS) o.out.writeInt(h.network)
        o.out.writeInt(h.instanceId)
        if (h.version >= VuzeWire.V_PACKET_FLAGS) o.out.writeByte(h.flags)
        if (h.version >= VuzeWire.V_PACKET_FLAGS2) o.out.writeByte(h.flags2)
        if (h.version >= VuzeWire.V_PROC_TIME) o.out.writeShort(h.processingMs.coerceIn(0, Short.MAX_VALUE.toInt()))
        encodeAnswer(o, r.answer)
        return o.bytes()
    }

    private fun encodeAnswer(o: VuzeOut, a: VuzeAnswer) {
        when (a) {
            VuzeAnswer.Ping -> {
                if (o.version >= VuzeWire.V_VIVALDI) o.noPositions()
                if (o.version >= VuzeWire.V_ALT_CONTACTS) o.length(0, 64)
            }

            is VuzeAnswer.FindNode -> o.findNode(a)

            is VuzeAnswer.FindValue -> encodeFindValue(o, a)

            is VuzeAnswer.Store -> if (o.version >= VuzeWire.V_DIV_AND_CONT) o.array(a.diversifications, VuzeWire.MAX_KEYS)

            is VuzeAnswer.Error -> {
                o.out.writeInt(a.type)
                if (a.type == VuzeWire.ERROR_ADDRESS_WRONG) o.address(a.seen ?: throw IOException("adresse vue absente"))
            }
        }
    }

    private fun encodeFindValue(o: VuzeOut, a: VuzeAnswer.FindValue) {
        if (o.version >= VuzeWire.V_DIV_AND_CONT) o.out.writeBoolean(a.more)
        o.out.writeBoolean(a.values != null)
        if (a.values == null) {
            o.contacts(a.contacts)
            if (o.version >= VuzeWire.V_VIVALDI_FINDVALUE) o.noPositions()
        } else {
            if (o.version >= VuzeWire.V_DIV_AND_CONT) o.out.writeByte(a.diversification)
            o.values(a.values)
        }
    }

    /** A request, or null for an action we do not serve (stats, key blocks, query store). */
    fun decodeRequest(packet: ByteArray, length: Int): VuzeRequest? {
        val i = VuzeIn(packet, length)
        val connection = i.input.readLong()
        val action = i.input.readInt()
        val transaction = i.input.readInt()
        val version = i.input.readUnsignedByte()
        if (version < VuzeWire.MIN_VERSION) throw IOException(Texts.get("bt.vuzePackets.versionTropAncienne", version))
        i.version = version
        val vendor = if (version >= VuzeWire.V_VENDOR_ID) i.input.readUnsignedByte() else VuzeWire.VENDOR_NONE
        val network = if (version >= VuzeWire.V_NETWORKS) i.input.readInt() else 0
        val originatorVersion = if (version >= VuzeWire.V_NETWORKS) i.input.readUnsignedByte() else version
        val originator = i.address()
        val instance = i.input.readInt()
        val time = i.input.readLong()
        val flags = if (version >= VuzeWire.V_PACKET_FLAGS) i.input.readUnsignedByte() else 0
        val flags2 = if (version >= VuzeWire.V_PACKET_FLAGS2) i.input.readUnsignedByte() else 0
        val header = VuzeRequestHeader(version, vendor, network, originatorVersion, originator, instance, time, flags, flags2)
        val ask = decodeAsk(i, action) ?: return null
        return VuzeRequest(connection, transaction, header, ask)
    }

    private fun decodeAsk(i: VuzeIn, action: Int): VuzeAsk? = when (action) {
        // alternative contacts asked of us (v52+), and BiglyBT's upload stats: none given
        VuzeWire.PING -> VuzeAsk.Ping

        VuzeWire.FIND_NODE -> {
            val id = i.id()
            if (i.version >= VuzeWire.V_MORE_NODE_STATUS) VuzeAsk.FindNode(id, i.input.readInt(), i.input.readInt()) else VuzeAsk.FindNode(id)
        }

        VuzeWire.FIND_VALUE -> VuzeAsk.FindValue(i.id(), i.input.readUnsignedByte(), i.input.readUnsignedByte())

        VuzeWire.STORE -> {
            val random = if (i.version >= VuzeWire.V_ANTI_SPOOF) i.input.readInt() else 0
            val keys = List(i.length(VuzeWire.MAX_KEYS)) { i.id(VuzeWire.MAX_KEYS) }
            val values = List(i.length(VuzeWire.MAX_KEYS)) { i.values() }
            VuzeAsk.Store(random, keys, values)
        }

        VuzeWire.DATA -> {
            val type = i.input.readUnsignedByte()
            val transferKey = i.array(MAX_TRANSFER_KEY)
            val key = i.array(if (i.version >= VuzeWire.V_REPLICATION_CONTROL) VuzeWire.MAX_KEYS else MAX_TRANSFER_KEY)
            val start = i.input.readInt()
            val length = i.input.readInt()
            val total = i.input.readInt()
            VuzeAsk.Data(type, transferKey, key, start, length, total, i.array(MAX_DATA_ARRAY))
        }

        else -> null
    }

    /** Longest transfer key, and request key before version 24 (DHTUDPPacketData). */
    private const val MAX_TRANSFER_KEY = 64
    private const val MAX_DATA_ARRAY = 65_535

    fun decodeReply(packet: ByteArray, length: Int): VuzeReply {
        val i = VuzeIn(packet, length)
        val action = i.input.readInt()
        val transaction = i.input.readInt()
        val connection = i.input.readLong()
        val version = i.input.readUnsignedByte()
        if (version < VuzeWire.MIN_VERSION) throw IOException(Texts.get("bt.vuzePackets.versionTropAncienne", version))
        i.version = version
        val vendor = if (version >= VuzeWire.V_VENDOR_ID) i.input.readUnsignedByte() else VuzeWire.VENDOR_NONE
        val network = if (version >= VuzeWire.V_NETWORKS) i.input.readInt() else 0
        val instance = i.input.readInt()
        val flags = if (version >= VuzeWire.V_PACKET_FLAGS) i.input.readUnsignedByte() else 0
        val flags2 = if (version >= VuzeWire.V_PACKET_FLAGS2) i.input.readUnsignedByte() else 0
        val processing = if (version >= VuzeWire.V_PROC_TIME) i.input.readUnsignedShort() else 0
        val header = VuzeReplyHeader(version, vendor, network, instance, flags, flags2, processing)
        return VuzeReply(action, transaction, connection, header, decodeAnswer(i, action))
    }

    private fun decodeAnswer(i: VuzeIn, action: Int): VuzeAnswer = when (action) {
        VuzeWire.replyOf(VuzeWire.PING) -> {
            if (i.version >= VuzeWire.V_VIVALDI) i.skipPositions()
            if (i.version >= VuzeWire.V_ALT_CONTACTS && i.left() > 0) i.skipAltContacts()
            VuzeAnswer.Ping
        }

        VuzeWire.replyOf(VuzeWire.FIND_NODE) -> i.findNode()

        VuzeWire.replyOf(VuzeWire.FIND_VALUE) -> decodeFindValue(i)

        VuzeWire.replyOf(VuzeWire.STORE) -> VuzeAnswer.Store(if (i.version >= VuzeWire.V_DIV_AND_CONT) i.array(VuzeWire.MAX_KEYS) else ByteArray(0))

        VuzeWire.ERROR -> {
            val type = i.input.readInt()
            VuzeAnswer.Error(type, if (type == VuzeWire.ERROR_ADDRESS_WRONG) i.address() else null)
        }

        else -> throw IOException(Texts.get("bt.vuzePackets.reponseInconnue", action))
    }

    private fun decodeFindValue(i: VuzeIn): VuzeAnswer.FindValue {
        val more = if (i.version >= VuzeWire.V_DIV_AND_CONT) i.input.readBoolean() else false
        if (i.input.readBoolean()) {
            val div = if (i.version >= VuzeWire.V_DIV_AND_CONT) i.input.readUnsignedByte() else VuzeWire.DIV_NONE
            return VuzeAnswer.FindValue(i.values(), emptyList(), div, more)
        }
        val contacts = i.contacts()
        if (i.version >= VuzeWire.V_VIVALDI_FINDVALUE) i.skipPositions()
        return VuzeAnswer.FindValue(null, contacts, VuzeWire.DIV_NONE, more)
    }
}
