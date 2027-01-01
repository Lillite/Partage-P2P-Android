package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import org.dkf.jed2k.ClientExtension
import org.dkf.jed2k.PeerConnection

/** Anti-leecher settings (ED-58), Réglages › eMule › Sécurité. */
data class AntiLeechConfig(
    val enabled: Boolean = true,
    /** Hours a detected leecher stays banned. */
    val banHours: Int = 2,
    /** Extra words of nicknames and mods to ban (the user's list, or one fetched from a URL). */
    val extraNames: List<String> = emptyList(),
    /** Ban clients whose secure identity contradicts the key we know (credit theft). */
    val creditThieves: Boolean = true,
    /**
     * Refuse upload to clients asking for a slot again and again (eMule asks every 29 minutes).
     * Like every anti-leecher rule, it never stops a download from them.
     */
    val aggressive: Boolean = true,
    /** Anti-Nick-Thief (StulleMule): someone else uses our own (custom) nickname. */
    val nickThief: Boolean = true,
    /** Fake mods: control characters in the name or mod, or a mod string that changes between connections. */
    val fakeMods: Boolean = true,
    /** Anti-XS: more source exchange requests than eMule ever sends. */
    val sxAbuse: Boolean = true,
    /**
     * The strict lists of the SDC DLP (SdcDlp): several hundred leecher mods and nicknames. Off by
     * default: they also catch some mods other communities find normal.
     */
    val sdcLists: Boolean = false,
)

/**
 * Detection of leechers, as the DLP of eMule mods does it: known leecher mods and nicknames,
 * impossible user hashes, a client name that lies about its software, stolen credits, and
 * clients that hammer us with slot requests. A hit is a timed ban (Bans), with its reason.
 */
class AntiLeech(
    private val bans: Bans,
    private val identity: (String) -> IdentState?,
    private val now: () -> Long = System::currentTimeMillis,
) : ClientExtension {
    @Volatile var config = AntiLeechConfig()

    /** Bans by reason this session, for the statistics. */
    val caught = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private val asks = HashMap<String, ArrayDeque<Long>>()

    /** Our nickname (Anti-Nick-Thief). */
    @Volatile var myNick: () -> String = { "" }
    /** Anti-Friend-Ban and Anti-Uploader-Ban: friends and clients that send us data are never banned. */
    @Volatile var exempt: (String) -> Boolean = { false }
    /** Mod string seen for each user this session (mod changers). */
    private val mods = HashMap<String, String>()

    override fun onHelloDone(c: PeerConnection) {
        val reason = verdict(c) ?: extraVerdict(c) ?: return
        punish(c, reason)
    }

    private fun extraVerdict(c: PeerConnection): String? {
        val cfg = config
        if (!cfg.enabled) return null
        val nick = c.remoteName().orEmpty()
        val mod = c.remote().modVersion.orEmpty()
        if (cfg.fakeMods) {
            if ((nick + mod).any { it.isISOControl() }) return "mod falsifié (caractères de contrôle)"
            val u = user(c)
            val before = synchronized(mods) {
                if (mods.size > 10_000) mods.clear()
                mods.put(u, mod)
            }
            if (before != null && before != mod && before.isNotEmpty() && mod.isNotEmpty()) return "change de mod à chaque connexion (« $before » puis « $mod »)"
        }
        if (cfg.sdcLists) SdcDlp.judge(nick, mod, c.software().orEmpty())?.let { return it }
        if (cfg.nickThief) {
            val mine = myNick().trim()
            if (mine.length >= 4 && !mine.equals(DEFAULT_NICK, ignoreCase = true) && nick.trim().equals(mine, ignoreCase = true)) {
                return "vole ton pseudo « $mine »"
            }
        }
        return null
    }

    private val sxAbuses = HashMap<String, Int>()
    /** For each user and file, the connection its last early request came on (identity hash); oldest forgotten first. */
    private val sxEarlyOn = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > SX_TRACKED
    }
    /** For each user, when its early requests on a new connection were let pass (the last hour). */
    private val sxPasses = object : LinkedHashMap<String, ArrayDeque<Long>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ArrayDeque<Long>>?) = size > SX_TRACKED
    }

    /**
     * Anti-XS: jed2k already ignores a source exchange request that comes before eMule's
     * 40 minutes; one that comes within 10 minutes counts here, and a client doing it again
     * and again is a leecher (its upload stops, never our download from it). [file] is the
     * file it asked about (MD4 hex).
     */
    fun sxAbuse(c: PeerConnection, file: String) {
        if (!config.enabled || !config.sxAbuse) return
        val n = sxEarly(user(c), file, System.identityHashCode(c)) ?: return
        if (n >= SX_ABUSES) punish(c, "abus de l'échange de sources ($n demandes trop tôt)")
    }

    /**
     * Ticket #289: a client that comes back on a new connection (it restarted, its network
     * changed, its slot was cut) asks for the sources of a file at once, as eMule and aMule do
     * at each start. That first early request of a connection is no abuse: only the next ones
     * for the same file on the same [connection] count. A client that would open a new
     * connection for each request gets [SX_PASSES] such passes an hour, the next ones count.
     * Returns the user's count so far, or null when this request is not counted.
     */
    internal fun sxEarly(user: String, file: String, connection: Int): Int? = synchronized(sxAbuses) {
        if (sxAbuses.size > SX_TRACKED) sxAbuses.clear()
        val t = now()
        if (sxEarlyOn.put("$user/$file", connection) != connection) {
            val passes = sxPasses.getOrPut(user) { ArrayDeque() }
            while (passes.isNotEmpty() && t - passes.first() > SX_PASS_WINDOW) passes.removeFirst()
            if (passes.size < SX_PASSES) {
                passes.addLast(t)
                return null
            }
        }
        sxAbuses.merge(user, 1, Int::plus)!!
    }

    /** Called for each slot request; true when the client gets no upload (banned, now or before). */
    fun onSlotRequest(c: PeerConnection): Boolean {
        val cfg = config
        if (!cfg.enabled) return false
        val u = user(c)
        if (bans.find(u, c.socketAddress()?.address?.hostAddress, forUpload = true) != null) return true
        if (cfg.creditThieves && identity(u) == IdentState.BAD_GUY) { punish(c, "vol de crédits (clé d'identité usurpée)"); return true }
        if (!cfg.aggressive) return false
        val t = now()
        val q = synchronized(asks) {
            if (asks.size > 5_000) asks.clear()
            asks.getOrPut(u) { ArrayDeque() }.also { d -> d.addLast(t); while (d.isNotEmpty() && t - d.first() > AGGRESSIVE_WINDOW) d.removeFirst() }.size
        }
        if (q > AGGRESSIVE_ASKS) { punish(c, "demandes de slot trop rapprochées ($q en 10 min)"); return true }
        return false
    }

    /**
     * [user] (hex hash) got an upload slot: its earlier asks were answered, so they no longer
     * count against it. A client whose slot is cut (by its own fault, a crash, a stalled
     * connection) comes back at once, which is no sign of a leecher.
     */
    fun served(user: String) { synchronized(asks) { asks.remove(user.lowercase()) } }

    /** Why [c] is a leecher, or null. */
    fun verdict(c: PeerConnection): String? {
        val cfg = config
        if (!cfg.enabled) return null
        val nick = c.remoteName().orEmpty()
        val mod = c.remote().modVersion.orEmpty()
        return judge(nick, mod, c.remote().userHash.getValue(), c.software().orEmpty(), cfg.extraNames)
    }

    private fun punish(c: PeerConnection, reason: String) {
        val u = user(c)
        val ip = c.socketAddress()?.address?.hostAddress
        val name = c.remoteName()?.takeIf { it.isNotBlank() } ?: ip ?: u
        if (bans.find(u, ip, forUpload = true) != null) return
        if (exempt(u)) {
            Journal.i("eMule sécurité", "${Journal.hidden(name)} ressemble à un leecher ($reason) mais c'est un ami ou il t'envoie des données : pas de ban")
            return
        }
        // Upload refused only: we keep downloading from it (leecher mods often share rare files).
        bans.ban(u, ip, name, "anti-leecher : $reason", config.banHours.coerceAtLeast(1) * 3_600_000L, uploadOnly = true)
        caught.merge(reason.substringBefore(" ("), 1, Int::plus)
        Journal.i("eMule sécurité", "Leecher : plus d'envoi pendant ${config.banHours} h à ${Journal.hidden(name)} ($reason) ; on peut toujours télécharger chez lui")
        // The connection stays open when it serves one of our downloads.
        if (c.downloadTransfer() == null) runCatching { c.closeUpload() }
    }

    private fun user(c: PeerConnection) = c.remote().userHash.getValue().joinToString("") { "%02x".format(it) }

    companion object {
        private const val AGGRESSIVE_WINDOW = 10 * 60_000L
        private const val AGGRESSIVE_ASKS = 5
        private const val SX_ABUSES = 5
        /** Early source requests let pass an hour, one per new connection (a restart, a new network). */
        internal const val SX_PASSES = 10
        private const val SX_PASS_WINDOW = 60 * 60_000L
        private const val SX_TRACKED = 10_000
        const val DEFAULT_NICK = "Partage P2P"

        /**
         * Leecher mods and nicknames the DLP lists have carried for years (lower case, matched as
         * parts of the nickname or mod string).
         */
        val BAD_NAMES = listOf(
            "darkmule", "freeza", "applejuice", "speedmule", "bionicmule", "blackrat", "zambor",
            "egomule", "hardmule", "leechmule", "sharethief", "eplus", "lsd", "dm-", "e+",
        )
        /** Words matched only as whole mod names (too short or too common inside nicknames). */
        private val BAD_MODS = setOf("lsd", "e+", "dm-")

        /** The rules, without a connection: [hash] is the 16-byte user hash. */
        fun judge(nick: String, mod: String, hash: ByteArray, software: String, extra: List<String> = emptyList()): String? {
            if (hash.size == 16 && (hash.all { it == hash[0] })) return "empreinte d'utilisateur impossible"
            val n = nick.lowercase()
            val m = mod.lowercase().trim()
            val names = BAD_NAMES + extra.map { it.lowercase().trim() }.filter { it.length >= 2 }
            for (w in names) {
                val inMod = m.isNotEmpty() && (if (w in BAD_MODS) m == w || m.startsWith("$w ") || m.startsWith("$w.") else m.contains(w))
                val inNick = w !in BAD_MODS && w.length >= 4 && n.contains(w)
                if (inMod) return "mod de leecher « $mod »"
                if (inNick) return "pseudo de leecher « $nick »"
            }
            // eMule and aMule mark their hashes (bytes 5 and 14): a client calling itself eMule without them lies
            val marked = hash.size == 16 && hash[5].toInt() == 14 && hash[14].toInt() == 111
            if (!marked && (n.contains("emule") || software.startsWith("eMule")) && m.isEmpty() && nick.contains("http://emule-project.net")) {
                return "faux client eMule"
            }
            return null
        }
    }
}
