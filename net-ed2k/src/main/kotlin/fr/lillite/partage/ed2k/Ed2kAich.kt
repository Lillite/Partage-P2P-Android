package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import org.dkf.jed2k.ClientExtension
import org.dkf.jed2k.PeerConnection
import org.dkf.jed2k.Session
import org.dkf.jed2k.Transfer
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.RawPacket
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** What AICH did, for the statistics screen. */
data class AichStats(val requests: Long, val answers: Long, val corruptParts: Long, val repairedParts: Long, val savedBytes: Long, val bans: Long)

/**
 * eMule's AICH (Advanced Intelligent Corruption Handling), both sides:
 *  - we answer OP_AICHFILEHASHREQ (0x9E) and OP_AICHREQUEST (0x9B) for our shared files;
 *  - when a downloaded part fails its MD4 check and the file's AICH root is trusted, we ask
 *    a source for the part's recovery data, find the bad 180 KiB blocks and download only
 *    those again, and ban whoever sent them.
 * The root is trusted when it came with the ed2k link (h=…) or, as in eMule, when at least
 * 10 different addresses announce it with 92 % agreement.
 */
class Ed2kAich(
    private val dataDir: File,
    private val shared: SharedFiles,
    private val bans: Bans,
    private val sessionRef: () -> Session?,
    private val now: () -> Long = { System.currentTimeMillis() },
) : ClientExtension {
    @Volatile var enabled = true
    /** Files shared with some people only are not described to the others (ED-94). */
    @Volatile var mayGet: (PeerConnection, String) -> Boolean = { _, _ -> true }
    /** Hours a client that sent corrupt data stays banned (0: no ban). */
    @Volatile var corruptBanHours = 3

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "aich").apply { isDaemon = true } }
    private val trustedFile = File(dataDir, "aich-trusted.tsv")
    /** md4 hex -> AICH root given by a link. */
    private val linked = ConcurrentHashMap<String, ByteArray>()
    /** md4 hex -> (root hex -> addresses announcing it). */
    private val votes = ConcurrentHashMap<String, MutableMap<String, MutableSet<String>>>()
    /** Download connections: what each says the root is (null while unknown). */
    private class Peer(val md4: String, var root: ByteArray?)
    private val peers = ConcurrentHashMap<PeerConnection, Peer>()

    private class Pending(val t: Transfer, val part: Int, val writers: Array<Endpoint?>, val master: ByteArray, var conn: PeerConnection?, var deadline: Long, val tried: MutableSet<PeerConnection>, val started: Long)
    private val pending = ConcurrentHashMap<String, Pending>() // "md4:part"
    private val computing = ConcurrentHashMap.newKeySet<String>()
    /** Address -> [corrupt bytes, good bytes] it sent in parts checked by AICH. */
    private val blackBox = ConcurrentHashMap<String, LongArray>()

    private val requests = AtomicLong(); private val answers = AtomicLong(); private val corrupt = AtomicLong()
    private val repaired = AtomicLong(); private val saved = AtomicLong(); private val banned = AtomicLong()
    fun stats() = AichStats(requests.get(), answers.get(), corrupt.get(), repaired.get(), saved.get(), banned.get())

    init { load() }

    // ---- trust ----

    /** Remembers the AICH root of a link (base32), trusted from then on. */
    fun trustLink(md4Hex: String, base32: String?) {
        val root = base32?.let { Base32.decode(it) }?.takeIf { it.size == Aich.HASH } ?: return
        linked[md4Hex.lowercase()] = root
        save()
    }

    fun forget(md4Hex: String) { if (linked.remove(md4Hex.lowercase()) != null) save(); votes.remove(md4Hex.lowercase()) }

    fun trusted(md4Hex: String): ByteArray? {
        linked[md4Hex]?.let { return it }
        val v = votes[md4Hex] ?: return null
        synchronized(v) {
            val total = v.values.sumOf { it.size }
            val best = v.maxByOrNull { it.value.size } ?: return null
            if (total >= MIN_IPS && best.value.size * 100 >= total * MIN_PERCENT) return hex(best.key)
        }
        return null
    }

    /** A backup was put back. */
    fun reload() {
        linked.clear()
        load()
    }

    private fun load() {
        runCatching {
            if (!trustedFile.isFile) return
            trustedFile.readLines().forEach { l ->
                val p = l.split('\t')
                if (p.size == 2 && p[0].length == 32) Base32.decode(p[1])?.let { linked[p[0]] = it }
            }
        }
    }

    private fun save() {
        runCatching {
            dataDir.mkdirs()
            trustedFile.writeTextAtomically(linked.entries.joinToString("") { "${it.key}\t${Base32.encode(it.value)}\n" })
        }
    }

    // ---- ClientExtension ----

    override fun aichVersion(): Int = if (enabled) 1 else 0

    /** Only a link's root goes into our file identifiers: a voted one may be wrong, and eMule would see another file. */
    override fun aichRootFor(md4: org.dkf.jed2k.protocol.Hash): ByteArray? = if (enabled) linked[hexOf(md4.getValue())]?.clone() else null

    override fun onHelloDone(c: PeerConnection) {
        if (!enabled || !c.remote().supportsAich()) return
        val t = c.downloadTransfer() ?: return
        if (t.isFinished) return
        val md4 = t.hash.getValue()
        peers[c] = Peer(hexOf(md4), null)
        c.send(RawPacket(EMULE, OP_AICHFILEHASHREQ, md4))
    }

    override fun onDisconnect(c: PeerConnection) {
        peers.remove(c)
        // The source we asked for recovery data went away: try another one (or give up).
        pending.values.filter { it.conn === c }.forEach { retry(it) }
    }

    override fun onPacket(c: PeerConnection, protocol: Byte, opcode: Byte, payload: ByteArray) {
        if (protocol != EMULE || !enabled) return
        try {
            when (opcode) {
                OP_AICHFILEHASHREQ -> onFileHashRequest(c, payload)
                OP_AICHFILEHASHANS -> onFileHashAnswer(c, payload)
                OP_AICHREQUEST -> onRequest(c, payload)
                OP_AICHANSWER -> onAnswer(c, payload)
            }
        } catch (e: RuntimeException) {
            Journal.debug(TAG) { "Paquet AICH invalide : ${e.message}" }
        }
    }

    override fun onPieceCorrupted(t: Transfer, pieceIndex: Int, writers: Array<Endpoint?>): Boolean {
        corrupt.incrementAndGet()
        val md4 = hexOf(t.hash.getValue())
        Journal.tooOften("parties corrompues", md4.take(8), "Parties corrompues en série sur le fichier ${md4.take(8)} : disque défaillant ou source empoisonnée", 5, 3_600_000)
        if (!enabled) return false
        val master = trusted(md4) ?: run { Journal.i(TAG, "Partie $pieceIndex corrompue, pas de hachage AICH de confiance : tout est retéléchargé"); return false }
        val partSize = minOf(Ed2kHasher.PART_SIZE, t.size() - pieceIndex * Ed2kHasher.PART_SIZE)
        if (partSize <= Ed2kHasher.EMBLOCK_SIZE) return false
        val key = "$md4:$pieceIndex"
        if (pending.containsKey(key)) return true
        val conn = source(md4, master, emptySet())
        if (conn == null) {
            // No AICH source connected right now: wait a little for one rather than download
            // the whole part (up to 9.28 MB) again.
            pending[key] = Pending(t, pieceIndex, writers, master, null, now() + WAIT_SOURCE_MS, mutableSetOf(), now())
            Journal.i(TAG, "Partie $pieceIndex de ${Journal.hidden(t.file?.name)} corrompue : en attente d'une source AICH")
            return true
        }
        val p = Pending(t, pieceIndex, writers, master, conn, now() + TIMEOUT_MS, mutableSetOf(conn), now())
        pending[key] = p
        ask(p)
        Journal.i(TAG, "Partie $pieceIndex de ${Journal.hidden(t.file?.name)} corrompue : données de récupération AICH demandées")
        return true
    }

    /** Every second or so: requests that got no answer move on to another source. */
    fun tick() {
        val t = now()
        pending.values.filter { it.conn == null }.forEach { p ->
            val c = source(hexOf(p.t.hash.getValue()), p.master, p.tried) ?: return@forEach
            p.tried += c
            p.conn = c
            p.deadline = t + TIMEOUT_MS
            ask(p)
        }
        pending.values.filter { t > it.deadline }.forEach { retry(it) }
    }

    // ---- upload side ----

    private fun onFileHashRequest(c: PeerConnection, p: ByteArray) {
        if (p.size < 16) return
        val md4 = hexOf(p.copyOfRange(0, 16))
        val e = shared.get(md4)?.takeIf { mayGet(c, md4) } ?: return
        val root = e.known.aich ?: return
        if (blocksOf(md4, e) == null) return // not ready: eMule does not answer either
        c.send(RawPacket(EMULE, OP_AICHFILEHASHANS, p.copyOfRange(0, 16) + root))
    }

    private fun onRequest(c: PeerConnection, p: ByteArray) {
        if (p.size != 16 + 2 + Aich.HASH) return
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        val md4b = ByteArray(16).also { b.get(it) }
        val part = b.short.toInt() and 0xFFFF
        val master = ByteArray(Aich.HASH).also { b.get(it) }
        val md4 = hexOf(md4b)
        val e = shared.get(md4)?.takeIf { mayGet(c, md4) }
        val data = if (e != null && e.known.aich.contentEquals(master)) blocksOf(md4, e)?.let { Aich.recoveryData(e.known.size, it, part) } else null
        if (data != null) {
            answers.incrementAndGet()
            val out = ByteBuffer.allocate(16 + 2 + Aich.HASH + data.size).order(ByteOrder.LITTLE_ENDIAN)
            out.put(md4b).putShort(part.toShort()).put(master).put(data)
            c.send(RawPacket(EMULE, OP_AICHANSWER, out.array()))
            Journal.debug(TAG) { "Données AICH envoyées : partie $part de ${Journal.hidden(e?.known?.name)}" }
        } else {
            c.send(RawPacket(EMULE, OP_AICHANSWER, md4b)) // eMule's "cannot" answer
        }
    }

    /** Block hashes of a shared file; computed in the background the first time if missing. */
    private fun blocksOf(md4: String, e: SharedEntry): List<ByteArray>? {
        val size = e.known.size
        if (size <= Ed2kHasher.EMBLOCK_SIZE) return null
        shared.aichStore.load(md4, size)?.let { return it }
        if (computing.add(md4).also { if (it) rehashes.incrementAndGet() }) io.execute {
            try {
                val blocks = e.source.open().use { ch ->
                    (0 until Aich.partCount(size)).flatMap { Aich.hashPart(ch, size, it) }
                }
                if (e.known.aich?.let { Aich.root(size, blocks).contentEquals(it) } == true) shared.aichStore.save(md4, blocks)
                else Journal.w(TAG, "${Journal.hidden(e.known.name)} a changé depuis son hachage : AICH non disponible")
            } catch (x: Exception) {
                Journal.w(TAG, "Hachages AICH de ${Journal.hidden(e.known.name)} impossibles : ${x.message}")
            } finally { computing.remove(md4) }
        }
        return null
    }

    // ---- file identifiers (OP_MULTIPACKETANSWER_EXT2, OP_HASHSETANSWER2) ----

    /** Block hash computations started in the background (statistics, tests). */
    val rehashes = AtomicLong()

    /** Times AICH part hashes were computed from the block hashes (statistics, tests). */
    val partHashComputations = AtomicLong()

    /** "md4 hex:root hex" -> AICH part hashes (empty for one part) of shared files whose block hashes are verified; LRU. */
    private val verified = object : LinkedHashMap<String, List<ByteArray>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ByteArray>>?) = size > VERIFIED_CACHE
    }

    /**
     * The part hashes of [e] once its block hashes are verified (what [onFileHashRequest] waits
     * for), null while they are not or when AICH is off. Loaded and computed once, then cached.
     */
    private fun verifiedParts(md4: String, e: SharedEntry): List<ByteArray>? {
        val root = e.known.aich?.takeIf { enabled } ?: return null
        val key = md4 + ":" + hexOf(root)
        return synchronized(verified) { verified[key] } ?: computeParts(md4, e)?.also { synchronized(verified) { verified[key] = it } }
    }

    private fun computeParts(md4: String, e: SharedEntry): List<ByteArray>? {
        val blocks = blocksOf(md4, e) ?: return null
        val size = e.known.size
        if (size <= Ed2kHasher.PART_SIZE) return emptyList()
        partHashComputations.incrementAndGet()
        return Aich.partHashes(size, blocks).takeIf { it.size == Aich.partCount(size) }
    }

    /** The AICH root our file identifier of [e] may carry: only one we answer OP_AICHFILEHASHREQ with. */
    fun verifiedRoot(md4: String, e: SharedEntry): ByteArray? = e.known.aich?.takeIf { verifiedParts(md4, e) != null }

    /** The AICH part hashes of OP_HASHSETANSWER2 for [e], null while not ready, for one part, or when AICH is off. */
    fun partHashesOf(md4: String, e: SharedEntry): List<ByteArray>? = verifiedParts(md4, e)?.takeIf { it.isNotEmpty() }

    // ---- download side ----

    private fun onFileHashAnswer(c: PeerConnection, p: ByteArray) {
        if (p.size < 16 + Aich.HASH) return
        val md4 = hexOf(p.copyOfRange(0, 16))
        val root = p.copyOfRange(16, 16 + Aich.HASH)
        val peer = peers[c]
        if (peer == null || peer.md4 != md4) return
        peer.root = root
        val ip = c.socketAddress()?.address?.hostAddress ?: return
        val v = votes.getOrPut(md4) { HashMap() }
        synchronized(v) {
            v.values.forEach { it.remove(ip) } // one vote per address
            v.getOrPut(hexOf(root)) { HashSet() } += ip
        }
    }

    private fun source(md4: String, master: ByteArray, tried: Set<PeerConnection>): PeerConnection? =
        peers.entries.filter { (c, p) -> p.md4 == md4 && c !in tried && !c.isClosed }
            .sortedByDescending { (_, p) -> p.root?.contentEquals(master) == true }
            .firstOrNull { (_, p) -> p.root == null || p.root!!.contentEquals(master) }?.key

    private fun ask(p: Pending) {
        requests.incrementAndGet()
        val b = ByteBuffer.allocate(16 + 2 + Aich.HASH).order(ByteOrder.LITTLE_ENDIAN)
        b.put(p.t.hash.getValue()).putShort(p.part.toShort()).put(p.master)
        p.conn?.send(RawPacket(EMULE, OP_AICHREQUEST, b.array()))
    }

    private fun retry(p: Pending) {
        val md4 = hexOf(p.t.hash.getValue())
        val next = source(md4, p.master, p.tried)
        if (next == null && now() - p.started < WAIT_SOURCE_MS) {
            // Nobody else can answer yet: wait for an AICH source to connect (see tick).
            p.conn = null
            p.deadline = p.started + WAIT_SOURCE_MS
            return
        }
        if (next == null) {
            pending.remove("$md4:${p.part}")
            Journal.i(TAG, "Pas de données AICH pour la partie ${p.part} : elle est retéléchargée en entier")
            sessionRef()?.post { p.t.restorePieceFully(p.part) }
            return
        }
        p.tried += next
        pending["$md4:${p.part}"] = Pending(p.t, p.part, p.writers, p.master, next, now() + TIMEOUT_MS, p.tried, p.started)
        ask(pending["$md4:${p.part}"]!!)
    }

    private fun onAnswer(c: PeerConnection, payload: ByteArray) {
        if (payload.size < 16) return
        val md4 = hexOf(payload.copyOfRange(0, 16))
        if (payload.size < 16 + 2 + Aich.HASH) { pending.values.firstOrNull { it.conn === c && hexOf(it.t.hash.getValue()) == md4 }?.let { retry(it) }; return }
        val b = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        b.position(16)
        val part = b.short.toInt() and 0xFFFF
        val master = ByteArray(Aich.HASH).also { b.get(it) }
        val key = "$md4:$part"
        val p = pending[key]?.takeIf { it.conn === c } ?: return
        c.releaseAichHold()
        if (!master.contentEquals(p.master)) { retry(p); return }
        val leaves = Aich.verifyRecovery(p.t.size(), p.master, part, b.slice())
        if (leaves == null) {
            Journal.w(TAG, "Données AICH invalides de ${c.socketAddress()} pour la partie $part")
            retry(p); return
        }
        pending.remove(key)
        val file = p.t.file
        io.execute { repair(p, leaves, file) }
    }

    /** Compares the part on disk with the trusted block hashes; good jed2k blocks are kept. */
    private fun repair(p: Pending, leaves: List<ByteArray>, file: File?) {
        val size = p.t.size()
        val ours = runCatching { RandomAccessFile(file, "r").use { Aich.hashPart(it.channel, size, p.part) } }.getOrNull()
        val s = sessionRef()
        if (ours == null || ours.size != leaves.size || s == null) { s?.post { p.t.restorePieceFully(p.part) }; return }
        val badAich = leaves.indices.filter { !leaves[it].contentEquals(ours[it]) }
        val partStart = p.part * Ed2kHasher.PART_SIZE
        val partSize = minOf(Ed2kHasher.PART_SIZE, size - partStart)
        val jBlock = org.dkf.jed2k.Constants.BLOCK_SIZE
        val jCount = ((partSize + jBlock - 1) / jBlock).toInt()
        val good = BooleanArray(jCount) { j ->
            val from = j * jBlock
            val to = minOf(partSize, from + jBlock) - 1
            val a0 = (from / Ed2kHasher.EMBLOCK_SIZE).toInt()
            val a1 = (to / Ed2kHasher.EMBLOCK_SIZE).toInt()
            (a0..a1).none { it in badAich }
        }
        val goodBytes = (0 until jCount).filter { good[it] }.sumOf { minOf(jBlock, partSize - it * jBlock) }
        // eMule's corruption black box: bytes each sender gave inside bad and good AICH blocks.
        // A jed2k block can overlap a bad AICH block by a few KiB without being the culprit,
        // so only a sender whose data is mostly corrupt (over 32 %) gets banned.
        val culprits = HashSet<String>()
        for (j in 0 until jCount) {
            val w = p.writers.getOrNull(j)?.toString()?.substringBefore(':') ?: continue
            val from = j * jBlock
            val to = minOf(partSize, from + jBlock)
            var bad = 0L; var ok = 0L
            var a = (from / Ed2kHasher.EMBLOCK_SIZE).toInt()
            while (a * Ed2kHasher.EMBLOCK_SIZE < to) {
                val overlap = minOf(to, (a + 1) * Ed2kHasher.EMBLOCK_SIZE) - maxOf(from, a * Ed2kHasher.EMBLOCK_SIZE)
                if (a in badAich) bad += overlap else ok += overlap
                a++
            }
            val c = blackBox.getOrPut(w) { LongArray(2) }
            synchronized(c) { c[0] += bad; c[1] += ok }
        }
        blackBox.forEach { (ip, c) ->
            synchronized(c) { if (c[0] >= Ed2kHasher.EMBLOCK_SIZE && c[0] * 100 > (c[0] + c[1]) * BAN_PERCENT) culprits += ip }
        }
        s.post {
            if (badAich.isEmpty()) {
                // The MD4 failed but every block matches: the AICH root is wrong for this file.
                Journal.w(TAG, "Partie ${p.part} : AICH ne trouve aucun bloc corrompu, retéléchargement complet")
                p.t.restorePieceFully(p.part)
                return@post
            }
            p.t.repairPiece(p.part, good)
            repaired.incrementAndGet()
            saved.addAndGet(goodBytes)
            Journal.i(TAG, "AICH : ${badAich.size} bloc(s) corrompu(s) sur ${leaves.size} dans la partie ${p.part}, ${fr.lillite.partage.core.Format.size(goodBytes)} gardés")
            if (corruptBanHours > 0) culprits.forEach { ip ->
                if (bans.find(null, ip) != null) return@forEach
                bans.ban(null, ip, ip, "données corrompues (AICH)", corruptBanHours * 3_600_000L)
                banned.incrementAndGet()
                Journal.i(TAG, "$ip banni : données corrompues")
            }
            if (culprits.isNotEmpty()) sessionRef()?.disconnectBlocked()
        }
    }

    fun close() { io.shutdownNow() }

    private companion object {
        const val TAG = "eMule sécurité"
        const val EMULE = 0xC5.toByte()
        const val OP_AICHREQUEST = 0x9B.toByte()
        const val OP_AICHANSWER = 0x9C.toByte()
        const val OP_AICHFILEHASHANS = 0x9D.toByte()
        const val OP_AICHFILEHASHREQ = 0x9E.toByte()
        const val MIN_IPS = 10
        const val MIN_PERCENT = 92
        const val TIMEOUT_MS = 60_000L
        /** How long a corrupt part waits for an AICH source before being downloaded again in full. */
        const val WAIT_SOURCE_MS = 90_000L
        const val BAN_PERCENT = 32
        /** Shared files whose AICH part hashes are kept in memory. */
        const val VERIFIED_CACHE = 32
        fun hexOf(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}

/** Several client extensions in one (jed2k takes a single one). */
@Suppress("TooManyFunctions") // forwards every callback of ClientExtension
class ClientExtensions(private val all: List<ClientExtension>) : ClientExtension {
    override fun secureIdentLevel(): Int = all.maxOf { it.secureIdentLevel() }
    override fun aichVersion(): Int = all.maxOf { it.aichVersion() }
    override fun aichRootFor(md4: org.dkf.jed2k.protocol.Hash): ByteArray? = all.firstNotNullOfOrNull { it.aichRootFor(md4) }
    override fun onHelloDone(c: PeerConnection) = all.forEach { it.onHelloDone(c) }
    override fun onPacket(c: PeerConnection, protocol: Byte, opcode: Byte, payload: ByteArray) = all.forEach { it.onPacket(c, protocol, opcode, payload) }
    override fun onDisconnect(c: PeerConnection) = all.forEach { it.onDisconnect(c) }
    override fun onPieceCorrupted(t: Transfer, pieceIndex: Int, writers: Array<Endpoint?>): Boolean = all.any { it.onPieceCorrupted(t, pieceIndex, writers) }
    override fun extraHelloTags(): List<org.dkf.jed2k.protocol.tag.Tag> = all.flatMap { it.extraHelloTags() }
    override fun extraHelloTags(c: PeerConnection): List<org.dkf.jed2k.protocol.tag.Tag> = all.flatMap { it.extraHelloTags(c) }
    override fun onKadSource(
        t: Transfer, userHash: org.dkf.jed2k.protocol.Hash, ip: Int, tcpPort: Int, udpPort: Int, sourceType: Int,
        buddy: Endpoint?, buddyId: org.dkf.jed2k.protocol.kad.KadId?, extra: Map<String, org.dkf.jed2k.protocol.tag.Tag>,
    ): Boolean = all.any { it.onKadSource(t, userHash, ip, tcpPort, udpPort, sourceType, buddy, buddyId, extra) }
    override fun onFirewalledKadSource(
        t: Transfer, userHash: org.dkf.jed2k.protocol.Hash, ip: Int, tcpPort: Int, udpPort: Int,
        buddy: Endpoint?, buddyId: org.dkf.jed2k.protocol.kad.KadId?, cryptOptions: Int,
    ): Boolean = all.any { it.onFirewalledKadSource(t, userHash, ip, tcpPort, udpPort, buddy, buddyId, cryptOptions) }

    override fun onDirectKadSource(t: Transfer, userHash: org.dkf.jed2k.protocol.Hash, ip: Int, udpPort: Int, cryptOptions: Int): Boolean =
        all.any { it.onDirectKadSource(t, userHash, ip, udpPort, cryptOptions) }
}
