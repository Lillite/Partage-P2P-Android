package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** SV-30: what the user wants of the TCP login to one server. The ordinal is saved (server.met): append only. */
enum class ServerLinkChoice(private val labelKey: String) {
    /** The app picks it, or not, within the number of servers of the settings. */
    AUTO("ed2k.serverLink.automatique"),

    /** Kept logged in beside the primary one, whatever that number (SV-31). */
    ALWAYS("ed2k.serverLink.toujours"),

    /** Neither logged in to nor asked anything (SV-32). */
    NEVER("ed2k.serverLink.jamais"),
    ;

    val label: String get() = Texts.get(labelKey)
}

/** SV-37: why a server is left alone. The name is saved. */
enum class RefusalKind(private val labelKey: String) {
    /** Nothing came back, or the connection could not be made: dead, full or closed to us. */
    SILENT("ed2k.serverRests.muet"),

    /** It took the connection and closed it before giving an ID. */
    REFUSED("ed2k.serverRests.refuse"),

    /** It closed the link shortly after the login. */
    CUT("ed2k.serverRests.coupe"),

    /** It said that we are banned. */
    BANNED("ed2k.serverRests.banni"),
    ;

    val label: String get() = Texts.get(labelKey)
}

/** SV-38: a server left alone, until [until] (ms), or until the user says so when [stopped]. */
data class ServerRest(
    val id: String,
    val refusals: Int,
    val until: Long,
    val kind: RefusalKind,
    /** What the server said, in its own words; empty when it gave no reason. */
    val said: String = "",
    /** Among [refusals], those that came from the server for sure, while the network worked. */
    val sure: Int = 0,
) {
    /** The app no longer tries by itself: it was told no too often, or told that we are banned. */
    val stopped: Boolean
        get() = kind == RefusalKind.BANNED || sure >= ServerRests.MAX_REFUSALS

    /** It only gave no answer, and never said no: worth a try when no other server is left. */
    val silent: Boolean get() = kind == RefusalKind.SILENT && sure == 0

    fun resting(t: Long): Boolean = stopped || t < until
}

/**
 * SV-37: the servers that refused us and how long each is left alone, longer after each refusal in a
 * row, so that the app never insists (a server that is asked again and again ends up banning us). Kept
 * in [file]: a restart of the app is no reason to ask again.
 */
internal class ServerRests(private val file: File?) {
    private val rests = ConcurrentHashMap<String, ServerRest>()

    @Volatile private var loaded = false

    @Volatile private var dirty = false

    fun all(): List<ServerRest> = read().values.toList()

    operator fun get(id: String): ServerRest? = read()[id]

    fun resting(id: String, t: Long): Boolean = get(id)?.resting(t) == true

    fun refused(id: String, kind: RefusalKind, t: Long, said: String = "", sure: Boolean = kind != RefusalKind.SILENT): ServerRest {
        // a refusal of long ago says nothing any more
        val old = get(id)?.takeIf { it.stopped || t < it.until + LADDER.last() }
        if (old?.stopped == true) return old
        val n = (old?.refusals ?: 0) + 1
        val certain = (old?.sure ?: 0) + if (sure) 1 else 0
        // what was already proven against it is not made lighter by a doubtful refusal
        val last = when {
            certain > 0 || kind == RefusalKind.SILENT -> LADDER.lastIndex
            n > UNSURE_MANY -> UNSURE_STEP + 1
            else -> UNSURE_STEP
        }
        val rest = ServerRest(id, n, t + LADDER[(n - 1).coerceAtMost(last)], kind, clean(said).ifEmpty { old?.said.orEmpty() }, certain)
        rests[id] = rest
        dirty = true
        return rest
    }

    /** The phone is on another network: what may have been the fault of the old one is forgotten. */
    fun networkChanged() { if (read().values.removeIf { it.sure == 0 && !it.stopped }) dirty = true }

    /** It took us in and kept us, or the user wants to try again. */
    fun clear(id: String) { if (read().remove(id) != null) dirty = true }

    fun save() {
        if (!dirty) return
        dirty = false
        runCatching {
            file?.writeTextAtomically(rests.values.sortedBy { it.id }.joinToString("") { listOf(it.id, it.refusals, it.until, it.kind.name, it.said, it.sure).joinToString("\t", postfix = "\n") })
        }.onFailure { Journal.w("eMule serveur", "Serveurs au repos non mémorisés : ${it.message}") }
    }

    private fun read(): ConcurrentHashMap<String, ServerRest> {
        if (loaded) return rests
        synchronized(this) {
            if (loaded) return rests
            val soonest = System.currentTimeMillis() + LADDER.last()
            runCatching { file?.takeIf { it.isFile }?.readLines().orEmpty() }.getOrDefault(emptyList()).take(MAX_KEPT).forEach { l ->
                val p = l.split('\t')
                val kind = RefusalKind.entries.firstOrNull { it.name == p.getOrNull(3) } ?: return@forEach
                val n = p[1].toIntOrNull()?.coerceIn(1, 1000) ?: return@forEach
                // a clock moved back must not leave a server alone for years
                val until = p[2].toLongOrNull()?.coerceAtMost(soonest) ?: return@forEach
                rests.putIfAbsent(p[0], ServerRest(p[0], n, until, kind, p.getOrElse(4) { "" }, p.getOrNull(5)?.toIntOrNull()?.coerceIn(0, 1000) ?: 0))
            }
            loaded = true
        }
        return rests
    }

    companion object {
        /** Refusals in a row after which the app stops trying by itself. */
        const val MAX_REFUSALS = 5

        /** A refusal that may be the network's (a hotel Wi-Fi that answers for everybody) rests 30 minutes at most... */
        private const val UNSURE_STEP = 1

        /** ... and 2 hours after that many in a row: the network would have changed by then. */
        private const val UNSURE_MANY = 6
        private const val MAX_KEPT = 2_000
        private val LADDER = longArrayOf(2 * 60_000L, 30 * 60_000L, 2 * 3_600_000L, 24 * 3_600_000L)

        /** "You are banned", "your IP has been blacklisted"; never a rule such as "spammers will be banned". */
        private const val OUT = """(banned|blacklisted|black-listed|blocked)\b"""
        private const val MINE = """(you|your\s+(ip|address|ip\s+address|client|account))(\s+\(?[\d.:]+\)?)?\s+(are|is|were|was|(have|has)\s+been)"""
        private const val MIEN = """\b(vous\s+(êtes|avez\s+été)|votre\s+(ip|adresse(\s+ip)?)\s+(est|a\s+été))"""
        private val BANNED = Regex(
            """\b($MINE|you['’]re|you['’]ve\s+been)\s+((?!not\b|never\b)\w+\s+)?$OUT|^\W*(error\W*)?ip\s+$OUT""" +
                """|$MIEN\s+((?!pas\b|jamais\b)\w+\s+)?(bannie?|bloquée?|blacklistée?)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val CONDITION = Regex("""\b(if|when|unless|once|until|si|quand|lorsque)\b[^.!?\n]*$""", RegexOption.IGNORE_CASE)
        private val REFUSAL = Regex("""^\s*error\b|\b(too\s+many|is\s+full|refused|rejected|not\s+allowed|denied|trop\s+de|complet|refusée?)\b""", RegexOption.IGNORE_CASE)

        /** The server says that we are banned now (not a rule: "if you are banned, write to us"). */
        fun saysBanned(text: String): Boolean =
            BANNED.findAll(text).any { !CONDITION.containsMatchIn(text.substring(0, it.range.first)) }

        /** A message that explains a refusal (a welcome text does not). */
        fun explains(text: String): Boolean = saysBanned(text) || REFUSAL.containsMatchIn(text)

        private fun clean(said: String) = said.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().take(300)
    }
}
