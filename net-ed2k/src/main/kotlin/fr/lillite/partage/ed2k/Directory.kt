package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.KadId
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import org.dkf.jed2k.protocol.tag.Tag
import java.net.InetAddress

/**
 * What our directory profile shows. Signing up is voluntary (off by default), and each field
 * is the user's choice: by default only the nickname and the number of shared files.
 */
data class DirectoryConfig(
    val enabled: Boolean = false,
    val pseudo: String = "",
    val showFileCount: Boolean = true,
    val showCountry: Boolean = false,
    /** Members may list our shared files without being our friends. */
    val openList: Boolean = false,
    /** Two-letter country code, given by the app (only sent when [showCountry]). */
    val country: String = "",
    /** Entries of the DHT index we let other users search (0: not shared). */
    val sharedIndex: Int = 0,
    /** A short introduction (CF-28), empty: not shown. */
    val bio: String = "",
    /** Interests, as short words (CF-28). */
    val interests: List<String> = emptyList(),
    /** Discussion rooms we joined (CF-30): other members find us there. */
    val rooms: List<String> = emptyList(),
    /** Spammers we reported (user hashes, CF-19), shared only when the user turned it on. */
    val reports: List<String> = emptyList(),
    /**
     * LF-14: the public key (64 hex digits) of our list of public torrents, given only when the user
     * publishes that list; empty: not on the profile (then the list is not tied to the nickname).
     */
    val torrentList: String = "",
    /** RS-143: files of the public part of our eMule index members may receive (0: not shared). */
    val sharedEd2kIndex: Int = 0,
)

/** One Partage P2P user found in the directory. */
data class DirectoryEntry(
    val userHash: String,
    val pseudo: String,
    val host: String,
    val port: Int,
    val fileCount: Int?,
    val country: String?,
    val openList: Boolean,
    /** Behind a firewall (low ID): a message or a list request may not reach it. */
    val firewalled: Boolean,
    /** Entries of the DHT index this user lets others search (0: not shared). */
    val indexEntries: Int = 0,
    val bio: String = "",
    val interests: List<String> = emptyList(),
    val rooms: List<String> = emptyList(),
    /** Spammers this member reported. */
    val reports: List<String> = emptyList(),
    /** When a Kad search last returned this profile (VF-25); 0: never stamped. */
    val lastSeen: Long = 0,
    /** LF-14: the key of this member's list of public torrents (64 lower-case hex digits), empty: none given. */
    val torrentList: String = "",
    /** RS-143: files of the public part of this member's eMule index one may receive (0: not shared). */
    val ed2kEntries: Int = 0,
)

data class DirectoryState(
    val publishedAt: Long = 0,
    /** Kad nodes that stored our profile at the last publication. */
    val storedOn: Int = 0,
    val searching: Boolean = false,
    val lastSearch: Long = 0,
    val note: String? = null,
    /** Members the search in progress found so far (VF-24). */
    val found: Int = 0,
)

/** What the engine knows about us when it publishes. */
data class DirectoryMe(val userHash: Hash, val host: String, val port: Int, val files: Int, val firewalled: Boolean)

/**
 * The Partage P2P directory: users who sign up publish a small profile on Kad under one
 * keyword of the application; anyone can then list the members, write to them, browse the
 * files they open, or pick one at random. There is no server: Kad nodes (eMule's and aMule's
 * too, which keep tags they do not know) store each profile for 24 h, so we publish again
 * every [REPUBLISH]. Leaving stops publishing; the profile then disappears within a day.
 *
 * Only Partage P2P users are listed: entries without our version tag are ignored, and we
 * never write to eMule clients who did not sign up.
 */
class Directory(
    private val tracker: () -> DhtTracker?,
    private val me: () -> DirectoryMe?,
    private val now: () -> Long = System::currentTimeMillis,
    /** Where the members are kept between launches (VF-21); null: memory only. */
    private val file: java.io.File? = null,
) {
    @Volatile var config = DirectoryConfig()
        set(v) {
            val changed = v != field
            field = v
            if (changed) next = 0
        }
    @Volatile var minContacts = KadPublisher.MIN_CONTACTS
    @Volatile private var next = 0L
    @Volatile private var running = false
    private val _members = MutableStateFlow<List<DirectoryEntry>>(emptyList())
    @Volatile private var loaded = false
    val members: StateFlow<List<DirectoryEntry>> = _members.asStateFlow()
    private val _state = MutableStateFlow(DirectoryState())
    val state: StateFlow<DirectoryState> = _state.asStateFlow()

    /** Called every second or so by the engine: publishes our profile when it is due. */
    fun tick() {
        val c = config
        if (!c.enabled || running) return
        val time = now()
        if (time < next) return
        val t = tracker() ?: return
        if (runCatching { t.routingTableSize.left }.getOrDefault(0) < minContacts) return
        val m = me() ?: run { _state.update { it.copy(note = Texts.get("ed2k.directory.adressePubliqueEncore")) }; return }
        val entry = runCatching { entryOf(c, m) }.getOrElse {
            Journal.w(TAG, "Fiche d'annuaire invalide : ${it.message}"); next = time + RETRY; return
        }
        running = true
        next = time + RUNNING_GUARD
        try {
            t.publishKeyword(KEYWORD, listOf(entry)) { _, stored, asked ->
                running = false
                val at = now()
                next = at + if (stored > 0) REPUBLISH else RETRY
                _state.update {
                    it.copy(
                        publishedAt = if (stored > 0) at else it.publishedAt, storedOn = stored,
                        note = if (stored > 0) null else Texts.get("ed2k.directory.aucunNudKad", asked),
                    )
                }
                Journal.i(TAG, "Fiche d'annuaire stockée sur $stored/$asked nœud(s) Kad")
            }
        } catch (e: Exception) {
            running = false
            next = time + RETRY
            Journal.w(TAG, "Publication de la fiche impossible : ${e.message}")
        }
    }

    /** Our address changed: the profile goes out again at the next tick. */
    fun republishSoon() { next = 0 }

    @Volatile private var autoDone = false

    /**
     * True once, when the user is signed up and Kad is ready: the engine then searches the
     * directory in the background, so the list is fresh when it is opened (VF-23).
     */
    fun autoRefreshDue(): Boolean {
        if (autoDone || !config.enabled || _state.value.searching) return false
        val t = tracker() ?: return false
        if (runCatching { t.routingTableSize.left }.getOrDefault(0) < minContacts) return false
        autoDone = true
        return true
    }

    /**
     * Lists the members, showing them as Kad nodes answer (VF-20): [ask] runs the keyword
     * search, hands each node's answer to its second argument, and returns all answers.
     * A member found now is stamped with the time (VF-25) and keeps its newest address (VF-27).
     */
    suspend fun refreshLive(ask: suspend (String, (List<KadSearchEntry>) -> Unit) -> List<KadSearchEntry>, self: String?): List<DirectoryEntry> {
        loadSaved()
        _state.update { it.copy(searching = true, found = 0) }
        val round = LinkedHashMap<String, DirectoryEntry>()
        var closed = false
        fun add(list: List<KadSearchEntry>, last: Boolean = false): List<DirectoryEntry> = synchronized(round) {
            // a node answering after the search ended changes nothing any more
            if (closed) return _members.value
            if (last) closed = true
            val t = now()
            parse(list).filter { it.userHash != self }.forEach { round[it.userHash] = it.copy(lastSeen = t) }
            val merged = _members.updateAndGet { l -> (round.values.toList() + l).distinctBy { it.userHash }.take(MAX_MEMBERS) }
            _state.update { it.copy(found = round.size) }
            merged
        }
        try {
            val all = ask(KEYWORD) { part -> add(part) }
            val merged = add(all, last = true)
            save(merged)
            return merged
        } finally {
            synchronized(round) { closed = true }
            _state.update { it.copy(searching = false, lastSearch = now()) }
        }
    }

    /** Lists the members: [ask] runs the Kad keyword search and returns its answers. */
    suspend fun refresh(ask: suspend (String) -> List<KadSearchEntry>, self: String?): List<DirectoryEntry> {
        loadSaved()
        _state.update { it.copy(searching = true) }
        try {
            val found = parse(ask(KEYWORD)).filter { it.userHash != self }
            // keep members seen earlier this session that this round did not reach
            val t = now()
            val merged = _members.updateAndGet { l -> (found.map { it.copy(lastSeen = t) } + l).distinctBy { it.userHash }.take(MAX_MEMBERS) }
            save(merged)
            return merged
        } finally {
            _state.update { it.copy(searching = false, lastSearch = now()) }
        }
    }

    fun random(): DirectoryEntry? = _members.value.randomOrNull()

    /**
     * Reads the members kept on the phone (VF-21), once; the engine calls it off the main
     * thread when it starts. Members already found this session stay in front.
     */
    fun loadSaved() {
        // a search that ends meanwhile waits here: it never saves the file before the kept members are in
        synchronized(loadLock) {
            if (loaded) return
            val saved = load()
            if (saved.isNotEmpty()) _members.update { l -> (l + saved).distinctBy { it.userHash }.take(MAX_MEMBERS) }
            loaded = true
        }
    }

    private val loadLock = Any()

    /** The members kept on the phone (VF-21): those seen in the last 7 days. */
    private fun load(): List<DirectoryEntry> {
        val f = file ?: return emptyList()
        return runCatching {
            if (!f.isFile) return emptyList()
            val limit = now() - KEEP_MS
            fr.lillite.partage.core.security.PrivateStore.readLines(f).mapNotNull(DirectoryLine::decode).filter { it.lastSeen >= limit }.distinctBy { it.userHash }.take(MAX_MEMBERS)
        }.getOrElse { Journal.w(TAG, "Annuaire gardé illisible : ${it.message}"); emptyList() }
    }

    private fun save(list: List<DirectoryEntry>) {
        val f = file ?: return
        val limit = now() - KEEP_MS
        runCatching {
            fr.lillite.partage.core.security.PrivateStore.writeText(f, list.filter { it.lastSeen >= limit }.joinToString("") { DirectoryLine.encode(it) + "\n" })
        }.onFailure { Journal.w(TAG, "Annuaire non gardé : ${it.message}") }
    }

    companion object {
        /** The Kad keyword the profiles are stored under (one word: Kad indexes words). */
        const val KEYWORD = "partagep2pannuaire"
        const val TAG_VERSION = "PPdv"
        const val TAG_ADDRESS = "PPda"
        const val TAG_FILES = "PPdn"
        const val TAG_COUNTRY = "PPdc"
        const val TAG_OPEN = "PPdl"
        const val TAG_FIREWALLED = "PPdf"
        const val TAG_INDEX = "PPdi"
        const val TAG_BIO = "PPdb"
        const val TAG_INTERESTS = "PPdt"
        const val TAG_ROOMS = "PPdr"
        const val TAG_REPORTS = "PPds"

        /** LF-14: the key of the member's list of torrents (PP-02); older versions ignore it, as any tag they do not know. */
        const val TAG_TORRENTS = "PPdk"

        /** RS-143: how many files of its public eMule index the member gives; older versions ignore it. */
        const val TAG_ED2K_INDEX = "PPde"

        /** A list key: exactly 64 hexadecimal digits (an ed25519 public key), anything else ignored. */
        val LIST_KEY = Regex("[0-9a-f]{64}")
        const val MAX_BIO = 200
        const val MAX_INTERESTS = 10
        const val MAX_ROOMS = 10
        const val MAX_WORD = 24
        const val MAX_REPORTS = 16
        const val MIN_REPORTERS = 3
        internal val HASH = Regex("[0-9a-f]{32}")
        const val VERSION = 1
        const val MAX_PSEUDO = 40
        const val MAX_MEMBERS = 5000
        const val REPUBLISH = 4 * 3600_000L

        /** A member not seen by a search for this long is forgotten (VF-21). */
        const val KEEP_MS = 7L * 86_400_000L
        private const val RETRY = 30 * 60_000L
        private const val RUNNING_GUARD = 5 * 60_000L
        private const val TAG = "eMule annuaire"

        fun entryOf(c: DirectoryConfig, m: DirectoryMe): KadSearchEntry {
            val e = KadSearchEntry(KadId(m.userHash))
            e.info.add(Tag.tag(Tag.TAG_FILENAME, null, cleanPseudo(c.pseudo).ifEmpty { "Partage P2P" }))
            // Kad nodes want a size: 1, since a profile is not a file.
            e.info.add(Tag.varInt(Tag.TAG_FILESIZE, 1))
            e.info.add(Tag.tag(0.toByte(), TAG_VERSION, VERSION))
            e.info.add(Tag.tag(0.toByte(), TAG_ADDRESS, "${m.host}:${m.port}"))
            if (c.showFileCount) e.info.add(Tag.tag(0.toByte(), TAG_FILES, m.files))
            if (c.showCountry && c.country.length == 2) e.info.add(Tag.tag(0.toByte(), TAG_COUNTRY, c.country.uppercase()))
            if (c.openList) e.info.add(Tag.tag(0.toByte(), TAG_OPEN, 1))
            if (m.firewalled) e.info.add(Tag.tag(0.toByte(), TAG_FIREWALLED, 1))
            if (c.sharedIndex > 0) e.info.add(Tag.tag(0.toByte(), TAG_INDEX, c.sharedIndex))
            cleanText(c.bio, MAX_BIO).takeIf { it.isNotEmpty() }?.let { e.info.add(Tag.tag(0.toByte(), TAG_BIO, it)) }
            words(c.interests, MAX_INTERESTS).takeIf { it.isNotEmpty() }?.let { e.info.add(Tag.tag(0.toByte(), TAG_INTERESTS, it.joinToString(","))) }
            words(c.rooms, MAX_ROOMS).takeIf { it.isNotEmpty() }?.let { e.info.add(Tag.tag(0.toByte(), TAG_ROOMS, it.joinToString(","))) }
            c.reports.filter { HASH.matches(it) }.distinct().take(MAX_REPORTS).takeIf { it.isNotEmpty() }?.let { e.info.add(Tag.tag(0.toByte(), TAG_REPORTS, it.joinToString(","))) }
            c.torrentList.lowercase().takeIf { LIST_KEY.matches(it) }?.let { e.info.add(Tag.tag(0.toByte(), TAG_TORRENTS, it)) }
            if (c.sharedEd2kIndex > 0) e.info.add(Tag.tag(0.toByte(), TAG_ED2K_INDEX, c.sharedEd2kIndex))
            return e
        }

        fun cleanPseudo(s: String): String = s.filter { !it.isISOControl() }.trim().take(MAX_PSEUDO)
        fun cleanText(s: String, max: Int): String = s.filter { !it.isISOControl() || it == '\n' }.trim().take(max)

        /** A room or an interest: lower case, letters, digits and dashes, no commas. */
        fun word(s: String): String = fr.lillite.partage.core.chat.SpamLearner.plain(s).replace(Regex("[^a-z0-9 -]"), "").trim().replace(Regex("\\s+"), "-").take(MAX_WORD)
        fun words(l: List<String>, max: Int): List<String> = l.map(::word).filter { it.length >= 2 }.distinct().take(max)
        internal fun split(s: String?, max: Int) = (s ?: "").split(',').map(::word).filter { it.length >= 2 }.distinct().take(max)

        /**
         * Users reported as spammers by at least [min] different members (CF-19): one member alone
         * cannot get somebody filtered, and a member never counts twice.
         */
        fun reported(members: List<DirectoryEntry>, min: Int = MIN_REPORTERS): Set<String> =
            members.flatMap { m -> m.reports.map { it to m.userHash } }.filter { it.first != it.second }
                .groupBy({ it.first }, { it.second }).filterValues { it.toSet().size >= min }.keys

        /** Profiles among Kad answers; anything else (a file that happens to use the word) is dropped. */
        fun parse(list: List<KadSearchEntry>): List<DirectoryEntry> = list.mapNotNull { e ->
            runCatching {
                var pseudo = ""; var version = 0; var address = ""; var files: Int? = null
                var country: String? = null; var open = false; var firewalled = false; var index = 0
                var bio = ""; var interests = ""; var rooms = ""; var reports = ""; var torrents = ""; var ed2k = 0
                for (t in e.info) when {
                    t.id == Tag.TAG_FILENAME -> pseudo = KadNote.fixUtf8(t.asStringValue() ?: "")
                    t.name() == TAG_VERSION -> version = t.asIntValue()
                    t.name() == TAG_ADDRESS -> address = t.asStringValue() ?: ""
                    t.name() == TAG_FILES -> files = t.asIntValue().coerceAtLeast(0)
                    t.name() == TAG_COUNTRY -> country = (t.asStringValue() ?: "").uppercase().takeIf { it.length == 2 && it.all(Char::isLetter) }
                    t.name() == TAG_OPEN -> open = t.asIntValue() != 0
                    t.name() == TAG_FIREWALLED -> firewalled = t.asIntValue() != 0
                    t.name() == TAG_INDEX -> index = t.asIntValue().coerceAtLeast(0)
                    t.name() == TAG_BIO -> bio = KadNote.fixUtf8(t.asStringValue() ?: "")
                    t.name() == TAG_INTERESTS -> interests = KadNote.fixUtf8(t.asStringValue() ?: "")
                    t.name() == TAG_ROOMS -> rooms = KadNote.fixUtf8(t.asStringValue() ?: "")
                    t.name() == TAG_REPORTS -> reports = t.asStringValue() ?: ""
                    t.name() == TAG_TORRENTS -> torrents = t.asStringValue() ?: ""
                    t.name() == TAG_ED2K_INDEX -> ed2k = t.asIntValue().coerceAtLeast(0)
                }
                if (version < 1) return@runCatching null
                val host = address.substringBeforeLast(':')
                val port = address.substringAfterLast(':', "").toIntOrNull() ?: return@runCatching null
                if (port !in 1..65535 || !isIpv4(host)) return@runCatching null
                DirectoryEntry(
                    userHash = e.kid.toString().lowercase(), pseudo = cleanPseudo(pseudo).ifEmpty { "Partage P2P" },
                    host = host, port = port, fileCount = files, country = country, openList = open, firewalled = firewalled, indexEntries = index,
                    bio = cleanText(bio, MAX_BIO), interests = split(interests, MAX_INTERESTS), rooms = split(rooms, MAX_ROOMS),
                    reports = reports.split(',').map { it.trim().lowercase() }.filter { HASH.matches(it) }.distinct().take(MAX_REPORTS),
                    torrentList = torrents.takeIf { LIST_KEY.matches(it) }.orEmpty(), ed2kEntries = ed2k,
                )
            }.getOrNull()
        }.distinctBy { it.userHash }

        internal fun isIpv4(s: String): Boolean {
            val p = s.split('.')
            return p.size == 4 && p.all { it.toIntOrNull()?.let { n -> n in 0..255 && it == n.toString() } == true } &&
                runCatching { !InetAddress.getByName(s).isAnyLocalAddress }.getOrDefault(false)
        }
    }
}

/** The lines of annuaire.tsv, the directory kept on the phone (VF-21). */
internal object DirectoryLine {
    private fun b64(s: String) = java.util.Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))
    private fun unb64(s: String) = String(java.util.Base64.getDecoder().decode(s), Charsets.UTF_8)

    /** One line of the kept directory (VF-21): free text in Base64, never a tab or a new line. */
    fun encode(e: DirectoryEntry): String = listOf(
        e.userHash, b64(e.pseudo), e.host, e.port.toString(), e.fileCount?.toString().orEmpty(), e.country.orEmpty(),
        if (e.openList) "1" else "0", if (e.firewalled) "1" else "0", e.indexEntries.toString(), b64(e.bio),
        e.interests.joinToString(","), e.rooms.joinToString(","), e.reports.joinToString(","), e.lastSeen.toString(), e.torrentList,
        e.ed2kEntries.toString(),
    ).joinToString("\t")

    fun decode(line: String): DirectoryEntry? = runCatching {
        val p = line.split('\t')
        if (p.size < 14 || !Directory.HASH.matches(p[0])) return null
        val port = p[3].toInt()
        if (port !in 1..65535 || !Directory.isIpv4(p[2])) return null
        DirectoryEntry(
            userHash = p[0], pseudo = Directory.cleanPseudo(unb64(p[1])).ifEmpty { "Partage P2P" }, host = p[2], port = port,
            fileCount = p[4].toIntOrNull(), country = p[5].takeIf { it.length == 2 }, openList = p[6] == "1", firewalled = p[7] == "1",
            indexEntries = p[8].toIntOrNull()?.coerceAtLeast(0) ?: 0, bio = Directory.cleanText(unb64(p[9]), Directory.MAX_BIO),
            interests = Directory.split(p[10], Directory.MAX_INTERESTS), rooms = Directory.split(p[11], Directory.MAX_ROOMS),
            reports = p[12].split(',').filter { Directory.HASH.matches(it) }.take(Directory.MAX_REPORTS), lastSeen = p[13].toLong(),
            // LF-14: a field added later; the lines kept by an older version have 14
            torrentList = p.getOrNull(14)?.takeIf { Directory.LIST_KEY.matches(it) }.orEmpty(),
            // RS-143: added later still; older lines have 15 fields
            ed2kEntries = p.getOrNull(15)?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
        )
    }.getOrNull()
}
