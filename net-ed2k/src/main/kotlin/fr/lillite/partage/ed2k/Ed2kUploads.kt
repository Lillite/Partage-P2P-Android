package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.dkf.jed2k.PeerConnection
import org.dkf.jed2k.Session
import org.dkf.jed2k.UploadHandler
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.RawPacket
import org.dkf.jed2k.protocol.client.FileIdentifier
import org.dkf.jed2k.protocol.client.FileRequest
import org.dkf.jed2k.protocol.client.HashSetAnswer2
import org.dkf.jed2k.protocol.client.HashSetRequest2
import org.dkf.jed2k.protocol.client.MultiPacketAnswerExt2
import org.dkf.jed2k.protocol.client.MultiPacketExt2
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.Deflater

/** Upload settings (Réglages › eMule › Partage et envoi). */
data class UploadConfig(
    /** False: we answer requests and keep the queue, but send no data (e.g. on mobile data). */
    val enabled: Boolean = true,
    /** Bytes per second, 0 = no limit. */
    val maxRate: Long = 0,
    /** Upload slots, 0 = automatic from the rate. */
    val slots: Int = 0,
    /** Rate each slot should get before another one opens (eMule-like, automatic slots). */
    val slotRate: Long = 10 * 1024,
    val maxQueue: Int = 5_000,
    val compression: Boolean = true,
    /** zlib level 1 (fast, less battery) to 9 (smallest); eMule uses 9, we default to 6. */
    val compressionLevel: Int = 6,
    /** Official credit system; off only in expert mode. */
    val credits: Boolean = true,
    /** Share the verified parts of files still downloading. */
    val shareIncomplete: Boolean = true,
    // ---- mods (ED-48 to ED-51) ----
    /** PowerShare: these files (MD4 hex) are served before the queue. */
    val powerShare: Set<String> = emptySet(),
    /** Slots PowerShare may take at once (0 = no limit), so the queue still moves. */
    val powerShareSlots: Int = 1,
    /** Share Only The Need: show each client only the parts the fewest other downloaders have. */
    val sotn: Boolean = false,
    /** Hide Overshares: hide parts already sent this many times in full (0 = off). */
    val hideOvershares: Int = 0,
    /** Clients asking for files smaller than one part go up the queue. */
    val pushSmallFiles: Boolean = false,
    /** Clients asking for files few others want go up the queue. */
    val pushRareFiles: Boolean = false,
    // ---- lot 3 (ScarAngel, StulleMule, eMule BB) ----
    /** Release Bonus: files (MD4 hex) we just released; their downloaders count double waiting time. */
    val releaseFiles: Set<String> = emptySet(),
    /** PowerShare stops for a file once this many full copies went out (0: never). */
    val powerShareMaxCopies: Int = 0,
    /** Spread Credits Slot: every [spreadEveryMinutes], a slot for someone we never traded with. */
    val spreadCredits: Boolean = true,
    val spreadEveryMinutes: Int = 20,
    /** PayBackFirst: clients who gave us more than we gave them are served first. */
    val payBackFirst: Boolean = false,
    /** Fair Play: at most half of the slots on one file, so other files move too. */
    val fairPlay: Boolean = true,
    /** eMule BB: a slot below [slowSlotRate] for a minute while others wait goes back to the queue (keeps its place). */
    val recycleSlowSlots: Boolean = true,
    val slowSlotRate: Long = 1024,
)

/** One upload in progress, for the Envois screen. */
data class UploadInfo(
    val client: String,
    val software: String,
    val file: String,
    val rate: Long,
    val sent: Long,
    val since: Long,
    val credit: Double,
    val country: String? = null,
    /** Seconds left in this session (one part at most), null when it does not move. */
    val remainingSec: Long? = null,
    /** Why the slot was given, when it was not the plain queue order. */
    val reason: String? = null,
    /** ED-99: who it is (user hash in hex when known): several clients share a nickname, never this. */
    val user: String = "",
)

/** One client waiting in our queue. */
data class WaitingInfo(
    val client: String, val software: String, val file: String, val waitingSec: Long, val score: Long, val rank: Int, val lowId: Boolean,
    val country: String? = null, val connected: Boolean = false,
    /** What changes the score, e.g. why it is zero (identity not verified, release bonus…). */
    val note: String? = null,
    /** ED-99: see [UploadInfo.user]. */
    val user: String = "",
)

/** [note], after the reason of a zero [score]: only the wait makes one, the other factors never do. */
internal fun withScore(score: Long, note: String?): String? =
    listOfNotNull(Texts.get("ed2k.ed2kUploads.scoreNul").takeIf { score == 0L }, note).joinToString(" · ").ifEmpty { null }

data class UploadState(
    val uploads: List<UploadInfo> = emptyList(),
    val queue: List<WaitingInfo> = emptyList(),
    val slots: Int = 0,
    val rate: Long = 0,
    val sessionSent: Long = 0,
)

/**
 * The upload side of eMule: file answers, the waiting queue with eMule's score
 * (waiting time × credits × file priority), upload slots with session rotation, data
 * sent within the rate limit (zlib-compressed when it helps). Runs on the session thread.
 */
class Ed2kUploads(
    private val shared: SharedFiles,
    private val credits: Credits,
    @Volatile var config: UploadConfig = UploadConfig(),
    private val now: () -> Long = System::currentTimeMillis,
) : UploadHandler {
    /** The file being served, complete or still downloading. */
    private class Served(
        val hash: Hash,
        val hex: String,
        val name: String,
        val size: Long,
        val parts: List<ByteArray>,
        /** Null for complete files; otherwise the verified parts. */
        val have: BooleanArray?,
        val entry: SharedEntry?,
        val open: () -> FileChannel,
        /** Partial files: parts holding some data (ICS). */
        val started: BooleanArray? = null,
    )

    /** Waiting clients that support protocol obfuscation. */
    private val crypt = HashSet<String>()

    private class Waiting(
        val user: String,
        var file: String,
        var since: Long,
        var lastSeen: Long,
        var point: Endpoint,
        var conn: PeerConnection?,
        var name: String,
        var software: String,
        /** No new slot try before this time (unreachable client). */
        var retryAt: Long = 0,
        /** Socket address and client UDP port/version: OP_REASKFILEPING comes from there. */
        var ip: Int = 0,
        var udpPort: Int = 0,
        var udpVersion: Int = 0,
        /** Server the client is logged on: the callback for a low ID goes through it. */
        var server: Endpoint? = null,
        /**
         * No callback before this time: our connection to this low ID just closed, and the
         * client may not have torn its end down yet (see [CALLBACK_SETTLE_MS]).
         */
        var settleUntil: Long = 0,
    )

    private fun udpOf(w: Waiting, c: PeerConnection) {
        c.socketAddress()?.let { w.ip = Endpoint.fromInet(it).ip }
        w.udpPort = c.remoteUdpPort()
        w.udpVersion = c.remoteUdpVersion()
        c.remoteServerPoint().takeIf { it.ip != 0 }?.let { p ->
            w.server = Endpoint().assign(p)
            // AE-9: the server this client is logged on to may join the list
            serverSeen?.let { f -> runCatching { f(p.toInetSocketAddress()) } }
        }
    }

    /** AE-9: told of the server each client that asks us for a file is logged on to. */
    @Volatile var serverSeen: ((java.net.InetSocketAddress) -> Unit)? = null

    private class Slot(
        val user: String,
        var conn: PeerConnection?,
        var file: Served,
        val waitingSince: Long,
        val name: String,
        val software: String,
        val point: Endpoint,
        val granted: Long,
        var lastData: Long,
        var channel: FileChannel? = null,
        var sent: Long = 0,
        var acceptSent: Boolean = false,
        var rateWindow: Long = 0,
        var rate: Long = 0,
        /** Low ID without a server: a direct try first, then the links between Partage apps. */
        var reachNext: (() -> Boolean)? = null,
        var reachAt: Long = 0,
        /** Socket address and UDP details of the client, kept for its return to the queue. */
        var ip: Int = 0,
        var udpPort: Int = 0,
        var udpVersion: Int = 0,
        var server: Endpoint? = null,
        var reason: String? = null,
        /** Since when the slot runs below the slow rate (0: it does not). */
        var slowSince: Long = 0,
        /** Reached through a server callback: when it was last asked, and how many times. */
        var callbackAt: Long = 0,
        var callbacks: Int = 0,
    ) {
        /** Bytes of each part of [file] fully sent in this slot (requests done), see [stillWants]. */
        var partBytes: LongArray? = null
        val ranges = ArrayDeque<LongArray>() // [begin, end, sentUpTo]
        /** Ranges already sent: eMule asks again for its pending blocks with every request. */
        val sentRanges = ArrayDeque<LongArray>()
    }

    /**
     * The client in a slot moved to another of our files (eMule does this when it downloads
     * several files from us): the slot follows it, as eMule's SetUploadFileID does.
     */
    private fun switchFile(slot: Slot, f: Served) {
        if (slot.file.hash == f.hash) return
        Journal.debug(TAG) { "Slot de ${Journal.hidden(slot.name)} : ${Journal.hidden(slot.file.name)} → ${Journal.hidden(f.name)}" }
        runCatching { slot.channel?.close() }
        slot.channel = null
        slot.file = f
        slot.ranges.clear()
        slot.sentRanges.clear()
        slot.partBytes = null
        f.entry?.let { it.accepts.incrementAndGet(); it.sessionAccepts.incrementAndGet() }
    }

    private fun done(slot: Slot) {
        val r = slot.ranges.removeFirst()
        val f = slot.file
        if (r[1] > r[0]) {
            val sp = spread.getOrPut(f.hex) { IntArray(((f.size + Ed2kHasher.EMBLOCK_SIZE - 1) / Ed2kHasher.EMBLOCK_SIZE).toInt().coerceAtLeast(1)) }
            // a block counts once its last byte went out
            val from = ((r[0] + Ed2kHasher.EMBLOCK_SIZE - 1) / Ed2kHasher.EMBLOCK_SIZE).toInt()
            val lastBlock = ((r[1] - 1) / Ed2kHasher.EMBLOCK_SIZE).toInt()
            for (b in from..minOf(lastBlock, sp.size - 1)) {
                val blockEnd = minOf(f.size, (b + 1L) * Ed2kHasher.EMBLOCK_SIZE)
                if (r[1] >= blockEnd) sp[b]++
            }
        }
        slot.sentRanges.addLast(longArrayOf(r[0], r[1]))
        while (slot.sentRanges.size > DONE_MEMORY) slot.sentRanges.removeFirst()
        if (r[1] > r[0]) addPartBytes(slot.partBytes ?: LongArray(pieces(f.size)).also { slot.partBytes = it }, r[0], r[1])
    }

    /** Per connection: the file it asked about last (old clients' StartUpload carries no hash). */
    private class Tag(var lastFile: String? = null, var countedDown: Long = 0)

    private val queue = LinkedHashMap<String, Waiting>()
    /** Callbacks left unanswered in a row, per client (reset once it connects). */
    private val missed = HashMap<String, Int>()
    private val slots = LinkedHashMap<String, Slot>()
    private var lastTick = 0L
    private var lastSlotChange = 0L
    private var autoSlots = 3
    private var sessionSent = 0L
    private var rate = 0L
    private var rateWindowBytes = 0L
    private var rateWindowStart = 0L
    private val deflater = Deflater(6)
    private var deflaterLevel = 6

    /** Times each 180 KiB block of a file was sent in full (spread bars, ED-49); per MD4 hex. */
    private val spread = java.util.concurrent.ConcurrentHashMap<String, IntArray>()
    /** Parts the recent downloaders of a file have (extended requests), for SOTN; per MD4 hex, then user. */
    private val needs = HashMap<String, LinkedHashMap<String, BooleanArray>>()

    /** Country of an IPv4 address (the engine's GeoIP base). */
    @Volatile var country: (String) -> String? = { null }
    private fun countryOf(p: Endpoint): String? = runCatching { country(org.dkf.jed2k.Utils.int2Address(p.ip).hostAddress) }.getOrNull()

    private val _state = MutableStateFlow(UploadState())
    val state: StateFlow<UploadState> = _state.asStateFlow()

    // ---- what we serve ----

    private fun served(s: Session, hash: Hash): Served? {
        // Not toString(): packet subclasses of Hash (FileRequest…) prefix their name.
        val hex = hexOf(hash)
        shared.get(hex)?.let { e ->
            val k = e.known
            return Served(hash, hex, k.name, k.size, k.parts, null, e, open = { e.source.open() })
        }
        if (!config.shareIncomplete) return null
        val p = s.partialShare(hash) ?: return null
        if (p.have.none { it }) return null
        val file = p.file ?: return null
        return Served(hash, hex, file.name, p.size, p.parts.map { it.getValue() }, p.have, null, { RandomAccessFile(file, "r").channel }, p.started)
    }

    private fun tag(c: PeerConnection): Tag = (c.uploadTag as? Tag) ?: Tag().also { c.uploadTag = it }

    private fun user(c: PeerConnection): String = hexOf(c.remote().userHash)

    override fun onHandshake(c: PeerConnection) {
        val u = user(c)
        credits.seen(u)
        queue[u]?.let { it.lastSeen = now(); it.conn = c; it.point = Endpoint().assign(c.remotePoint()); udpOf(it, c) }
        val slot = slots[u] ?: return
        if (slot.conn == null || slot.conn!!.isClosed) {
            // We called this client back because its slot came up.
            slot.conn = c
            tag(c).lastFile = slot.file.hex
            c.send(packet(EDONKEY, OP_ACCEPTUPLOADREQ, ByteArray(0)))
            slot.acceptSent = true
            slot.lastData = now()
            missed.remove(u)
        }
    }

    private fun noFile(c: PeerConnection, hash: Hash) = c.send(packet(EDONKEY, OP_FILEREQANSNOFIL, hash.getValue()))

    override fun onFileRequest(c: PeerConnection, hash: Hash): Boolean {
        val s = sessionOf(c) ?: return false
        val f = served(s, hash) ?: return false
        return gate.check(c, f.hex, { if (!onFileRequest(c, hash)) noFile(c, hash) }) {
            val name = nameBody(c, f, hash as? FileRequest)
            c.send(packet(EDONKEY, OP_REQFILENAMEANSWER, hashBytes(f) + name))
            afterName(c, f)
            true
        }
    }

    /**
     * What OP_REQFILENAMEANSWER says after the hash, alone or in a multipacket: the name
     * (uint16 length, UTF-8). Counts the request and keeps the client's parts for SOTN.
     */
    private fun nameBody(c: PeerConnection, f: Served, r: FileRequest?): ByteArray {
        tag(c).lastFile = f.hex
        f.entry?.let { e -> e.requests.incrementAndGet(); e.sessionRequests.incrementAndGet(); e.lastRequest = now() / 1000 }
        r?.let {
            val parts = (it.parts ?: if (it.hasNothing) BooleanArray(0) else null)?.copyOf(pieces(f.size))
            if (parts != null) {
                val m = needs.getOrPut(f.hex) { LinkedHashMap() }
                m.remove(user(c)); m[user(c)] = parts
                while (m.size > MAX_NEEDS) m.remove(m.keys.first())
            }
        }
        val name = f.name.toByteArray(Charsets.UTF_8).let { if (it.size > 0xFFFF) it.copyOf(0xFFFF) else it }
        return buf(2 + name.size) { putShort(name.size.toShort()).put(name) }
    }

    /** Our rating and comment, to clients that read them: eMule sends them right after the name (a part file too: the note given while downloading it). */
    private fun afterName(c: PeerConnection, f: Served) {
        shared.noteFor(f.hex)?.let { (rating, comment) ->
            if (c.remote().acceptsComments()) c.send(packet(EMULE, Community.OP_FILEDESC, Community.fileDesc(rating, comment)))
        }
    }

    override fun onFileStatusRequest(c: PeerConnection, hash: Hash): Boolean {
        val s = sessionOf(c) ?: return false
        val f = served(s, hash) ?: return false
        return gate.check(c, f.hex, { if (!onFileStatusRequest(c, hash)) noFile(c, hash) }) {
            c.send(packet(EDONKEY, OP_FILESTATUS, hashBytes(f) + statusBody(c, f)))
            afterStatus(c, f)
            true
        }
    }

    /** What OP_FILESTATUS says after the hash: eMule's part count (0 = complete) and the bits of the parts we show. */
    private fun statusBody(c: PeerConnection, f: Served): ByteArray {
        tag(c).lastFile = f.hex
        val have = visibleParts(f, user(c))
        return partStatus(f.size, have)
    }

    /** Intelligent Chunk Selection (eMule mods): the parts we have started, right after the status, as eMuleAI does; only for a file still downloading. */
    private fun afterStatus(c: PeerConnection, f: Served) {
        val started = f.started
        if (f.have != null && started != null && c.remote().ics()) c.send(packet(EMULE, OP_FILEINCSTATUS, incStatus(hashBytes(f), partCount(f.size), started)))
    }

    // ---- eMule 0.50 file identifiers ----

    /**
     * Our identifier of [f]: MD4, size and, for a complete file, the AICH root we computed. A
     * part file gets none: a root we have not checked ourselves would make eMule see another file.
     */
    private fun identOf(f: Served): FileIdentifier =
        FileIdentifier(f.hash, f.size, if (f.have == null) f.entry?.let { aichRoot(f.hex, it) } else null)

    /**
     * The file [id] names, as eMule's OP_MULTIPACKET_EXT2 finds it: shared, a part file only when
     * larger than one part, the same identifier (relaxed), no large file for a client that
     * cannot take one. Null: "no such file".
     */
    private fun servedFor(c: PeerConnection, id: FileIdentifier): Served? {
        val s = sessionOf(c) ?: return null
        return served(s, id.md4)?.takeIf { f ->
            val ours = identOf(f)
            (f.have == null || f.size > Ed2kHasher.PART_SIZE) &&
                id.matchesRelaxed(ours.md4, ours.size, ours.aich) &&
                (f.size <= OLD_MAX_FILE_SIZE || c.remote().supportsLargeFiles())
        }
    }

    override fun onMultiPacketExt2(c: PeerConnection, m: MultiPacketExt2): Boolean {
        val f = servedFor(c, m.id) ?: return false
        return gate.check(c, f.hex, { if (!onMultiPacketExt2(c, m)) noFile(c, m.id.md4) }) { answerMultiPacket(c, m, f) }
    }

    private fun answerMultiPacket(c: PeerConnection, m: MultiPacketExt2, f: Served): Boolean {
        val r = m.nameRequest
        // eMule's ProcessExtendedInfo: a part count other than ours is another file
        if (r?.parts != null && r.parts.size != partCount(f.size)) return false
        // the bookkeeping of OP_REQUESTFILENAME; MultiPacketAnswerExt2 writes the name itself
        if (r != null) nameBody(c, f, r)
        val status = if (m.wantStatus) statusBody(c, f) else null
        tag(c).lastFile = f.hex
        c.sendPacket(MultiPacketAnswerExt2(identOf(f), if (r != null) f.name else null, status))
        if (r != null) afterName(c, f)
        if (status != null) afterStatus(c, f)
        return true
    }

    override fun onHashSetRequest2(c: PeerConnection, r: HashSetRequest2): Boolean {
        val s = sessionOf(c) ?: return false
        val f = served(s, r.id.md4)?.takeIf { r.options and (HashSetRequest2.MD4 or HashSetRequest2.AICH) != 0 } ?: return false
        val ours = identOf(f)
        if (!r.id.matchesRelaxed(ours.md4, ours.size, ours.aich)) return false
        return gate.check(c, f.hex, { onHashSetRequest2(c, r) }) {
            val md4 = if (r.options and HashSetRequest2.MD4 != 0) md4Set(f)?.map { Hash.fromBytes(it) } else null
            val aich = if (r.options and HashSetRequest2.AICH != 0) aichSet(f) else null
            c.sendPacket(HashSetAnswer2(ours, f.hash, md4, ours.aich, aich))
            true
        }
    }

    /** eMule's MD4 part hashes: size / PART + 1 of them (the last MD4("") for an exact multiple), none below one part. */
    private fun md4Set(f: Served): List<ByteArray>? {
        if (f.size < Ed2kHasher.PART_SIZE) return null
        return f.parts.takeIf { it.size == partCount(f.size) }
    }

    /** AICH hash of each part's subtree, for a complete file whose block hashes are verified (the AICH extension's, cached there). */
    private fun aichSet(f: Served): List<ByteArray>? {
        val e = f.entry ?: return null
        if (f.have != null || f.size <= Ed2kHasher.PART_SIZE) return null
        return aichParts(f.hex, e)?.takeIf { it.size == Aich.partCount(f.size) }
    }

    /**
     * The AICH extension's root of a complete shared file, given only once its block hashes are
     * verified (as for OP_AICHFILEHASHREQ) and never with AICH off; null by default (no extension).
     */
    @Volatile var aichRoot: (String, SharedEntry) -> ByteArray? = { _, _ -> null }

    /** The AICH extension's part hashes of such a file, same conditions; null by default. */
    @Volatile var aichParts: (String, SharedEntry) -> List<ByteArray>? = { _, _ -> null }

    /**
     * The parts we show [user] (null = the whole file): what we have, minus with Hide Overshares
     * the parts already sent often enough, and with SOTN the parts other downloaders already have
     * the most. Never hides everything the client still needs: then it would just leave.
     */
    private fun visibleParts(f: Served, user: String): BooleanArray? {
        val c = config
        if (!c.sotn && c.hideOvershares <= 0) return f.have
        val n = f.have?.size ?: pieces(f.size)
        if (n <= 1) return f.have
        val base = f.have ?: BooleanArray(n) { true }
        val show = base.copyOf()
        if (c.hideOvershares > 0) {
            val sp = spread[f.hex]
            if (sp != null) for (i in 0 until n) if (show[i] && partSent(sp, i, f.size) >= c.hideOvershares) show[i] = false
        }
        if (c.sotn) {
            val others = needs[f.hex]?.filterKeys { it != user }?.values?.filter { it.size == n }.orEmpty()
            if (others.size >= SOTN_MIN_CLIENTS) {
                val avail = IntArray(n) { i -> others.count { it[i] } }
                val shown = (0 until n).filter { show[it] }
                val min = shown.minOfOrNull { avail[it] } ?: 0
                val tolerance = maxOf(1, others.size / 10)
                for (i in shown) if (avail[i] > min + tolerance) show[i] = false
            }
        }
        val theirs = needs[f.hex]?.get(user)?.takeIf { it.size == n }
        val useful = (0 until n).any { show[it] && (theirs == null || !theirs[it]) }
        return if (useful) show else f.have
    }

    /** Full sends of part [i]: the least-sent of its blocks. */
    private fun partSent(sp: IntArray, i: Int, size: Long): Int {
        val first = (i.toLong() * Ed2kHasher.PART_SIZE / Ed2kHasher.EMBLOCK_SIZE).toInt()
        val last = (minOf(size, (i + 1L) * Ed2kHasher.PART_SIZE) - 1).coerceAtLeast(0) / Ed2kHasher.EMBLOCK_SIZE
        if (first >= sp.size || i.toLong() * Ed2kHasher.PART_SIZE >= size) return 0 // eMule's empty last part
        return (first..minOf(last.toInt(), sp.size - 1)).minOf { sp[it] }
    }

    /** Spread bar of a file: times each 180 KiB block was sent in full (ED-49). */
    fun spreadOf(md4Hex: String): IntArray? = spread[md4Hex.lowercase()]?.clone()

    override fun onHashSetRequest(c: PeerConnection, hash: Hash): Boolean {
        val s = sessionOf(c) ?: return false
        // f.parts already has eMule's count, the empty last part included (Session.partialShare)
        val f = served(s, hash)?.takeIf { it.parts.isNotEmpty() } ?: return false
        return gate.check(c, f.hex, { if (!onHashSetRequest(c, hash)) c.closeUpload() }) {
            c.send(packet(EDONKEY, OP_HASHSETANSWER, buf(18 + 16 * f.parts.size) { put(hashBytes(f)).putShort(f.parts.size.toShort()); f.parts.forEach { put(it) } }))
            true
        }
    }

    /** True for a friend with a friend slot: served at once, outside the queue and the slot count. */
    @Volatile var friendSlot: (String) -> Boolean = { false }
    /** Files shared with some people only (CF-25, attachments). */
    @Volatile var gate = UploadGate()
    /** Called every second on the session thread, before anything else. */
    @Volatile var tick: () -> Unit = {}
    /** Opens a Partage P2P link (IPv6, NAT traversal) to a low ID client nobody can call back. */
    @Volatile var reachLowId: (user: String, obfuscate: ByteArray?) -> Boolean = { _, _ -> false }

    /** True when the client asking for a slot is a leecher (it is then banned and dropped). */
    @Volatile var leechCheck: (PeerConnection) -> Boolean = { false }

    /** True for a user hash we no longer upload to (banned): it never waits in the queue. */
    @Volatile var uploadBanned: (String) -> Boolean = { false }
    /** Told when a client gets a slot (its user hash, hex): its earlier asks were answered. */
    @Volatile var onGranted: (String) -> Unit = {}

    override fun onStartUpload(c: PeerConnection, hash: Hash?) {
        val s = sessionOf(c) ?: return
        if (slots[user(c)] == null && leechCheck(c)) { queue.remove(user(c)); return }
        val hex = hash?.let { hexOf(it) } ?: tag(c).lastFile ?: return
        val wanted = Hash.fromString(hex.uppercase())
        val access = gate.access(c, hex)
        if (access == null) { gate.later(c) { onStartUpload(c, wanted) }; return }
        val f = served(s, wanted)?.takeIf { access } ?: run { noFile(c, wanted); return }
        tag(c).lastFile = f.hex
        val u = user(c)
        val t = now()
        slots[u]?.let { slot ->
            // Already uploading to this client (it reconnected, asks again, or wants another file).
            switchFile(slot, f)
            slot.conn = c
            c.send(packet(EDONKEY, OP_ACCEPTUPLOADREQ, ByteArray(0)))
            slot.acceptSent = true
            slot.lastData = t
            return
        }
        val w = queue[u]
        if (w == null) {
            if (queue.size >= config.maxQueue) return // eMule: no answer when the queue is full
            // ED-96: nor for one client too many behind the same address (eMule's rule)
            val ip = c.socketAddress()?.let { Endpoint.fromInet(it).ip } ?: 0
            if (!friendSlot(u) && othersAt(ip, u) >= AddressShare.MAX_CLIENTS) {
                Journal.debug(TAG) { "File refusée à ${Journal.hidden(c.remoteName())} : ${AddressShare.MAX_CLIENTS} clients attendent déjà à cette adresse" }
                return
            }
            queue[u] = Waiting(u, f.hex, t, t, Endpoint().assign(c.remotePoint()), c, c.remoteName() ?: "?", software(c)).also { udpOf(it, c) }
            if (c.remote().supportsObfuscation()) crypt.add(u) else crypt.remove(u)
        } else {
            w.file = f.hex; w.lastSeen = t; w.conn = c; udpOf(w, c)
        }
        val friend = friendSlot(u) && slots.keys.none { friendSlot(it) }
        if (friend || (slots.size < wantedSlots() && best(t)?.user == u)) {
            grant(s, queue.remove(u)!!, t)
        } else {
            sendRank(c, u, t)
        }
    }

    /**
     * OP_REASKFILEPING (UDP) from a client of our queue: it stays in the queue and learns its
     * rank (OP_REASKACK), as in eMule's CClientUDPSocket. Unknown file: OP_FILENOTFOUND; not
     * queued and the queue full: OP_QUEUEFULL; not queued otherwise: no answer (it asks over TCP).
     */
    /** Our downloaders of a complete file (slots and queue), for the source exchange. */
    override fun sourcesFor(hash: Hash, requester: PeerConnection): List<org.dkf.jed2k.Transfer.SourceRecord> =
        if (gate.access(requester, hexOf(hash)) == true) clientsOf(hash, requester) else emptyList()

    private fun clientsOf(hash: Hash, requester: PeerConnection): List<org.dkf.jed2k.Transfer.SourceRecord> {
        val hex = hexOf(hash)
        val me = user(requester)
        val out = ArrayList<org.dkf.jed2k.Transfer.SourceRecord>()
        fun add(u: String, point: Endpoint, socketIp: Int) {
            if (u == me || point.port == 0) return
            val id = point.ip
            // hello ID 0: a client without server, reachable on its socket address
            val ip = when {
                id == 0 -> socketIp
                org.dkf.jed2k.Utils.isLowId(id) -> return
                else -> id
            }
            if (ip == 0) return
            out += org.dkf.jed2k.Transfer.SourceRecord().apply {
                endpoint = Endpoint(ip, point.port)
                userHash = u.takeIf { it.length == 32 }?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()
                cryptOptions = if (u in crypt) 0x03 else 0
                connected = true
            }
        }
        slots.values.filter { it.file.hex == hex }.forEach { s ->
            add(s.user, s.point, s.conn?.socketAddress()?.let { Endpoint.fromInet(it).ip } ?: 0)
        }
        queue.values.filter { it.file == hex }.forEach { add(it.user, it.point, it.ip) }
        return out
    }

    override fun onUdpReask(s: Session, from: java.net.InetSocketAddress, payload: ByteArray) {
        if (payload.size < 16) return
        val udp = s.dhtTracker ?: return
        val hash = Hash.fromBytes(payload.copyOf(16))
        val ip = Endpoint.fromInet(from).ip
        val w = queue.values.firstOrNull { it.ip == ip && it.udpPort == from.port }
        val f = served(s, hash)?.takeIf { gate.byUdp(w?.user, w?.file, it.hex) }
        if (f == null) { udp.sendClientUdp(OP_FILENOTFOUND, hash.getValue(), from); return }
        if (w == null) {
            if (queue.size >= config.maxQueue) udp.sendClientUdp(OP_QUEUEFULL, ByteArray(0), from)
            return
        }
        val t = now()
        w.lastSeen = t
        w.file = f.hex
        f.entry?.let { e -> e.requests.incrementAndGet(); e.sessionRequests.incrementAndGet(); e.lastRequest = t / 1000 }
        val r = rank(w.user, t).coerceIn(1, 0xFFFF)
        udp.sendClientUdp(OP_REASKACK, reaskAnswer(w.udpVersion, f.size, f.have, r), from)
    }

    override fun onRequestParts(c: PeerConnection, hash: Hash, begin: LongArray, end: LongArray) {
        val slot = slots[user(c)] ?: return // no slot: eMule ignores such requests
        gate.check(c, hexOf(hash), { onRequestParts(c, hash, begin, end) }) {
            requestParts(c, slot, hash, begin, end)
            true
        }
    }

    /** A block of the file that we have, and that this client has not asked for yet. */
    private fun mayServe(slot: Slot, b: Long, e: Long): Boolean {
        if (b !in 0 until e || e > slot.file.size || e - b > MAX_REQUEST) return false
        fun same(r: LongArray) = r[0] == b && r[1] == e
        return rangeAvailable(slot.file, b, e) && slot.ranges.none(::same) && slot.sentRanges.none(::same)
    }

    private fun requestParts(c: PeerConnection, slot: Slot, hash: Hash, begin: LongArray, end: LongArray) {
        if (slot.file.hash != hash) {
            val s = sessionOf(c) ?: return
            switchFile(slot, served(s, hash) ?: return)
        }
        slot.conn = c
        slot.lastData = now()
        Journal.debug(TAG) { "Demande de ${Journal.hidden(slot.name)} : " + begin.indices.joinToString { "${begin[it]}-${end[it]}" } + " · en cours " + slot.ranges.joinToString { "${it[0]}-${it[1]}@${it[2]}" } + " · budget $budget" }
        for (i in begin.indices) {
            val b = begin[i]; val e = end[i]
            if (slot.ranges.size >= MAX_RANGES) break
            if (!mayServe(slot, b, e)) continue
            slot.ranges.addLast(longArrayOf(b, e, b))
        }
        // Answer right away rather than at the next tick.
        if (config.enabled && slot.acceptSent) pump(slot, budget)
    }

    override fun onCancel(c: PeerConnection) {
        val u = user(c)
        slots.remove(u)?.let { endSlot(it, requeue = false) }
        queue.remove(u)
    }

    override fun onDisconnect(c: PeerConnection) {
        val u = c.remote().userHash.takeIf { c.remote().handshake }?.let { hexOf(it) } ?: return
        // Credits for what this client sent us on this connection.
        val tg = c.uploadTag as? Tag
        val got = c.statistics().totalPayloadDownload() - (tg?.countedDown ?: 0)
        if (got > 0) { credits.addDownloaded(u, got); tg?.countedDown = c.statistics().totalPayloadDownload() }
        queue[u]?.let { if (it.conn === c) { it.conn = null; settle(it) } }
        val slot = slots[u] ?: return
        if (slot.conn === c) {
            slot.conn = null
            slots.remove(u)
            Journal.debug(TAG) { "${Journal.hidden(slot.name)} s'est déconnecté pendant son slot (${slot.sent} o envoyés, ${slot.ranges.size} plages en cours ; ${c.ioState()})" }
            // Cut before it could ask, or in the middle of its requests: it keeps its turn, back
            // in the queue with its waiting time. Gone with nothing left to ask (download over,
            // or it no longer wants the file): it leaves; it asks again if it needs more. Requeued
            // anyway, a finished client took the slot back again and again (eMule drops it too).
            // Between two requests the client may still lack parts we gave it nothing of: the
            // connection broke (a timeout on either side), it did not leave. It keeps its turn;
            // a low ID could otherwise only come back at its next reask, half an hour later.
            val cut = slot.acceptSent && slot.ranges.isEmpty() && stillWants(slot) && !uploadBanned(u)
            if (cut) Journal.debug(TAG) { "${Journal.hidden(slot.name)} coupé en plein téléchargement : remis en file" }
            endSlot(slot, requeue = !slot.acceptSent || slot.ranges.isNotEmpty() || cut)
            queue[u]?.let { settle(it) }
        }
    }

    // ---- once a second ----

    override fun secondTick(s: Session, sessionTime: Long) {
        tick()
        // jed2k's session time is monotonic (nanoTime), ours is the wall clock: one clock only.
        val now = now()
        val elapsed = if (lastTick == 0L) 1000 else (now - lastTick).coerceIn(1, 5000)
        lastTick = now
        // Queue upkeep: clients that did not ask again within an hour leave (eMule's rule).
        queue.values.removeIf { now - it.lastSeen > QUEUE_PURGE || uploadBanned(it.user) }
        if (missed.size > queue.size + slots.size) missed.keys.retainAll { it in queue || it in slots }
        // Slots: session over (one part or an hour), unused grants, idle uploads.
        for (slot in slots.values.toList()) {
            if ((slot.file.entry != null && shared.get(slot.file.hex) == null) || !gate.byUser(slot.user, slot.file.hex)) {
                Journal.debug(TAG) { "Fin du slot de ${Journal.hidden(slot.name)} : ${Journal.hidden(slot.file.name)} n'est plus partagé" }
                slots.remove(slot.user)
                slot.conn?.send(packet(EDONKEY, OP_OUTOFPARTREQS, ByteArray(0)))
                endSlot(slot, requeue = false)
                continue
            }
            val idle = now - slot.lastData
            // eMule's rule: a session ends after one part or an hour, but only if someone waits.
            val over = (slot.sent >= SESSION_BYTES || now - slot.granted > SESSION_TIME) && queue.values.any { it.retryAt <= now }
            // The direct try got no answer: the next way to reach the client, with its own delay.
            slot.reachNext?.let { next ->
                if (!slot.acceptSent && slot.conn == null && now >= slot.reachAt) {
                    slot.reachNext = null
                    if (!next()) { slots.remove(slot.user); endSlot(slot, requeue = true); queue[slot.user]?.retryAt = now + 5 * 60_000L; continue }
                    slot.reachAt = now
                }
            }
            if ((slot.ranges.isNotEmpty() || (slot.conn?.pendingBytes() ?: 0) > 0) && idle >= 10_000 && idle % 10_000 < elapsed)
                Journal.debug(TAG) { "Envoi à ${Journal.hidden(slot.name)} à l'arrêt depuis ${idle / 1000} s : " + (slot.conn?.ioState() ?: "pas de connexion") + " · " + slot.ranges.joinToString { "${it[0]}-${it[1]}@${it[2]}" } }
            // A callback can still get lost (the client was busy closing a socket, the server
            // dropped it): ask once more before giving the slot up.
            if (slot.callbacks in 1 until CALLBACK_TRIES && !slot.acceptSent && slot.conn == null && now - slot.callbackAt >= CALLBACK_RETRY_MS) {
                slot.callbackAt = now
                slot.callbacks++
                if (s.requestUploadCallback(slot.server, slot.point.ip)) Journal.debug(TAG) { "Rappel de ${Journal.hidden(slot.name)} redemandé (essai ${slot.callbacks})" }
            }
            val unanswered = !slot.acceptSent && now - maxOf(slot.granted, slot.reachAt) > GRANT_TIMEOUT
            val stale = idle > IDLE_TIMEOUT
            val slow = config.recycleSlowSlots && slot.acceptSent && slot.slowSince > 0 && now - slot.slowSince > SLOW_TIME &&
                queue.values.any { it.retryAt <= now }
            if (slow) {
                // eMule BB: the slot goes to someone faster; this client keeps its waiting time
                Journal.debug(TAG) { "Slot lent de ${Journal.hidden(slot.name)} recyclé (${slot.rate} o/s)" }
                slots.remove(slot.user)
                slot.conn?.send(packet(EDONKEY, OP_OUTOFPARTREQS, ByteArray(0)))
                endSlot(slot, requeue = true)
                continue
            }
            if (over || unanswered || stale) {
                Journal.debug(TAG) { "Fin du slot de ${Journal.hidden(slot.name)} : " + when { over -> "session finie"; unanswered -> "pas de réponse"; else -> "inactif ${idle / 1000} s" } + ", ${slot.sent} o envoyés" }
                slots.remove(slot.user)
                if (over) slot.conn?.send(packet(EDONKEY, OP_OUTOFPARTREQS, ByteArray(0)))
                endSlot(slot, requeue = over || unanswered)
                // The callback failed: try again later, the client keeps its place. eMule tries
                // again as soon as the client is the best waiting one; we wait a little, longer
                // after each miss (a client busy closing an old socket answers the next one).
                if (unanswered) {
                    val n = (missed[slot.user] ?: 0) + 1
                    missed[slot.user] = n
                    queue[slot.user]?.retryAt = now + unansweredDelay(n)
                }
            }
        }
        // New slots for the best waiting clients.
        val wanted = wantedSlots()
        var guard = 0
        while (slots.size < wanted && guard++ < 10) {
            val w = best(now) ?: break
            queue.remove(w.user)
            if (!grant(s, w, now)) { w.retryAt = now + 5 * 60_000L; queue[w.user] = w }
        }
        budget = if (config.maxRate > 0) minOf(budget.coerceAtLeast(0) + config.maxRate * elapsed / 1000, config.maxRate) else Long.MAX_VALUE
        if (config.enabled) send()
        // Upload rate over the last seconds, and automatic slots.
        if (now - rateWindowStart >= 5_000) {
            rate = rateWindowBytes * 1000 / maxOf(1, now - rateWindowStart)
            rateWindowBytes = 0; rateWindowStart = now
            if (crypt.size > queue.size + slots.size) crypt.retainAll { it in queue || it in slots }
            slots.values.forEach {
                it.rate = it.rateWindow / 5; it.rateWindow = 0
                it.slowSince = if (it.acceptSent && it.rate < config.slowSlotRate && now - it.granted > SLOW_TIME) (if (it.slowSince == 0L) now else it.slowSince) else 0
            }
            adaptSlots(now)
        }
        countQueuedPerFile()
        publish(now)
    }

    private fun wantedSlots(): Int {
        val c = config
        if (!c.enabled) return 0
        if (c.slots > 0) return c.slots
        if (c.maxRate > 0) return (c.maxRate / c.slotRate).toInt().coerceIn(MIN_SLOTS, MAX_SLOTS)
        return autoSlots
    }

    /** No limit: open a slot while every slot runs at a good rate, close one when they crawl. */
    private fun adaptSlots(now: Long) {
        if (config.maxRate > 0 || config.slots > 0 || now - lastSlotChange < 30_000) return
        val active = slots.values.count { it.conn != null && it.acceptSent }
        if (active == 0) return
        val perSlot = rate / active
        if (active >= autoSlots && perSlot >= config.slotRate && autoSlots < MAX_SLOTS) { autoSlots++; lastSlotChange = now }
        else if (perSlot < MIN_SLOT_RATE && autoSlots > MIN_SLOTS) { autoSlots--; lastSlotChange = now }
    }

    /** Anti-XS: told of each source exchange request that came far too soon, with its file (MD4 hex). */
    @Volatile var onSxAbuse: (PeerConnection, String) -> Unit = { _, _ -> }

    override fun onSxTooSoon(c: PeerConnection, file: Hash) = onSxAbuse(c, hexOf(file))

    /** False for clients whose identity failed (eMule then counts no credits). */
    @Volatile var creditGate: (String) -> Boolean = { true }

    private fun creditOf(user: String): Double =
        if (config.credits && creditGate(user)) credits.factor(user) else 1.0

    private fun score(w: Waiting, now: Long): Long {
        val waited = (now - w.since) / 1000.0
        val credit = creditOf(w.user)
        val e = shared.get(w.file)
        val prio = when (val p = e?.known?.priority ?: SharePriority.AUTO) {
            SharePriority.AUTO -> when { (e?.queued ?: 0) > 20 -> SharePriority.LOW; (e?.queued ?: 0) > 1 -> SharePriority.NORMAL; else -> SharePriority.HIGH }
            else -> p
        }
        val size = e?.known?.size ?: Long.MAX_VALUE
        val small = if (config.pushSmallFiles && size < Ed2kHasher.PART_SIZE) 2.0 else 1.0
        val rare = if (config.pushRareFiles) maxOf(
            when (e?.queued ?: 0) { in 0..1 -> 3.0; in 2..5 -> 1.5; else -> 1.0 },
            when (e?.networkSources ?: -1) { -1 -> 1.0; in 0..2 -> 3.0; in 3..5 -> 1.5; else -> 1.0 },
        ) else 1.0
        val release = if (w.file in config.releaseFiles) 2.0 else 1.0
        return (waited * credit * prio.factor * small * rare * release / 10.0).toLong()
    }

    /** PayBackFirst: we owe this client (it sent us more than we sent it, 1 MiB at least). */
    private fun owed(user: String): Boolean {
        if (!creditGate(user)) return false
        val c = credits.get(user)
        return c.downloaded >= 1_048_576L && c.downloaded > c.uploaded
    }

    private var lastSpread = 0L

    /** ED-96: the address several clients may share, null when it stands for no one in particular. */
    @Volatile internal var addressOf: (Int) -> Int? = { ip -> ip.takeIf(AddressShare::counts) }

    /** ED-96: clients other than [user], friends with a slot of their own aside, that wait or receive at the address [ip]. */
    private fun othersAt(ip: Int, user: String): Int {
        val a = addressOf(ip) ?: return 0
        return queue.values.count { it.ip == a && it.user != user && !friendSlot(it.user) } +
            slots.values.count { it.ip == a && it.user != user && !friendSlot(it.user) }
    }

    /** ED-96: the clients at this address already hold their share of the slots. */
    private fun addressServed(w: Waiting): Boolean {
        val held = slots.values.count { it.ip == w.ip && !friendSlot(it.user) }
        return held > 0 && !friendSlot(w.user) && AddressShare.served(held, wantedSlots()) && addressOf(w.ip) != null
    }

    /** Fair Play: this file already holds half the slots (and more than one). */
    private fun crowded(hex: String): Boolean {
        if (!config.fairPlay) return false
        val onFile = slots.values.count { it.file.hex == hex }
        return onFile >= 2 && onFile * 2 >= wantedSlots()
    }

    /** Full copies of a file sent (the least-sent block), for the PowerShare copy limit. */
    fun copiesSent(hex: String): Int = spread[hex]?.minOrNull() ?: 0

    /** ED-99: why the score is zero, then what else changes the turn of this client. */
    private fun noteOf(w: Waiting, score: Long): String? =
        withScore(score, turnNote(w))

    private fun turnNote(w: Waiting): String? = when {
        config.credits && !creditGate(w.user) -> Texts.get("ed2k.ed2kUploads.identiteNonVerifiee")
        w.file in config.releaseFiles -> Texts.get("ed2k.ed2kUploads.bonusSortie")
        config.payBackFirst && owed(w.user) -> Texts.get("ed2k.ed2kUploads.luiDoitDonnees")
        powerShared(w.file) -> "PowerShare"
        w.retryAt > now() -> Texts.get("ed2k.ed2kUploads.injoignableNouvelEssai")
        addressServed(w) -> Texts.get("ed2k.ed2kUploads.adresseDejaServie")
        else -> null
    }

    private fun powerShared(hex: String) = hex in config.powerShare &&
        (config.powerShareMaxCopies <= 0 || copiesSent(hex) < config.powerShareMaxCopies)

    /** Why the next slot goes to the client [best] picks (shown in the Envois tab). */
    private var bestReason: String? = null

    private fun best(now: Long): Waiting? {
        bestReason = null
        val all = queue.values.filter { it.retryAt <= now && it.settleUntil <= now }
        if (all.isEmpty()) return null
        // Fair Play: a file holding half the slots waits, unless nothing else is asked for
        // ED-96: so does an address holding its share of them, unless nobody else waits
        val fair = all.filter { !addressServed(it) }.ifEmpty { all }
        val ready = fair.filter { !crowded(it.file) }.ifEmpty { fair }
        // PowerShare first, within its slot limit (ED-48)
        if (config.powerShare.isNotEmpty()) {
            val used = slots.values.count { powerShared(it.file.hex) }
            if (config.powerShareSlots <= 0 || used < config.powerShareSlots) {
                ready.filter { powerShared(it.file) }.maxByOrNull { score(it, now) }?.let { bestReason = "PowerShare"; return it }
            }
        }
        // Spread Credits Slot: now and then, someone we never traded with gets a turn
        if (config.spreadCredits && config.credits && now - lastSpread > config.spreadEveryMinutes.coerceAtLeast(5) * 60_000L) {
            ready.filter { credits.get(it.user).let { c -> c.uploaded == 0L && c.downloaded == 0L } }.maxByOrNull { now - it.since }?.let {
                lastSpread = now; bestReason = Texts.get("ed2k.ed2kUploads.slotNouveauVenu"); return it
            }
        }
        if (config.payBackFirst) ready.filter { owed(it.user) }.maxByOrNull { score(it, now) }?.let { bestReason = Texts.get("ed2k.ed2kUploads.luiDevaitDonnees"); return it }
        return ready.maxByOrNull { score(it, now) }
    }

    private fun rank(u: String, now: Long): Int {
        val mine = queue[u]?.let { score(it, now) } ?: return 0
        return 1 + queue.values.count { it.user != u && score(it, now) > mine }
    }

    private fun sendRank(c: PeerConnection, u: String, now: Long) {
        val r = rank(u, now).coerceIn(1, 0xFFFF)
        c.send(packet(EMULE, OP_QUEUERANKING, buf(12) { putShort(r.toShort()).put(ByteArray(10)) }))
    }

    /** Gives [w] a slot: accept now if connected, else call it back (high ID only). */
    private fun grant(s: Session, w: Waiting, now: Long): Boolean {
        val f = served(s, Hash.fromString(w.file.uppercase()))?.takeIf { gate.byUser(w.user, it.hex) } ?: return true // file gone, or no longer for it: drop the client
        val conn = w.conn?.takeIf { !it.isClosed }
        val highId = Ed2kState.isHighId(w.point.ip) && w.point.port != 0
        val key = if (w.user in crypt) runCatching { Hash.fromString(w.user.uppercase()).getValue() }.getOrNull() else null
        // A low ID can only be reached through the server it is logged on (eMule's callback).
        val serverCallback = conn == null && !highId && s.requestUploadCallback(w.server, w.point.ip)
        // Without one, its real address may still answer (LAN, Kad-only client with an open
        // port): try it, then the links between Partage P2P apps (IPv6, NAT traversal, step 9).
        val direct = conn == null && !highId && !serverCallback && w.ip != 0 && w.point.port != 0 && !Ed2kState.isHighId(w.point.ip)
        // TM-1: last, the server it is logged on introduces the two of us (hole punch).
        val linkTry = { reachLowId(w.user, key) || s.requestUploadPunch(w.server, w.point.ip) }
        val linked = conn == null && !highId && !serverCallback && !direct && linkTry()
        val callback = serverCallback || direct || linked
        if (conn == null && !highId && !callback) return false
        val slot = Slot(w.user, conn, f, w.since, w.name, w.software, w.point, now, now,
            ip = w.ip, udpPort = w.udpPort, udpVersion = w.udpVersion, server = w.server, reason = bestReason)
        slots[w.user] = slot
        f.entry?.let { it.accepts.incrementAndGet(); it.sessionAccepts.incrementAndGet() }
        if (conn != null) {
            conn.send(packet(EDONKEY, OP_ACCEPTUPLOADREQ, ByteArray(0)))
            slot.acceptSent = true
        } else if (direct) {
            Journal.debug(TAG) { "Slot pour ${Journal.hidden(w.name)} (ID basse sans serveur) : connexion directe tentée" }
            slot.reachNext = linkTry
            slot.reachAt = now + DIRECT_TRY_MS
            s.connectForUpload(Endpoint(w.ip, w.point.port), key)
        } else if (callback) {
            if (serverCallback) { slot.callbackAt = now; slot.callbacks = 1 }
            Journal.debug(TAG) { "Slot pour ${Journal.hidden(w.name)} (ID basse) : rappel demandé" }
        } else {
            // Call back obfuscated when the client said it supports it (its user hash keys RC4).
            s.connectForUpload(Endpoint().assign(w.point), key)
        }
        Journal.debug(TAG) { "Slot d'envoi pour ${Journal.hidden(w.name)} (${Journal.hidden(f.name)})" }
        onGranted(w.user)
        return true
    }

    private fun endSlot(slot: Slot, requeue: Boolean) {
        runCatching { slot.channel?.close() }
        slot.channel = null
        if (slot.sent > 0) credits.addUploaded(slot.user, slot.sent)
        val live = slot.conn?.takeIf { !it.isClosed }
        if (requeue && queue.size < config.maxQueue && slot.sent < SESSION_BYTES) {
            // Interrupted: back with its old waiting time. A finished session starts over.
            queue[slot.user] = Waiting(slot.user, slot.file.hex, slot.waitingSince, now(), slot.point, live, slot.name, slot.software,
                ip = slot.ip, udpPort = slot.udpPort, udpVersion = slot.udpVersion, server = slot.server)
        } else if (requeue) {
            queue[slot.user] = Waiting(slot.user, slot.file.hex, now(), now(), slot.point, live, slot.name, slot.software,
                ip = slot.ip, udpPort = slot.udpPort, udpVersion = slot.udpVersion, server = slot.server)
        }
    }

    /**
     * A low ID's connection with us just closed. A callback sent right now can reach it before
     * it has handled the close: eMule and aMule (CUpDownClient::TryToConnect) then still see the
     * old socket as connected, "reuse" it and never connect back, and the slot is lost for
     * minutes. The next callback waits until the client has surely dropped that socket.
     */
    private fun stillWants(slot: Slot): Boolean {
        val n = pieces(slot.file.size)
        val theirs = needs[slot.file.hex]?.get(slot.user)?.takeIf { it.size == n } ?: return false
        return stillWants(slot.file.size, theirs, slot.file.have, slot.partBytes ?: LongArray(n))
    }

    private fun settle(w: Waiting) {
        if (!Ed2kState.isHighId(w.point.ip) || w.point.port == 0) w.settleUntil = now() + CALLBACK_SETTLE_MS
    }

    /** Bytes we may still send before the next tick (the rate limit; unlimited = Long.MAX_VALUE). */
    private var budget = Long.MAX_VALUE

    /** Once a second: every active slot gets its share of the budget. */
    private fun send() {
        val active = slots.values.filter { it.conn != null && it.acceptSent && it.ranges.isNotEmpty() && !it.conn!!.isClosed }
        if (active.isEmpty()) return
        val share = if (budget == Long.MAX_VALUE) Long.MAX_VALUE else budget / active.size + 1
        for (slot in active) pump(slot, share)
    }

    /** The socket of [c] emptied: keep its slot busy without waiting for the next tick. */
    override fun onDrained(c: PeerConnection) {
        if (!config.enabled) return
        val slot = slots.values.firstOrNull { it.conn === c } ?: return
        if (slot.acceptSent && slot.ranges.isNotEmpty()) pump(slot, budget)
    }

    /**
     * True while pump() runs: sending can drain the socket at once and call onDrained()
     * from inside c.send(), which must not start a second pump on the same ranges.
     */
    private var pumping = false

    private fun pump(slot: Slot, allowance: Long) {
        if (pumping) return
        pumping = true
        try { pumpOnce(slot, allowance) } finally { pumping = false }
    }

    private fun pumpOnce(slot: Slot, allowance: Long) {
        val c = slot.conn ?: return
        var mine = minOf(allowance, budget)
        while (mine > 0 && slot.ranges.isNotEmpty() && c.pendingBytes() < MAX_PENDING) {
            val sent = runCatching { sendSome(slot, c, mine) }.getOrElse { e ->
                Journal.w(TAG, "Lecture impossible de ${Journal.hidden(slot.file.name)} : ${e.message}")
                slots.remove(slot.user); endSlot(slot, requeue = false); c.closeUpload(); 0L
            }
            if (sent <= 0) break
            mine -= sent
            if (budget != Long.MAX_VALUE) budget -= sent
        }
    }

    /** Sends the next piece of the first requested range; returns the payload bytes queued. */
    private fun sendSome(slot: Slot, c: PeerConnection, allowance: Long): Long {
        val r = slot.ranges.first()
        val ch = slot.channel ?: slot.file.open().also { slot.channel = it }
        val begin = r[0]; val end = r[1]
        // Whole range at once when compressing: the client inflates one stream per range.
        if (r[2] == begin && config.compression && c.supportsCompression() && compressible(slot.file.name)) {
            val data = read(ch, begin, (end - begin).toInt())
            val level = config.compressionLevel.coerceIn(1, 9)
            if (level != deflaterLevel) { deflater.setLevel(level); deflaterLevel = level }
            deflater.reset(); deflater.setInput(data); deflater.finish()
            val out = ByteArray(data.size + 64)
            val n = deflater.deflate(out)
            if (deflater.finished() && n < data.size * 9 / 10) {
                done(slot)
                count(slot, data.size.toLong())
                var off = 0
                while (off < n) {
                    val len = minOf(PACKET_DATA, n - off)
                    val large = end > 0xFFFFFFFFL
                    val head = if (large) 16 + 8 + 4 else 16 + 4 + 4
                    c.send(packet(EMULE, if (large) OP_COMPRESSEDPART_I64 else OP_COMPRESSEDPART, buf(head + len) {
                        put(hashBytes(slot.file))
                        if (large) putLong(begin) else putInt(begin.toInt())
                        putInt(n).put(out, off, len)
                    }))
                    off += len
                }
                return n.toLong()
            }
        }
        val from = r[2]
        val len = minOf(PACKET_DATA.toLong(), end - from, maxOf(allowance, 1)).toInt()
        val data = read(ch, from, len)
        val large = end > 0xFFFFFFFFL
        // Bookkeeping first: nothing below may see this range half-updated.
        r[2] = from + len
        if (r[2] >= end) done(slot)
        count(slot, len.toLong())
        c.send(if (large) {
            packet(EMULE, OP_SENDINGPART_I64, buf(16 + 16 + len) { put(hashBytes(slot.file)).putLong(from).putLong(from + len).put(data) })
        } else {
            packet(EDONKEY, OP_SENDINGPART, buf(16 + 8 + len) { put(hashBytes(slot.file)).putInt(from.toInt()).putInt((from + len).toInt()).put(data) })
        })
        return len.toLong()
    }

    private fun count(slot: Slot, bytes: Long) {
        slot.sent += bytes; slot.rateWindow += bytes; slot.lastData = now()
        sessionSent += bytes; rateWindowBytes += bytes
        slot.file.entry?.let { it.transferred.addAndGet(bytes); it.sessionTransferred.addAndGet(bytes) }
        shared.markDirty()
    }

    private fun read(ch: FileChannel, pos: Long, len: Int): ByteArray {
        val b = ByteBuffer.allocate(len)
        while (b.hasRemaining()) {
            val n = ch.read(b, pos + b.position())
            if (n < 0) throw java.io.EOFException(Texts.get("ed2k.ed2kUploads.finFichier"))
        }
        return b.array()
    }

    private fun rangeAvailable(f: Served, b: Long, e: Long): Boolean {
        val have = f.have ?: return true
        val first = (b / Ed2kHasher.PART_SIZE).toInt()
        val last = ((e - 1) / Ed2kHasher.PART_SIZE).toInt()
        return (first..last).all { it < have.size && have[it] }
    }

    private fun countQueuedPerFile() {
        val counts = queue.values.groupingBy { it.file }.eachCount()
        shared.files.value.forEach { it.queued = counts[it.known.md4Hex] ?: 0 }
    }

    private fun publish(now: Long) {
        val names = { hex: String -> shared.get(hex)?.known?.name ?: hex }
        val waiting = queue.values.map { it to score(it, now) }.sortedByDescending { it.second }
        _state.value = UploadState(
            uploads = slots.values.map {
                val left = (SESSION_BYTES - it.sent).coerceAtLeast(0)
                UploadInfo(it.name, it.software, it.file.name, it.rate, it.sent, it.granted, creditOf(it.user), countryOf(it.point),
                    remainingSec = if (it.rate > 0) left / it.rate else null, reason = it.reason, user = it.user)
            },
            queue = waiting.take(MAX_SHOWN).mapIndexed { i, (w, sc) ->
                WaitingInfo(w.name, w.software, names(w.file), (now - w.since) / 1000, sc, i + 1, !Ed2kState.isHighId(w.point.ip), countryOf(w.point), w.conn?.let { !it.isClosed() } == true, noteOf(w, sc), w.user)
            },
            slots = wantedSlots(),
            rate = rate,
            sessionSent = sessionSent,
        )
    }

    /**
     * The queue survives a restart (ScarAngel): each client keeps its waiting time. Saved when
     * eMule stops, read back before it starts; a client that does not ask again within the
     * hour leaves as usual. Lines: user, file, since, ip, port, socket ip, udp port, udp version, name, software.
     */
    fun saveQueue(f: java.io.File) {
        runCatching {
            f.writeTextAtomically(queue.values.joinToString("") { w ->
                listOf(w.user, w.file, w.since, w.point.ip, w.point.port, w.ip, w.udpPort, w.udpVersion, clean(w.name), clean(w.software)).joinToString("\t") + "\n"
            })
        }.onFailure { Journal.w(TAG, "File d'attente non enregistrée : ${it.message}") }
    }

    fun loadQueue(f: java.io.File, maxAgeMs: Long = QUEUE_KEEP) {
        if (!f.isFile) return
        val t = now()
        runCatching {
            f.readLines().forEach { l ->
                val p = l.split('\t')
                if (p.size < 10 || p[0].length != 32 || queue.size >= config.maxQueue) return@forEach
                val since = p[2].toLongOrNull() ?: return@forEach
                if (t - since > maxAgeMs) return@forEach
                queue[p[0]] = Waiting(p[0], p[1], since, t, Endpoint(p[3].toInt(), p[4].toInt()), null, p[8], p[9],
                    ip = p[5].toInt(), udpPort = p[6].toInt(), udpVersion = p[7].toInt())
            }
            Journal.i(TAG, "${queue.size} client(s) remis dans la file d'attente avec leur temps d'attente")
        }.onFailure { Journal.w(TAG, "File d'attente illisible : ${it.message}") }
    }

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ')

    private fun sessionOf(c: PeerConnection): Session? = sessionRef

    /** Set by the engine: the session whose connections call this handler. */
    @Volatile var sessionRef: Session? = null

    private fun software(c: PeerConnection): String = c.software()?.takeIf { it.isNotBlank() } ?: "client eD2k"

    private fun hashBytes(f: Served): ByteArray = f.hash.getValue()

    private fun hexOf(h: Hash): String = h.getValue().joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "eMule client"
        const val EDONKEY = 0xE3.toByte()
        const val EMULE = 0xC5.toByte()
        const val OP_SENDINGPART = 0x46.toByte()
        const val OP_FILEREQANSNOFIL = 0x48.toByte()
        const val OP_FILESTATUS = 0x50.toByte()
        /** eMule mods' ICS: hash, part count (eMule's), bits of the parts holding data. */
        const val OP_FILEINCSTATUS = 0x8E.toByte()

        fun incStatus(hash: ByteArray, count: Int, started: BooleanArray): ByteArray {
            val bits = ByteArray((count + 7) / 8)
            for (i in 0 until minOf(count, started.size)) if (started[i]) bits[i / 8] = (bits[i / 8].toInt() or (1 shl (i % 8))).toByte()
            return java.nio.ByteBuffer.allocate(18 + bits.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .put(hash).putShort(count.toShort()).put(bits).array()
        }
        const val OP_HASHSETANSWER = 0x52.toByte()
        const val OP_ACCEPTUPLOADREQ = 0x55.toByte()
        const val OP_OUTOFPARTREQS = 0x57.toByte()
        const val OP_REQFILENAMEANSWER = 0x59.toByte()
        const val OP_COMPRESSEDPART = 0x40.toByte()
        const val OP_QUEUERANKING = 0x60.toByte()
        const val OP_REASKACK = 0x91.toByte()
        const val OP_FILENOTFOUND = 0x92.toByte()
        const val OP_QUEUEFULL = 0x93.toByte()
        const val OP_COMPRESSEDPART_I64 = 0xA1.toByte()
        const val OP_SENDINGPART_I64 = 0xA2.toByte()
        /** eMule's OLD_MAX_EMULE_FILE_SIZE: above it, only for clients announcing large files. */
        const val OLD_MAX_FILE_SIZE = 4_290_048_000L
        /** eMule sends file data in 10 KiB packets. */
        const val PACKET_DATA = 10_240
        /** A request covers at most one 180 KiB block; a little slack for odd clients. */
        const val MAX_REQUEST = 3 * Ed2kHasher.EMBLOCK_SIZE
        const val SESSION_BYTES = Ed2kHasher.PART_SIZE
        const val SESSION_TIME = 3_600_000L
        const val QUEUE_PURGE = 3_600_000L
        /** A saved queue entry older than this is not restored. */
        const val QUEUE_KEEP = 3L * 24 * 3_600_000L
        const val GRANT_TIMEOUT = 60_000L
        /** Delay between our connection to a low ID closing and a callback to it. */
        const val CALLBACK_SETTLE_MS = 10_000L
        /** A server callback left unanswered this long is asked again, [CALLBACK_TRIES] times in all. */
        const val CALLBACK_RETRY_MS = 20_000L
        const val CALLBACK_TRIES = 2
        /** How long a direct try at a low ID without server may take before the next way. */
        const val DIRECT_TRY_MS = 10_000L
        const val IDLE_TIMEOUT = 90_000L
        const val MIN_SLOTS = 2
        const val MAX_SLOTS = 40
        const val MIN_SLOT_RATE = 3 * 1024L
        /** A slot slower than the slow rate for this long is recycled (eMule BB). */
        const val SLOW_TIME = 60_000L
        const val MAX_PENDING = 256 * 1024
        const val DONE_MEMORY = 32
        const val MAX_SHOWN = 500
        /** Downloaders remembered per file for SOTN, and how many it needs before hiding anything. */
        const val MAX_NEEDS = 200
        /** Blocks one client may have waiting: far more than any asks for, few enough to look through. */
        const val MAX_RANGES = 100
        const val SOTN_MIN_CLIENTS = 3

        /**
         * The parts we have ([have]) of a file of [size] bytes, as eMule reads them: its part count (0: complete;
         * another count is refused), then the bits of the real parts.
         */
        internal fun partStatus(size: Long, have: BooleanArray?): ByteArray {
            if (have == null || have.all { it }) return buf(2) { putShort(0) }
            val bits = ByteArray((have.size + 7) / 8)
            have.forEachIndexed { i, h -> if (h) bits[i / 8] = (bits[i / 8].toInt() or (1 shl (i % 8))).toByte() }
            return buf(2 + bits.size) { putShort(partCount(size).toShort()).put(bits) }
        }

        /** OP_REASKACK for a client of UDP version [version]: our parts for the recent ones, then its [rank]. */
        internal fun reaskAnswer(version: Int, size: Long, have: BooleanArray?, rank: Int): ByteArray {
            val parts = if (version > 3) partStatus(size, have) else ByteArray(0)
            return buf(parts.size + 2) { put(parts).putShort(rank.toShort()) }
        }

        /** eMule's part count in a status: size / part + 1 (an empty last part when it divides). */
        fun partCount(size: Long): Int = (size / Ed2kHasher.PART_SIZE + 1).toInt()

        /** Real parts of a file (the bits of a status). */
        /**
         * True when the client still lacks a part we can give and this slot did not send in
         * full: [theirs] the parts it had when it asked, [ours] ours (null: complete file),
         * [sent] the bytes of each part sent here. Unknown parts count as had.
         */
        fun stillWants(size: Long, theirs: BooleanArray, ours: BooleanArray?, sent: LongArray): Boolean =
            (0 until pieces(size)).any { i ->
                val len = minOf(size, (i + 1L) * Ed2kHasher.PART_SIZE) - i * Ed2kHasher.PART_SIZE
                len > 0 && theirs.getOrElse(i) { true }.not() && ours?.getOrNull(i) != false && sent.getOrElse(i) { 0 } < len
            }

        /** Adds the bytes of [begin]..[end] to the parts they fall in. */
        fun addPartBytes(parts: LongArray, begin: Long, end: Long) {
            var b = begin
            while (b < end) {
                val i = (b / Ed2kHasher.PART_SIZE).toInt()
                val stop = minOf(end, (i + 1L) * Ed2kHasher.PART_SIZE)
                if (i < parts.size) parts[i] += stop - b
                b = stop
            }
        }

        /** Wait before calling back a client after [n] unanswered callbacks in a row. */
        fun unansweredDelay(n: Int): Long = when (n) { 1 -> 60_000L; 2 -> 120_000L; else -> 5 * 60_000L }

        fun pieces(size: Long): Int = ((size + Ed2kHasher.PART_SIZE - 1) / Ed2kHasher.PART_SIZE).toInt().coerceAtLeast(1)
        private val INCOMPRESSIBLE = setOf(
            "zip", "rar", "7z", "gz", "bz2", "xz", "zst", "cab", "jar", "apk",
            "mp3", "ogg", "opus", "flac", "aac", "m4a", "wma",
            "avi", "mkv", "mp4", "m4v", "mov", "wmv", "webm", "mpg", "mpeg", "ts", "flv", "rm", "rmvb", "ogm",
            "jpg", "jpeg", "png", "gif", "webp", "heic", "avif", "pdf", "epub", "iso.gz",
        )

        fun compressible(name: String) = name.substringAfterLast('.', "").lowercase() !in INCOMPRESSIBLE

        private fun buf(size: Int, f: ByteBuffer.() -> Unit): ByteArray =
            ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(f).array()

        private fun packet(proto: Byte, op: Byte, body: ByteArray) = RawPacket(proto, op, body)
    }
}
