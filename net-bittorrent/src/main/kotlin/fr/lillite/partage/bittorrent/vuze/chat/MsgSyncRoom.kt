package fr.lillite.partage.bittorrent.vuze.chat

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.vuze.VuzeContact
import java.security.SecureRandom
import java.util.LinkedList

/** What a room needs of the Vuze DHT: calls to nodes, and the entries under its key. */
interface MsgSyncNet {
    /** Our contact as the other nodes see it. */
    val self: VuzeContact

    /** Writes [data] to [to]'s handler [transferKey] and gives its answer (null: none came). Blocks. */
    fun call(to: VuzeContact, transferKey: ByteArray, data: ByteArray): ByteArray?

    /** The values under [key] in the DHT, each with the contact that wrote it. Blocks. */
    fun lookup(key: ByteArray): List<Pair<VuzeContact, ByteArray>>

    /** Writes our [value] under [key]. Blocks. */
    fun register(key: ByteArray, value: ByteArray)
}

/** A node of a room: the contact it was seen at, its 8-byte id, its public key once known. */
class MsgSyncNode internal constructor(contact: VuzeContact, val uid: ByteArray, publicKey: ByteArray?) {
    @Volatile var contact: VuzeContact = contact
        internal set

    @Volatile var publicKey: ByteArray? = publicKey
        internal set

    @Volatile internal var fails = 0

    @Volatile internal var lastAlive = 0L

    /** Time of its newest message: a newer one may bring a newer contact. */
    @Volatile internal var latest = 0L
    val address: String get() = MsgSyncWire.address(contact)
}

/** One message of a room, as azmsgsync keeps it. [ageSecs] counts from when it was written. */
class MsgSyncMessage internal constructor(
    val node: MsgSyncNode,
    val id: ByteArray,
    val content: ByteArray,
    val control: ByteArray?,
    val signature: ByteArray,
    private val ageWhenReceived: Int,
    private val receivedAt: Long,
    val history: ByteArray,
    val mine: Boolean,
) {
    @Volatile internal var deliveries = 0

    @Volatile internal var seen = 0

    fun ageSecs(now: Long): Int = (ageWhenReceived + (now - receivedAt).coerceAtLeast(0) / 1000).toInt()

    /** When it was written (by its receiver's clock). */
    val writtenAt: Long get() = receivedAt - ageWhenReceived * 1000L

    /** Seen by another node (it came back in a bloom, or was asked for): delivered. */
    val delivered: Boolean get() = deliveries > 0 || seen > 0
}

/**
 * LF-18 (BU-150): one chat room of azmsgsync (BiglyBT's « Message Sync »), the protocol of
 * MsgSyncHandler version 5: nodes find each other under the room's key in the Vuze DHT, then each
 * one, every few seconds, sends a random node a bloom filter of the signatures it holds, and gets
 * back the messages it lacks (signed, encrypted under the room's secret). At most 128 messages and
 * 128 nodes. [identity] is ours in this room (id, key pair), kept by the caller so our pseudonym
 * and our signatures stay the same across starts.
 */
// the protocol's steps, one function each as in BiglyBT's MsgSyncHandler: split up, they would only scatter it
@Suppress("TooManyFunctions")
class MsgSyncRoom(
    val userKey: ByteArray,
    private val net: MsgSyncNet,
    val identity: Identity,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onMessage: (MsgSyncMessage) -> Unit = {},
) {
    /** Our id (8 bytes) and key pair in a room. */
    class Identity(val uid: ByteArray, val keys: MsgSyncCrypto.Keys) {
        companion object {
            fun create(random: SecureRandom = SecureRandom()) = Identity(ByteArray(UID).also(random::nextBytes), MsgSyncCrypto.newKeys(random))
        }
    }

    private class Bloom(val mutation: Int, val createdAt: Long, val rand: ByteArray, val bloom: MsgSyncBloom, val count: Int, val newCount: Int, val oldest: Long)

    private val random = SecureRandom()
    val listenKey: ByteArray = MsgSyncCrypto.listenKey(userKey)
    private val secret = MsgSyncCrypto.generalSecret(userKey)

    /** « name[pk=…&ro=1] »: a room of which only [managingKey] writes. */
    private val managingKey: ByteArray?
    private val readOnly: Boolean
    val name: String

    private val lock = Any()
    private val nodes = LinkedHashMap<String, MutableList<MsgSyncNode>>()
    private val messages = LinkedList<MsgSyncMessage>()
    private val signatures = HashSet<String>()
    private val deleted = object : LinkedHashMap<String, Unit>(MAX_DELETED, LOAD, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > MAX_DELETED
    }
    private val requests = object : LinkedHashMap<String, Unit>(MAX_REQUESTS, LOAD, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > MAX_REQUESTS
    }
    private var mutation = 0
    private var newCount = 0
    private var lastBloom: Bloom? = null
    private val sent = IntArray(SEND_LIMIT)
    private var sentPos = 0
    private val active = HashSet<MsgSyncNode>()

    @Volatile private var biasedIn: MsgSyncNode? = null

    @Volatile private var biasedOut: MsgSyncNode? = null

    @Volatile private var randomLive: MsgSyncNode? = null

    @Volatile private var registeredAt = -1L

    @Volatile private var lastDhtCheck = 0L

    @Volatile private var checkingDht = false

    @Volatile var running = false
        private set
    val me: MsgSyncNode = MsgSyncNode(net.self, identity.uid, identity.keys.publicKey)
    private val createdAt = clock()

    init {
        val s = userKey.toString(Charsets.UTF_8)
        val at = s.lastIndexOf('[')
        var pk: ByteArray? = null
        var ro = false
        if (at >= 0 && s.endsWith("]")) {
            name = s.substring(0, at).trim()
            s.substring(at + 1, s.length - 1).split('&').mapNotNull { a -> a.split('=', limit = 2).takeIf { it.size == 2 } }.forEach { (k, v) ->
                if (k == "pk") pk = runCatching { Base32.decode(v) }.getOrNull()
                if (k == "ro") ro = v == "1"
            }
        } else {
            name = s
        }
        managingKey = pk
        readOnly = ro && pk != null
    }

    fun messages(): List<MsgSyncMessage> = synchronized(lock) { messages.toList() }

    fun nodeCount(): Int = synchronized(lock) { nodes.values.sumOf { it.size } }

    fun liveCount(): Int = synchronized(lock) { nodes.values.sumOf { l -> l.count { it.fails == 0 && it.lastAlive > 0 } } }

    /** Whether only the room's manager writes in it (« ro=1 »): our messages are refused there unless ours is that key. */
    val writable: Boolean get() = !readOnly || managingKey?.contentEquals(identity.keys.publicKey) == true

    // ---- sending

    enum class Sent { SENT, FLOODING, TOO_LONG, READ_ONLY }

    /**
     * Signs and adds our message [content] (the chat's bencoded payload), then hands it to the next
     * synchronisations. Refused beyond 30 messages a minute (azmsgsync bans flooders) or 600 bytes.
     */
    fun post(content: ByteArray, control: ByteArray? = null): Sent {
        if (!writable) return Sent.READ_ONLY
        if (content.size > MAX_MESSAGE) return Sent.TOO_LONG
        val nowS = (clock() / 1000).toInt()
        synchronized(sent) {
            if (sent.count { it > 0 && it >= nowS - SEND_WINDOW_S } >= SEND_LIMIT * 3 / 4) return Sent.FLOODING
            sent[sentPos++ % sent.size] = nowS
        }
        val id = ByteArray(ID).also(random::nextBytes)
        val sig = MsgSyncCrypto.sign(identity.keys, identity.uid, id, content, control ?: ByteArray(0))
        add(MsgSyncMessage(me, id, content, control, sig, 0, clock(), ByteArray(0), mine = true), null, incoming = false)
        return Sent.SENT
    }

    // ---- nodes

    private fun nodeOf(contact: VuzeContact, uid: ByteArray, publicKey: ByteArray?): MsgSyncNode? = synchronized(lock) {
        // LF-19: a room lives on one network: an I2P node in a public room (or the reverse) can never be reached
        val otherNetwork = (contact.i2p != null) != (net.self.i2p != null)
        if (uid.size != UID || uid.contentEquals(identity.uid) || otherNetwork) return null
        val list = nodes.getOrPut(hex(uid)) { ArrayList() }
        val same = list.firstOrNull { it.contact.address == contact.address }
        if (same != null) {
            if (same.publicKey == null && publicKey != null) same.publicKey = publicKey
            return same
        }
        if (nodes.values.sumOf { it.size } >= MAX_NODES * 2) return null
        MsgSyncNode(contact, uid, publicKey).also { list += it }
    }

    private fun remove(node: MsgSyncNode): Unit = synchronized(lock) {
        val list = nodes[hex(node.uid)] ?: return
        list.remove(node)
        if (list.isEmpty()) nodes.remove(hex(node.uid))
    }

    private fun alive(node: MsgSyncNode) {
        node.fails = 0
        node.lastAlive = clock()
    }

    // ---- messages

    /** Adds a message (ours or received); false when known, deleted, refused or pushed out at once. */
    private fun add(msg: MsgSyncMessage, contactMap: VuzeContact?, incoming: Boolean): Boolean {
        if (incoming && readOnly && !fromManager(msg)) return false
        if (incoming && contactMap != null && msg.writtenAt > msg.node.latest) {
            msg.node.contact = contactMap
            msg.node.latest = msg.writtenAt
        }
        if (!insert(msg)) return false
        // a control message with nothing to show (a deletion, a key) is not shown
        val silent = incoming && msg.content.isEmpty() && msg.control != null
        if (!silent) runCatching { onMessage(msg) }
        return true
    }

    private fun fromManager(msg: MsgSyncMessage): Boolean {
        val pk = msg.node.publicKey
        val managing = managingKey
        return managing != null && pk != null && pk.contentEquals(managing)
    }

    /** Puts [msg] in its place by age, newest last; false when known, deleted, or the oldest at once pushed out. */
    private fun insert(msg: MsgSyncMessage): Boolean {
        val sig = hex(msg.signature)
        synchronized(lock) {
            if (sig in signatures || hex(inverted(msg.signature)) in deleted) return false
            signatures += sig
            val n = messages.size
            val now = clock()
            val age = msg.ageSecs(now)
            // newest last: after the last one at least as old
            var at = messages.indexOfLast { it.ageSecs(now) >= age } + 1
            messages.add(at, msg)
            if (messages.size > MAX_MESSAGES) {
                val out = messages.removeFirst()
                signatures.remove(hex(out.signature))
                deleted[hex(inverted(out.signature))] = Unit
                mutation++
                if (out === msg) return false
                at--
            }
            mutation++
            if (at > n / 2) newCount++
        }
        return true
    }

    private fun inverted(b: ByteArray) = ByteArray(b.size) { (b[it].toInt() xor 0xff).toByte() }

    /** The bloom of what we hold, rebuilt at most every 30 s while nothing changes (buildBloom): 64 tries for one without false positive. */
    private fun bloom(): Bloom? {
        synchronized(lock) {
            val now = clock()
            lastBloom?.takeIf { it.mutation == mutation && now - it.createdAt < BLOOM_REUSE_MS }?.let { return it }
            val oldest = if (messages.size == MAX_MESSAGES) messages.first.writtenAt else 0L
            repeat(BLOOM_TRIES) { freshBloom(now, oldest)?.let { b -> return b.also { lastBloom = it } } }
            return null
        }
    }

    /** One try (under [lock]): null when a key is already in the filter before it is added (a false positive). */
    private fun freshBloom(now: Long, oldest: Long): Bloom? {
        val rand = ByteArray(RAND).also(random::nextBytes)
        val keys = bloomKeys(rand)
        val bloom = MsgSyncBloom(maxOf(MIN_BLOOM_BITS, keys.size * BITS_PER_KEY + random.nextInt(BLOOM_JITTER)))
        for (k in keys) {
            if (k in bloom) return null
            bloom.add(k)
        }
        return Bloom(mutation, now, rand, bloom, messages.size, newCount, oldest)
    }

    /** What the filter holds: each node's key with its address, each message's signature, each deletion; all XOR [rand]. */
    private fun bloomKeys(rand: ByteArray): Collection<ByteArray> {
        val keys = LinkedHashMap<String, ByteArray>()
        val done = HashSet<MsgSyncNode>()
        messages.forEach { m ->
            val pub = m.node.publicKey
            if (done.add(m.node) && pub != null) xor(pub + m.node.address.toByteArray(Charsets.UTF_8), rand).let { keys[hex(it)] = it }
            xor(m.signature, rand).let { keys[hex(it)] = it }
        }
        deleted.keys.forEach { d -> xor(unhex(d), rand).let { keys[hex(it)] = it } }
        return keys.values
    }

    private fun xor(b: ByteArray, rand: ByteArray): ByteArray = b.copyOf().also { c -> for (i in rand.indices) if (i < c.size) c[i] = (c[i].toInt() xor rand[i].toInt()).toByte() }

    // ---- synchronising with a node (our side)

    /** One synchronisation with [node]: our bloom out, the messages we lack back. Blocks for up to a call's time. */
    fun syncWith(node: MsgSyncNode): Int {
        val b = bloom() ?: return 0
        val reply = net.call(node.contact, listenKey, MsgSyncCrypto.encrypt(secret, Bencode.encode(syncRequest(b)), random))
            ?.let { MsgSyncCrypto.decrypt(secret, it) }?.let(MsgSyncWire::decodeMap)
        return when {
            reply == null -> {
                node.fails++
                0
            }

            MsgSyncWire.long(reply, "t") != RT_SYNC_REPLY.toLong() || MsgSyncWire.long(reply, "s") == STATUS_LOOPBACK.toLong() -> {
                remove(node)
                0
            }

            else -> {
                alive(node)
                readReply(node, reply)
            }
        }
    }

    private fun syncRequest(b: Bloom): Map<String, Any> {
        val req = HashMap<String, Any>()
        req["v"] = VERSION.toLong()
        req["t"] = RT_SYNC_REQUEST.toLong()
        req["u"] = identity.uid
        req["q"] = ByteArray(REQUEST_ID).also(random::nextBytes)
        req["b"] = b.bloom.toMap()
        req["r"] = b.rand
        req["m"] = b.count.toLong()
        req["p"] = b.newCount.toLong()
        if (b.oldest > 0 && clock() > b.oldest) req["o"] = ((clock() - b.oldest) / 1000)
        return req
    }

    /** The messages of a reply, plain or gzipped, and the node it offers; more waiting there biases our next sync to it. */
    private fun readReply(node: MsgSyncNode, reply: Map<*, *>): Int {
        val list = (reply["m"] as? List<*>) ?: MsgSyncWire.bytes(reply, "z")?.let { MsgSyncWire.gunzip(it, MAX_REPLY_INFLATED) }
            ?.let(MsgSyncWire::decodeMap)?.get("m") as? List<*>
        val got = list?.let { receive(node, it) } ?: 0
        val more = MsgSyncWire.long(reply, "x") ?: 0
        if (more > 0 && got >= 2 && biasedOut == null) biasedOut = node
        (reply["n"] as? Map<*, *>)?.let { n ->
            val uid = MsgSyncWire.bytes(n, "u")
            val c = MsgSyncWire.contactOf(n["c"])
            if (uid != null && c != null) nodeOf(c, uid, null)
        }
        return got
    }

    /** A message as it came, before its signature is checked. */
    private class Received(
        val uid: ByteArray,
        val id: ByteArray,
        val content: ByteArray,
        val control: ByteArray?,
        val signature: ByteArray,
        val age: Int,
        val history: ByteArray,
        val publicKey: ByteArray?,
        val contact: VuzeContact?,
    )

    /** Checks and adds the messages of a reply (receiveMessages): each signature against the key of its node. */
    private fun receive(from: MsgSyncNode, list: List<*>): Int = list.take(MAX_MESSAGES).count { e ->
        val r = (e as? Map<*, *>)?.let(::parse)
        val node = r?.let { signer(from, it) }
        r != null && node != null &&
            add(MsgSyncMessage(node, r.id, r.content, r.control, r.signature, r.age, clock(), r.history, mine = false), r.contact, incoming = true)
    }

    private fun parse(m: Map<*, *>): Received? {
        val uid = MsgSyncWire.bytes(m, "u")?.takeIf { it.size == UID } ?: return null
        val id = MsgSyncWire.bytes(m, "i") ?: return null
        val content = MsgSyncWire.bytes(m, "c")?.takeIf { it.size <= MAX_MESSAGE } ?: return null
        return parseSigned(m, uid, id, content)
    }

    private fun parseSigned(m: Map<*, *>, uid: ByteArray, id: ByteArray, content: ByteArray): Received? {
        val sig = MsgSyncWire.bytes(m, "s") ?: return null
        val age = MsgSyncWire.long(m, "a")?.coerceIn(0, MAX_AGE_S)?.toInt() ?: return null
        val history = MsgSyncWire.bytes(m, "h")?.takeIf { it.size <= MAX_HISTORY } ?: ByteArray(0)
        return Received(uid, id, content, MsgSyncWire.bytes(m, "$"), sig, age, history, MsgSyncWire.bytes(m, "p"), MsgSyncWire.contactOf(m["k"]))
    }

    /** The node that signed [r]: one we know by its key, or a new one whose key and contact came with it; never us. */
    private fun signer(from: MsgSyncNode, r: Received): MsgSyncNode? {
        if (r.uid.contentEquals(identity.uid)) return null
        val signed = arrayOf(r.uid, r.id, r.content, r.control ?: ByteArray(0))
        val known = synchronized(lock) { nodes[hex(r.uid)]?.toList().orEmpty() }
        return known.firstOrNull { n -> n.publicKey?.let { MsgSyncCrypto.verify(it, r.signature, *signed) } == true }
            ?: r.publicKey?.takeIf { MsgSyncCrypto.verify(it, r.signature, *signed) }?.let { nodeOf(r.contact ?: from.contact, r.uid, it) }
    }

    // ---- answering a node (their side)

    /** A synchronisation request, read. */
    private class SyncAsk(val version: Long, val rand: ByteArray, val uid: ByteArray, val bloom: MsgSyncBloom?, val theyHave: Int, val oldest: Long)

    /** What we hold against their bloom: what they lack, how many we hold, how many of ours they deleted. */
    private class Compared(val missing: List<MsgSyncMessage>, val weHave: Int, val theyDeleted: Int)

    /** Answers a call on the room's key (MsgSyncHandler.handleRead): a synchronisation request; anything else gets nothing. */
    fun handle(from: VuzeContact, data: ByteArray): ByteArray? {
        val ask = readAsk(data) ?: return null
        val reply = HashMap<String, Any>()
        reply["t"] = RT_SYNC_REPLY.toLong()
        if (ask.uid.contentEquals(identity.uid)) {
            reply["s"] = STATUS_LOOPBACK.toLong()
        } else {
            val bloom = ask.bloom ?: return null
            reply["s"] = STATUS_OK.toLong()
            answer(from, ask, bloom, reply)
        }
        return MsgSyncCrypto.encrypt(secret, Bencode.encode(reply), random)
    }

    private fun readAsk(data: ByteArray): SyncAsk? {
        val req = MsgSyncCrypto.decrypt(secret, data)?.let(MsgSyncWire::decodeMap) ?: return null
        if (MsgSyncWire.long(req, "t") != RT_SYNC_REQUEST.toLong()) return null
        val version = MsgSyncWire.long(req, "v")?.takeIf { it >= MIN_VERSION } ?: return null
        return askOf(req, version)
    }

    /** The rest of a request; each request id is answered once (a request seen again, by a loop or a replay, gets nothing). */
    private fun askOf(req: Map<*, *>, version: Long): SyncAsk? {
        val rand = MsgSyncWire.bytes(req, "r")?.takeIf { it.size == RAND } ?: return null
        val requestId = MsgSyncWire.bytes(req, "q") ?: rand
        val fresh = synchronized(lock) { requests.put(hex(requestId), Unit) == null }
        val uid = MsgSyncWire.bytes(req, "u")
        if (uid == null || !fresh) return null
        val bloom = (req["b"] as? Map<*, *>)?.let(MsgSyncBloom::fromMap)
        val theyHave = MsgSyncWire.long(req, "m")?.toInt() ?: -1
        return SyncAsk(version, rand, uid, bloom, theyHave, (MsgSyncWire.long(req, "o") ?: 0).coerceAtLeast(0))
    }

    private fun answer(from: VuzeContact, ask: SyncAsk, bloom: MsgSyncBloom, reply: HashMap<String, Any>) {
        val caller = nodeOf(from, ask.uid, null)?.also(::alive)
        val c = compare(ask, bloom)
        val more = putMessages(c.missing, ask.rand, bloom, reply)
        // they hold more than we do (or deleted some of ours): our next sync goes to them
        val behind = ask.theyHave > c.weHave || (ask.theyHave == c.weHave && c.theyDeleted > 0)
        if (caller != null && behind && biasedIn == null) biasedIn = caller
        randomLive?.takeIf { it !== caller }?.let { reply["n"] = mapOf("u" to it.uid, "c" to MsgSyncWire.contactToMap(it.contact)) }
        if (more > 0) reply["x"] = more.toLong()
    }

    private fun compare(ask: SyncAsk, bloom: MsgSyncBloom): Compared {
        val now = clock()
        val missing = ArrayList<MsgSyncMessage>()
        var theyDeleted = 0
        synchronized(lock) {
            val both = ArrayList<MsgSyncMessage>()
            for (m in messages) {
                val s = xor(m.signature, ask.rand)
                when {
                    s in bloom -> both += m
                    inverted(s) in bloom -> theyDeleted++
                    ask.oldest > 0 && m.ageSecs(now) - ask.oldest >= TOO_OLD_S -> Unit
                    ask.version < CONTROL_VERSION && m.control != null -> Unit
                    else -> missing += m
                }
            }
            both.forEach { it.seen++ }
            return Compared(missing, messages.size, theyDeleted)
        }
    }

    /** Puts what fits of [missing] in the reply (gzipped when smaller); returns how many did not fit. */
    private fun putMessages(missing: List<MsgSyncMessage>, rand: ByteArray, bloom: MsgSyncBloom, reply: HashMap<String, Any>): Int {
        val now = clock()
        var size = 0
        var more = 0
        val done = HashSet<MsgSyncNode>()
        val list = ArrayList<Map<String, Any>>()
        for (m in missing) {
            val bytes = m.content.size + (m.control?.size ?: 0)
            if (size + bytes > MAX_REPLY) {
                more++
                continue
            }
            size += bytes
            m.deliveries++
            list += entryOf(m, now, rand, bloom, done)
        }
        if (list.isNotEmpty()) {
            val plain = Bencode.encode(mapOf("m" to list))
            val z = MsgSyncWire.gzip(plain)
            if (z.size < plain.size) reply["z"] = z else reply["m"] = list
        }
        return more
    }

    /** One message of a reply; its node's key and contact go with the first message of that node they lack. */
    private fun entryOf(m: MsgSyncMessage, now: Long, rand: ByteArray, bloom: MsgSyncBloom, done: HashSet<MsgSyncNode>): Map<String, Any> {
        val e = HashMap<String, Any>()
        e["u"] = m.node.uid
        e["i"] = m.id
        e["c"] = m.content
        e["s"] = m.signature
        e["a"] = m.ageSecs(now).toLong()
        e["h"] = m.history
        m.control?.let { e["$"] = it }
        val pub = m.node.publicKey
        if (done.add(m.node) && pub != null && xor(pub + m.node.address.toByteArray(Charsets.UTF_8), rand) !in bloom) {
            e["p"] = pub
            e["k"] = MsgSyncWire.contactToMap(if (m.node === me) net.self else m.node.contact)
        }
        return e
    }

    // ---- the DHT

    /** Reads the room's entries (nodes), and writes ours once (checkDHT). Blocks. */
    fun checkDht() {
        if (checkingDht) return
        checkingDht = true
        try {
            lastDhtCheck = clock()
            val found = net.lookup(listenKey)
            found.forEach { (c, v) ->
                val uid = MsgSyncWire.decodeMap(v)?.let { MsgSyncWire.bytes(it, "u") }
                if (uid != null) nodeOf(c, uid, null)
            }
            val now = clock()
            if (registeredAt == -1L || (!running && now - registeredAt > REREGISTER_MS)) {
                registeredAt = now
                // enough nodes already under the key: BiglyBT then does not add itself (« diversified »)
                if (found.size < ENOUGH_NODES) net.register(listenKey, Bencode.encode(mapOf("u" to identity.uid)))
            }
            running = true
        } finally {
            checkingDht = false
        }
    }

    // ---- the clock

    /**
     * One tick of 2.5 s (MsgSyncHandler.timerTick): every minute the dead nodes go and the DHT is read
     * again when few are alive; a synchronisation every tick while the room is busy, fewer when quiet.
     * [run] starts blocking work elsewhere (false: no room for it now).
     */
    fun tick(count: Int, anonymous: Boolean, run: (() -> Unit) -> Boolean) {
        if (count % NODE_CHECK_TICKS == 0 || !running) tidyNodes(run)
        val now = clock()
        val quietS = synchronized(lock) { messages.lastOrNull()?.ageSecs(now) ?: ((now - createdAt) / 1000).toInt() }
        var every = if (anonymous) 2 else 1
        every *= when {
            quietS < 2 * 60 -> 1
            quietS < 5 * 60 -> 2
            quietS < 60 * 60 -> 3
            else -> 4
        }
        if (count % every == 0) sync(run)
    }

    private fun tidyNodes(run: (() -> Unit) -> Boolean) {
        val live: Int
        synchronized(lock) {
            val all = nodes.values.flatten()
            pickGone(all).forEach { n -> nodes[hex(n.uid)]?.remove(n) }
            nodes.entries.removeIf { it.value.isEmpty() }
            live = nodes.values.sumOf { l -> l.count { it.fails == 0 && it.lastAlive > 0 } }
        }
        if (dhtDue(live) && !checkingDht) run { checkDht() }
    }

    /** The nodes to drop: those that failed twice; over 128, the failing first, then the never answered, then living ones at random. */
    private fun pickGone(all: List<MsgSyncNode>): List<MsgSyncNode> {
        val gone = all.filter { it.fails > 1 }.toMutableList()
        val excess = all.size - gone.size - MAX_NODES
        if (excess > 0) {
            val failing = all.filter { it.fails == 1 }
            val untried = all.filter { it.fails == 0 && it.lastAlive == 0L }
            val living = all.filter { it.fails == 0 && it.lastAlive > 0 }.shuffled()
            gone += (failing + untried + living).take(excess)
        } else {
            // never fewer than 3: some dead ones stay, picked at random
            val left = all.size - gone.size
            repeat(minOf(MIN_NODES - left, gone.size).coerceAtLeast(0)) { gone.removeAt(random.nextInt(gone.size)) }
        }
        return gone
    }

    /** When the DHT is read again: the fewer nodes alive, the sooner (MsgSyncHandler's checkDHT cadence). */
    private fun dhtDue(live: Int): Boolean {
        val elapsed = clock() - lastDhtCheck
        return when {
            !running || live == 0 -> true
            live < 50 -> elapsed > live * MINUTE
            live < 100 -> elapsed > live * 2 * MINUTE
            else -> elapsed > live * 4 * MINUTE
        }
    }

    private fun sync(run: (() -> Unit) -> Boolean) {
        val node = synchronized(lock) {
            if (active.size > MAX_CONCURRENT) return
            val all = nodes.values.flatten().filter { it !in active }
            val notFailed = all.filter { it.fails == 0 }
            val live = notFailed.filter { it.lastAlive > 0 }
            if (notFailed.isNotEmpty()) randomLive = notFailed.random()
            val pick = biasedOut?.takeIf { it in live }.also { biasedOut = null }
                ?: biasedIn?.takeIf { it in notFailed }.also { biasedIn = null }
                ?: (if (active.count { it.fails > 0 } >= MAX_FAILED_ACTIVE) notFailed else all).randomOrNull()
                ?: return
            active += pick
            pick
        }
        val started = run {
            try {
                syncWith(node)
            } finally {
                synchronized(lock) { active.remove(node) }
            }
        }
        if (!started) synchronized(lock) { active.remove(node) }
    }

    companion object {
        const val VERSION = 5
        const val MIN_VERSION = 4
        const val CONTROL_VERSION = 5
        const val RT_SYNC_REQUEST = 0
        const val RT_SYNC_REPLY = 1
        const val STATUS_OK = 1
        const val STATUS_LOOPBACK = 2
        const val UID = 8
        const val ID = 8
        const val RAND = 8
        const val REQUEST_ID = 6
        const val MAX_MESSAGES = 128
        const val MAX_DELETED = 128
        const val MAX_NODES = 128
        const val MIN_NODES = 3
        const val MAX_MESSAGE = 600
        const val MAX_REPLY = 4 * 1024
        const val MAX_REPLY_INFLATED = 64 * 1024
        const val MAX_HISTORY = 80
        const val MAX_REQUESTS = 512
        const val MAX_CONCURRENT = 5
        const val MAX_FAILED_ACTIVE = 2
        const val MIN_BLOOM_BITS = 64
        const val BITS_PER_KEY = 10
        const val BLOOM_JITTER = 19
        const val BLOOM_TRIES = 64
        const val BLOOM_REUSE_MS = 30_000L
        const val TOO_OLD_S = 5 * 60
        const val MAX_AGE_S = 365L * 24 * 3600
        const val SEND_LIMIT = 30
        const val SEND_WINDOW_S = 60
        const val NODE_CHECK_TICKS = 24
        const val TICK_MS = 2_500L
        const val REREGISTER_MS = 20 * 60_000L
        const val ENOUGH_NODES = 32
        private const val MINUTE = 60_000L
        private const val LOAD = 0.75f

        internal fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

        internal fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}

/** RFC 4648 base32 without padding, as BiglyBT's Base32 (« pk= » of a managed room). */
internal object Base32 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun decode(s: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (ch in s.uppercase()) {
            val v = ALPHABET.indexOf(ch)
            require(v >= 0) { "base32" }
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xff)
            }
        }
        return out.toByteArray()
    }
}
