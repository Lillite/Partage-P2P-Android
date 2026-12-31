package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import org.dkf.jed2k.ClientExtension
import org.dkf.jed2k.PeerConnection
import org.dkf.jed2k.protocol.RawPacket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Where a client stands with secure identification (eMule's IS_* states). */
enum class IdentState(private val labelKey: String) {
    /** The client does not do secure identification: its credits count, as in eMule. */
    NOT_SUPPORTED("ed2k.ed2kIdentity.nonPrisCharge"),
    /** Waiting for its key or signature. */
    PENDING("ed2k.identState.pending.label"),
    VERIFIED("ed2k.ed2kIdentity.verifiee"),
    FAILED("ed2k.ed2kIdentity.echec"),
    /** It sent a key that differs from the one we know for its user hash: credits refused. */
    BAD_GUY("ed2k.ed2kIdentity.cleUsurpee"),
    ;

    val label: String get() = Texts.get(labelKey)
}

/**
 * eMule's secure identification (SUI): each client proves it owns the RSA key tied to its
 * user hash, so nobody can steal the credits another client earned with us. Packets
 * (eMule protocol 0xC5): OP_SECIDENTSTATE 0x87, OP_PUBLICKEY 0x85, OP_SIGNATURE 0x86.
 */
class Ed2kIdentity(
    private val key: () -> RsaKey?,
    private val credits: Credits,
    /** Our ID on the eD2k network (= public IP when high), 0 when unknown. */
    private val ourId: () -> Int,
) : ClientExtension {
    @Volatile var enabled = true
    private val random = SecureRandom()
    private val states = ConcurrentHashMap<String, IdentState>()

    /** Per connection. */
    private class Tag {
        var challengeFor = 0L     // we sent it: the client signs it
        var challengeFrom = 0L    // it sent it: we sign it
        var wantSignature = false // it asked for our signature (key may not be known yet)
        /** Challenge we last signed: eMule sends a new one with each Hello, and checks only the latest. */
        var signedFor = 0L
        var verified = false
    }

    private fun tag(c: PeerConnection): Tag = (c.extTag as? Tag) ?: Tag().also { c.extTag = it }

    private fun user(c: PeerConnection) = c.remote().userHash.getValue().joinToString("") { "%02x".format(it) }

    /** Credits count only for verified clients, or those that do not do SUI (eMule's rule). */
    fun creditsAllowed(userHash: String): Boolean = when (states[userHash]) {
        null, IdentState.NOT_SUPPORTED, IdentState.VERIFIED -> true
        else -> !enabled
    }

    fun state(userHash: String): IdentState? = states[userHash]

    fun all(): Map<String, IdentState> = states.toMap()

    override fun secureIdentLevel(): Int = if (enabled && key() != null) 3 else 0

    override fun onHelloDone(c: PeerConnection) {
        val u = user(c)
        if (!enabled || key() == null || c.remote().secureIdent() == 0) {
            if (states[u] != IdentState.VERIFIED) states[u] = IdentState.NOT_SUPPORTED
            return
        }
        val t = tag(c)
        if (t.verified) return
        val known = credits.get(u).publicKey.isNotEmpty()
        t.challengeFor = (random.nextInt().toLong() and 0xFFFFFFFFL).coerceAtLeast(1)
        if (states[u] != IdentState.VERIFIED && states[u] != IdentState.BAD_GUY) states[u] = IdentState.PENDING
        c.send(RawPacket(EMULE, OP_SECIDENTSTATE, le(5) { put((if (known) IS_SIGNATURENEEDED else IS_KEYANDSIGNEEDED).toByte()).putInt(t.challengeFor.toInt()) }))
    }

    override fun onPacket(c: PeerConnection, protocol: Byte, opcode: Byte, payload: ByteArray) {
        if (protocol != EMULE || !enabled) return
        runCatching {
            when (opcode) {
                OP_SECIDENTSTATE -> onState(c, payload)
                OP_PUBLICKEY -> onPublicKey(c, payload)
                OP_SIGNATURE -> onSignature(c, payload)
            }
        }.onFailure { Journal.d(TAG, "Identification de ${Journal.hidden(c.remoteName() ?: "?")} : ${it.message}") }
    }

    private fun onState(c: PeerConnection, p: ByteArray) {
        if (p.size != 5 || key() == null) return
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        val state = b.get().toInt()
        val t = tag(c)
        t.challengeFrom = b.int.toLong() and 0xFFFFFFFFL
        if (t.challengeFrom == 0L) return
        when (state) {
            IS_KEYANDSIGNEEDED -> { sendPublicKey(c); t.wantSignature = true; signSoon(c) }
            IS_SIGNATURENEEDED -> { t.wantSignature = true; signSoon(c) }
        }
    }

    private fun onPublicKey(c: PeerConnection, p: ByteArray) {
        if (p.isEmpty() || (p[0].toInt() and 0xFF) != p.size - 1 || p.size > 250) return
        val k = p.copyOfRange(1, p.size)
        val u = user(c)
        if (!credits.setKey(u, k)) {
            states[u] = IdentState.BAD_GUY
            Journal.i(TAG, "${Journal.hidden(c.remoteName() ?: u)} présente une autre clé que celle connue pour son identifiant : crédits refusés")
            return
        }
        if (tag(c).wantSignature) signSoon(c)
    }

    private fun onSignature(c: PeerConnection, p: ByteArray) {
        if (p.isEmpty() || p.size > 250) return
        val t = tag(c)
        if (t.challengeFor == 0L || t.verified) return
        val len = p[0].toInt() and 0xFF
        val ipKind = when {
            len == p.size - 1 -> 0
            len == p.size - 2 && (c.remote().secureIdent() and 2) != 0 -> p[p.size - 1].toInt() and 0xFF
            else -> return
        }
        val u = user(c)
        val theirKey = credits.get(u).publicKey
        val mine = key() ?: return
        if (theirKey.isEmpty()) return
        val sig = p.copyOfRange(1, 1 + len)
        val ip = when (ipKind) {
            CIP_LOCALCLIENT -> c.socketAddress()?.address?.address // the address it signs is its own, as we see it
            CIP_REMOTECLIENT -> idBytes(ourId())
            else -> ByteArray(4)
        }
        val msg = mine.publicKey + le(4) { putInt(t.challengeFor.toInt()) } + if (ipKind != 0) (ip ?: ByteArray(4)) + byteArrayOf(ipKind.toByte()) else ByteArray(0)
        val ok = RsaKey.verify(theirKey, msg, sig)
        if (states[u] != IdentState.BAD_GUY) states[u] = if (ok) IdentState.VERIFIED else IdentState.FAILED
        t.verified = ok
        Journal.d(TAG, "Identification sécurisée de ${Journal.hidden(c.remoteName() ?: u)} : ${if (ok) "vérifiée" else "échec"}")
    }

    private fun sendPublicKey(c: PeerConnection) {
        val k = key()?.publicKey ?: return
        c.send(RawPacket(EMULE, OP_PUBLICKEY, byteArrayOf(k.size.toByte()) + k))
    }

    /**
     * eMuleAI says Hello twice to its serving buddy, and each Hello brings a new challenge; it
     * checks a signature against the latest one and accepts a single signature per IP. Signing a
     * moment later answers the last challenge only.
     */
    private fun signSoon(c: PeerConnection) {
        signer.schedule({ runCatching { c.post { if (!c.isClosed) runCatching { sendSignature(c) } } } }, SIGN_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    /** Signs the client's key + its challenge (+ an IP for clients that only do v2). */
    private fun sendSignature(c: PeerConnection) {
        val t = tag(c)
        if (t.challengeFrom == 0L || t.signedFor == t.challengeFrom) return
        val theirKey = credits.get(user(c)).publicKey
        if (theirKey.isEmpty()) return // signed once its key arrives
        val mine = key() ?: return
        val v2 = (c.remote().secureIdent() and 1) == 0
        var kind = 0
        var ip = ByteArray(0)
        if (v2) {
            val id = ourId()
            if (Ed2kState.isHighId(id)) { kind = CIP_LOCALCLIENT; ip = idBytes(id) }
            else { kind = CIP_REMOTECLIENT; ip = c.socketAddress()?.address?.address ?: ByteArray(4) }
        }
        val msg = theirKey + le(4) { putInt(t.challengeFrom.toInt()) } + if (v2) ip + byteArrayOf(kind.toByte()) else ByteArray(0)
        val sig = mine.sign(msg)
        c.send(RawPacket(EMULE, OP_SIGNATURE, byteArrayOf(sig.size.toByte()) + sig + if (v2) byteArrayOf(kind.toByte()) else ByteArray(0)))
        t.signedFor = t.challengeFrom
    }

    override fun onDisconnect(c: PeerConnection) { c.extTag = null }

    private companion object {
        const val SIGN_DELAY_MS = 700L
        val signer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "emule-signature").apply { isDaemon = true } }
        const val TAG = "eMule sécurité"
        const val EMULE = 0xC5.toByte()
        const val OP_PUBLICKEY = 0x85.toByte()
        const val OP_SIGNATURE = 0x86.toByte()
        const val OP_SECIDENTSTATE = 0x87.toByte()
        const val IS_SIGNATURENEEDED = 1
        const val IS_KEYANDSIGNEEDED = 2
        const val CIP_REMOTECLIENT = 10
        const val CIP_LOCALCLIENT = 20

        fun le(n: Int, fill: ByteBuffer.() -> Unit): ByteArray = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()

        /** An eD2k ID as the 4 address bytes eMule pokes into the buffer (little-endian u32). */
        fun idBytes(id: Int): ByteArray = le(4) { putInt(id) }
    }
}
