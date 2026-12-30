package fr.lillite.partage.tribler

/**
 * LH-1: the IPv8 envelope. Every packet starts with `00 02` and the 20-octet community identifier,
 * then the message number. A signed message carries the sender's public key (varlenH) right after,
 * and its Ed25519 signature over everything before it at the very end.
 */
object Packets {
    const val VERSION = 2
    const val PREFIX_LEN = 22
    const val HEADER_LEN = PREFIX_LEN + 1

    /** Largest packet we send or read: IPv8 keeps under the usual 1500-octet MTU to avoid fragments. */
    const val MAX_PACKET = 1500

    fun prefix(communityId: ByteArray): ByteArray {
        require(communityId.size == 20)
        return byteArrayOf(0, VERSION.toByte()) + communityId
    }

    /** A signed message: prefix, number, our key, [body], signature (`ez_send` of py-ipv8). */
    fun signed(prefix: ByteArray, msgId: Int, key: Ipv8PrivateKey, body: ByteArray): ByteArray {
        val w = WireWriter().bytes(prefix).u8(msgId).varlenH(key.public.bin).bytes(body)
        val unsigned = w.toByteArray()
        return unsigned + key.sign(unsigned)
    }

    /** An unsigned message (only the puncture-request is sent so). */
    fun unsigned(prefix: ByteArray, msgId: Int, body: ByteArray): ByteArray =
        WireWriter().bytes(prefix).u8(msgId).bytes(body).toByteArray()

    /** What a received signed message says, once its signature is checked. */
    class Signed(val sender: Ipv8PublicKey, val body: WireReader)

    /** Opens a signed message; null when the key is not one we accept or the signature is false. */
    fun openSigned(packet: ByteArray): Signed? {
        if (packet.size < HEADER_LEN + 2 + Ipv8PublicKey.SIGNATURE_LEN) return null
        val r = WireReader(packet, HEADER_LEN)
        val keyBin = runCatching { r.varlenH() }.getOrNull() ?: return null
        val key = Ipv8PublicKey.fromBin(keyBin) ?: return null
        val bodyStart = r.pos
        val sigStart = packet.size - Ipv8PublicKey.SIGNATURE_LEN
        if (sigStart < bodyStart) return null
        val sig = packet.copyOfRange(sigStart, packet.size)
        if (!key.verify(packet, sig, 0, sigStart)) return null
        return Signed(key, WireReader(packet, bodyStart, sigStart))
    }

    /** DG-67: a message signed with an old M2Crypto key ([Ipv8EcPublicKey]), once its signature is checked. */
    class EcSigned(val sender: Ipv8EcPublicKey, val body: WireReader)

    /** DG-67: opens a message signed with an old M2Crypto key (py-ipv8's bootstrap servers); null otherwise. */
    fun openEcSigned(packet: ByteArray): EcSigned? {
        val r = WireReader(packet, HEADER_LEN)
        val keyBin = runCatching { r.varlenH() }.getOrNull() ?: return null
        val key = Ipv8EcPublicKey.fromDer(keyBin) ?: return null
        val bodyStart = r.pos
        val sigStart = packet.size - key.signatureLen
        if (sigStart < bodyStart) return null
        if (!key.verify(packet, packet.copyOfRange(sigStart, packet.size), 0, sigStart)) return null
        return EcSigned(key, WireReader(packet, bodyStart, sigStart))
    }

    fun msgId(packet: ByteArray): Int = packet[PREFIX_LEN].toInt() and 0xFF

    fun hasPrefix(packet: ByteArray, prefix: ByteArray): Boolean {
        if (packet.size < HEADER_LEN) return false
        for (i in prefix.indices) if (packet[i] != prefix[i]) return false
        return true
    }
}
