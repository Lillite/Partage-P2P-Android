package fr.lillite.partage.ui

import fr.lillite.partage.core.Format
import fr.lillite.partage.ed2k.SafetyVerdict
import fr.lillite.partage.ed2k.ServerEntry
import fr.lillite.partage.ed2k.ServerLinkChoice
import fr.lillite.partage.ed2k.ServerList
import fr.lillite.partage.ed2k.ServerSafety

/** SV-19: the columns of the server table, in order, with their width (dp) and kind. */
enum class ServerColumn(val title: String, val width: Int, val numeric: Boolean = false) {
    TRUST("Confiance", 120),
    NAME("Nom", 200),
    ADDRESS("Adresse", 170),
    USERS("Utilisateurs", 104, true),
    MAX_USERS("Maximum", 96, true),
    LOW_ID("ID basses", 96, true),
    FILES("Fichiers", 112, true),
    FILES_PER_USER("Fichiers par util.", 120, true),
    LIMITS("Limites douce / dure", 150),
    PING("Ping", 76, true),
    VERSION("Version", 170),
    OBFUSCATION("Obfuscation", 104),
    LARGE_FILES("Plus de 4 Gio", 104),
    IPV6("IPv6", 80),
    PRIORITY("Priorité", 92),
    STATIC("Statique", 84),
    ORIGIN("Origine", 200),
    FAILS("Échecs", 76, true),
    LAST_SEEN("Dernière réponse", 150, true),
    LINK("Connexion", 110),
    USE("Utilisation", 110),
}

/** SV-23: the trust filter chips. */
enum class TrustFilter(val label: String, val level: ServerSafety?) {
    ALL("Tous", null), SAFE("Sûrs", ServerSafety.SAFE), CHECKING("En vérification", ServerSafety.CHECKING), RISKY("Moins sûrs", ServerSafety.RISKY),
}

/** One line of the table: the server, its level and how it is used now ("principal", "secondaire"…). */
data class ServerRow(val entry: ServerEntry, val safety: SafetyVerdict, val use: String? = null, val resting: Boolean = false)

/** SV-22: what the totals line shows. */
data class ServerTotals(val servers: Int, val users: Long, val files: Long, val safe: Int, val checking: Int, val risky: Int)

/** SV-19 to SV-24: the server table, without Compose (tested on the JVM). */
object ServerTableModel {
    /** SV-30: the servers the user always wants first, those they never want last. */
    private val LINK_ORDER = listOf(ServerLinkChoice.ALWAYS, ServerLinkChoice.AUTO, ServerLinkChoice.NEVER)

    /** Files per user, or null when unknown. */
    fun filesPerUser(e: ServerEntry): Long? = if (e.users > 0 && e.files > 0) e.files / e.users else null

    private fun yes(b: Boolean) = if (b) "oui" else "non"

    /** The text of a cell; [flag] is the country flag of the address, [date] formats a Unix time (s). */
    @Suppress("CyclomaticComplexMethod") // one branch per column, nothing else
    fun cell(c: ServerColumn, r: ServerRow, flag: String = "", date: (Long) -> String = { it.toString() }): String {
        val e = r.entry
        val checked = e.lastSeen > 0
        return when (c) {
            ServerColumn.TRUST -> r.safety.level.label
            ServerColumn.NAME -> flag + e.name
            ServerColumn.ADDRESS -> e.id
            ServerColumn.USERS -> if (e.users > 0) Format.count(e.users) else "—"
            ServerColumn.MAX_USERS -> if (e.maxUsers > 0) Format.count(e.maxUsers) else "—"
            ServerColumn.LOW_ID -> if (e.lowIdUsers > 0) Format.count(e.lowIdUsers) else "—"
            ServerColumn.FILES -> if (e.files > 0) Format.count(e.files) else "—"
            ServerColumn.FILES_PER_USER -> filesPerUser(e)?.let { Format.count(it) } ?: "—"
            ServerColumn.LIMITS -> if (e.softFiles > 0 || e.hardFiles > 0) "${Format.count(e.softFiles)} / ${Format.count(e.hardFiles)}" else "—"
            ServerColumn.PING -> if (e.pingMs > 0) "${e.pingMs} ms" else "—"
            ServerColumn.VERSION -> e.version.ifEmpty { "—" }
            ServerColumn.OBFUSCATION -> if (checked || e.supportsObfuscation) yes(e.supportsObfuscation) else "—"
            ServerColumn.LARGE_FILES -> if (checked) yes(e.udpFlags and ServerEntry.UDP_FLAG_LARGEFILES != 0L) else "—"
            ServerColumn.IPV6 -> if (e.ipv6Only) "seule" else if (e.ipv6.isNotEmpty()) "oui" else "—"
            ServerColumn.PRIORITY -> e.priority.label
            ServerColumn.STATIC -> yes(e.static)
            ServerColumn.ORIGIN -> e.origin.label
            ServerColumn.FAILS -> e.fails.toString()
            ServerColumn.LAST_SEEN -> if (checked) date(e.lastSeen) else "jamais"
            ServerColumn.LINK -> e.link.label
            ServerColumn.USE -> r.use ?: if (r.resting) "au repos" else if (e.forced) "forcé" else "—"
        }
    }

    private fun trustRank(l: ServerSafety) = when (l) { ServerSafety.SAFE -> 0; ServerSafety.CHECKING -> 1; ServerSafety.RISKY -> 2 }

    /** SV-20: the ascending order of a column; unknown figures always go last. */
    @Suppress("CyclomaticComplexMethod") // one branch per column, nothing else
    fun comparator(c: ServerColumn): Comparator<ServerRow> {
        fun num(f: (ServerEntry) -> Long?): Comparator<ServerRow> = compareBy { f(it.entry)?.takeIf { v -> v > 0 } ?: Long.MAX_VALUE }
        val byName = compareBy<ServerRow> { it.entry.name.lowercase() }
        val c0: Comparator<ServerRow> = when (c) {
            ServerColumn.TRUST -> compareBy { trustRank(it.safety.level) }
            ServerColumn.NAME -> byName
            ServerColumn.ADDRESS -> compareBy { it.entry.id }
            ServerColumn.USERS -> num { it.users }
            ServerColumn.MAX_USERS -> num { it.maxUsers }
            ServerColumn.LOW_ID -> num { it.lowIdUsers }
            ServerColumn.FILES -> num { it.files }
            ServerColumn.FILES_PER_USER -> num { filesPerUser(it) }
            ServerColumn.LIMITS -> num { it.hardFiles }
            ServerColumn.PING -> num { it.pingMs }
            ServerColumn.VERSION -> compareBy { it.entry.version.ifEmpty { "￿" }.lowercase() }
            ServerColumn.OBFUSCATION -> compareBy { if (it.entry.supportsObfuscation) 0 else 1 }
            ServerColumn.LARGE_FILES -> compareBy { if (it.entry.udpFlags and ServerEntry.UDP_FLAG_LARGEFILES != 0L) 0 else 1 }
            ServerColumn.IPV6 -> compareBy { if (it.entry.ipv6.isNotEmpty() || it.entry.ipv6Only) 0 else 1 }
            ServerColumn.PRIORITY -> compareBy { ServerList.prioRank(it.entry.priority) }
            ServerColumn.STATIC -> compareBy { if (it.entry.static) 0 else 1 }
            ServerColumn.ORIGIN -> compareBy { it.entry.origin.label }
            ServerColumn.FAILS -> compareBy { it.entry.fails }
            ServerColumn.LAST_SEEN -> compareBy { if (it.entry.lastSeen > 0) -it.entry.lastSeen else Long.MAX_VALUE }
            ServerColumn.LINK -> compareBy { LINK_ORDER.indexOf(it.entry.link) }
            ServerColumn.USE -> compareBy { if (it.use != null) 0 else if (it.entry.forced) 1 else if (it.resting) 3 else 2 }
        }
        return c0.then(byName)
    }

    /** Numbers are first sorted from the biggest, words from A. */
    fun defaultDescending(c: ServerColumn): Boolean = c.numeric && c != ServerColumn.PING && c != ServerColumn.FAILS && c != ServerColumn.LAST_SEEN

    /** What the table shows: text and trust filters, less safe servers or not, sort. */
    data class Query(
        val text: String = "",
        val trust: TrustFilter = TrustFilter.ALL,
        val showRisky: Boolean = true,
        val sort: ServerColumn = ServerColumn.USERS,
        val descending: Boolean = true,
    )

    /**
     * SV-20, SV-23, SV-24: the rows shown. [Query.descending] reverses the known values only:
     * unknown figures ("—") stay last both ways.
     */
    fun arrange(rows: List<ServerRow>, q: Query): List<ServerRow> {
        val text = q.text
        val trust = q.trust
        val showRisky = q.showRisky
        val sort = q.sort
        val kept = rows.filter { r ->
            (showRisky || r.safety.level != ServerSafety.RISKY || r.use != null) &&
                (trust.level == null || r.safety.level == trust.level) &&
                (text.isBlank() || r.entry.name.contains(text, true) || r.entry.id.contains(text, true) || r.entry.description.contains(text, true))
        }
        val asc = comparator(sort)
        if (!q.descending) return kept.sortedWith(asc)
        val (known, unknown) = kept.partition { known(sort, it.entry) }
        return known.sortedWith(asc.reversed()) + unknown.sortedWith(asc)
    }

    private fun known(c: ServerColumn, e: ServerEntry): Boolean = when (c) {
        ServerColumn.USERS -> e.users > 0
        ServerColumn.MAX_USERS -> e.maxUsers > 0
        ServerColumn.LOW_ID -> e.lowIdUsers > 0
        ServerColumn.FILES -> e.files > 0
        ServerColumn.FILES_PER_USER -> filesPerUser(e) != null
        ServerColumn.LIMITS -> e.hardFiles > 0
        ServerColumn.PING -> e.pingMs > 0
        ServerColumn.VERSION -> e.version.isNotEmpty()
        ServerColumn.LAST_SEEN -> e.lastSeen > 0
        else -> true
    }

    /** SV-22: totals of the rows shown. */
    fun totals(rows: List<ServerRow>) = ServerTotals(
        servers = rows.size,
        users = rows.sumOf { it.entry.users },
        files = rows.sumOf { it.entry.files },
        safe = rows.count { it.safety.level == ServerSafety.SAFE },
        checking = rows.count { it.safety.level == ServerSafety.CHECKING },
        risky = rows.count { it.safety.level == ServerSafety.RISKY },
    )

    /** SV-22: the totals line, as shown and read by TalkBack. */
    fun totalsText(t: ServerTotals): String =
        "${t.servers} serveurs · ${Format.count(t.users)} utilisateurs · ${Format.count(t.files)} fichiers · " +
            "${t.safe} sûrs · ${t.checking} en vérification · ${t.risky} moins sûrs"

    /** SV-12: what a less safe server may do, shown before connecting to it. */
    const val RISKS = "Un serveur moins sûr peut noter ton adresse IP et tout ce que tu cherches, " +
        "renvoyer de faux résultats (virus, fichiers piégés ou protégés sous le nom cherché) et se faire passer pour un autre serveur."

    /** SV-24: the permanent warning above the list when less safe servers are shown. */
    const val WARNING = "Les serveurs « Moins sûrs » sont montrés pour information et ne sont jamais utilisés seuls. " +
        "Si tu t'y connectes, c'est à tes risques et périls."
}
