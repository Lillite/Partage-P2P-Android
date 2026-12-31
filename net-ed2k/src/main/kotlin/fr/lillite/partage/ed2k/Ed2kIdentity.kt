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
    private val now: () -> Long = System::currentTimeMillis,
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
        /** The user hash all this is about: a second Hello with another one starts again. */
        var user = ""
        /** Its key: the one we know, or the one it just gave. */
        var theirKey = ByteArray(0)
        /** The challenge before [challengeFor]: its answer may cross a second Hello. */
        var challengeBefore = 0L
        var failed = false
        var since = 0L
        /** What waits for the end of the check, in order (ED-94). */
        val waiting = ArrayDeque<() -> Unit>()
    }

    /** Does this connection come from where we know this user? Null: a stranger. Set by the engine (ED-94). */
    @Volatile var atKnownAddress: (PeerConnection, String) -> KnownContacts.Place? = { _, _ -> null }

    /** Connections with something waiting (session thread only). */
    private val held = LinkedHashSet<PeerConnection>()

    private fun tag(c: PeerConnection): Tag = (c.extTag as? Tag) ?: Tag().also { c.extTag = it }

    /** The keys of our contacts, set by the engine. */
    @Volatile var keys: ContactKeys? = null

    private fun signs() = enabled && key() != null
    private fun confirmed(u: String) = signs() && keys?.has(u) == true

    /**
     * Is the client of [c] really the user its Hello names (ED-94)? A user hash is public: anybody
     * can send it. The proof is a signature on this very connection by the key of that contact;
     * without any key yet, the address we know for it. Null: the check is under way.
     */
    fun proven(c: PeerConnection): Boolean? {
        val u = user(c)
        val t = (c.extTag as? Tag)?.takeIf { it.user == u }
        if (t?.verified == true) return provenKey(c, u, t)
        val wait = t != null && t.challengeFor != 0L && !t.failed && now() - t.since < CHECK_MS
        val here = atKnownAddress(c, u)
        if (!confirmed(u) && (here == KnownContacts.Place.CHOSEN || here == KnownContacts.Place.DIRECTORY)) {
            // the contact itself, unsigned: a key somebody else only showed is not its own
            if (here == KnownContacts.Place.CHOSEN) keys?.forget(u, all = false)
            return true
        }
        return if (wait) null else false
    }

    /** It owns the key it gave: is it the key of our contact? */
    private fun provenKey(c: PeerConnection, u: String, t: Tag): Boolean {
        val key = ContactKeys.hex(t.theirKey)
        if (confirmed(u)) return keys?.differs(u, key) == false
        return when (atKnownAddress(c, u)) {
            KnownContacts.Place.CHOSEN -> {
                keys?.confirm(u, key)
                true
            }

            // good for a first meeting; the key counts for this contact until another is shown at its own address
            KnownContacts.Place.DIRECTORY -> {
                keys?.heard(u, key)
                keys?.differs(u, key) != true
            }

            KnownContacts.Place.ELSEWHERE -> keys?.of(u) == key

            null -> keys?.differs(u, key) != true
        }
    }

    /** Accepted on the word of the directory alone. */
    fun unsure(c: PeerConnection): Boolean = provedKey(c) == null && atKnownAddress(c, user(c)) == KnownContacts.Place.DIRECTORY

    /** The key the client of [c] proved it owns, on this connection; null when it did not. */
    fun provedKey(c: PeerConnection): String? =
        (c.extTag as? Tag)?.takeIf { it.verified && it.user == user(c) }?.let { ContactKeys.hex(it.theirKey) }

    /** True when [c] names a user we know, without proving it is that one. */
    fun doubtful(c: PeerConnection): Boolean =
        proven(c) != true && ((signs() && keys?.differs(user(c), null) == true) || atKnownAddress(c, user(c)) == KnownContacts.Place.ELSEWHERE)

    /** Runs [action] when the identity of [c] is settled either way: now, or in a moment, in order. */
    fun whenSettled(c: PeerConnection, action: () -> Unit) {
        val t = tag(c)
        if (t.waiting.isEmpty() && proven(c) != null) {
            action()
            return
        }
        if (t.waiting.size >= MAX_WAITING) return // a flood: nobody asks that much in a few seconds
        t.waiting.addLast(action)
        held.add(c)
    }

    private fun settle(c: PeerConnection) {
        val t = c.extTag as? Tag ?: return
        while (proven(c) != null) {
            val action = t.waiting.removeFirstOrNull() ?: break
            // what a client sent may be unreadable: only that packet is lost
            runCatching(action).onFailure { Journal.d(TAG, "Paquet en attente illisible : ${it.message}") }
        }
        if (t.waiting.isEmpty()) held.remove(c)
    }

    /** Once a second: a client that never answers does not make anything wait for ever. */
    fun tick() = held.toList().forEach(::settle)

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
        if (tag(c).user != u) c.extTag = Tag().also { n -> n.user = u; n.since = tag(c).since }
        if (!enabled || key() == null || c.remote().secureIdent() == 0) {
            if (states[u] != IdentState.VERIFIED) states[u] = IdentState.NOT_SUPPORTED
            settle(c)
            return
        }
        val t = tag(c)
        if (t.verified) return
        t.theirKey = credits.get(u).publicKey
        // the key of a contact is certain; another one is asked again, the credits may hold anybody's
        val known = confirmed(u) && keys?.differs(u, ContactKeys.hex(t.theirKey)) == false
        if (t.since == 0L) t.since = now()
        t.challengeBefore = t.challengeFor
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
        val t = tag(c)
        if (t.verified) return
        t.theirKey = k
        if (t.wantSignature) signSoon(c)
        if (!credits.setKey(u, k)) {
            // the credits may hold the key of somebody who came first under this user hash (ED-94)
            if (!confirmed(u) && atKnownAddress(c, u) == KnownContacts.Place.CHOSEN) {
                credits.replaceKey(u, k)
                states[u] = IdentState.PENDING
                return
            }
            states[u] = IdentState.BAD_GUY
            Journal.i(TAG, "${Journal.hidden(c.remoteName() ?: u)} présente une autre clé que celle connue pour son identifiant : crédits refusés")
        }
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
        val theirKey = t.theirKey
        val mine = key() ?: return
        if (theirKey.isEmpty()) return
        val sig = p.copyOfRange(1, 1 + len)
        val ip = when (ipKind) {
            CIP_LOCALCLIENT -> c.socketAddress()?.address?.address // the address it signs is its own, as we see it
            CIP_REMOTECLIENT -> idBytes(ourId())
            else -> ByteArray(4)
        }
        fun signed(challenge: Long): Boolean {
            val msg = mine.publicKey + le(4) { putInt(challenge.toInt()) } + if (ipKind != 0) (ip ?: ByteArray(4)) + byteArrayOf(ipKind.toByte()) else ByteArray(0)
            return RsaKey.verify(theirKey, msg, sig)
        }
        val ok = signed(t.challengeFor) || (t.challengeBefore != 0L && signed(t.challengeBefore))
        val credited = credits.get(u).publicKey.contentEquals(theirKey)
        if (credited && states[u] != IdentState.BAD_GUY) states[u] = if (ok) IdentState.VERIFIED else IdentState.FAILED
        t.verified = ok
        t.failed = !ok
        settle(c)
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
        val theirKey = t.theirKey.takeIf { it.isNotEmpty() } ?: credits.get(user(c)).publicKey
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

    override fun onDisconnect(c: PeerConnection) {
        // a message received just before the end is not lost
        (c.extTag as? Tag)?.failed = true
        try {
            settle(c)
        } finally {
            held.remove(c)
            c.extTag = null
        }
    }

    private companion object {
        const val SIGN_DELAY_MS = 700L

        /** Longest wait for a signature: two round trips and [SIGN_DELAY_MS], with room to spare. */
        const val CHECK_MS = 8_000L
        const val MAX_WAITING = 32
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
