package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.readUpTo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

/** Rules for the automatic upkeep of the list, all set in Réglages › eMule › Serveurs. */
data class ServerListRules(
    /** A server that failed this many times in a row is removed (static ones never are). */
    val maxFails: Int = 3,
    /** Adds the servers that the connected server announces. */
    val addFromServers: Boolean = true,
    /** Adds servers announced by other clients (eMule's "from clients"). */
    val addFromClients: Boolean = false,
    /** SV-15: our shared files are never published on a less safe server. */
    val protectSharesOnRisky: Boolean = true,
    /** SV-16: less safe servers are asked for their status too (it gives them our address). */
    val statusOfRisky: Boolean = false,
)

/**
 * The user's eD2k server list: the bundled list merged with what the user, links,
 * directories and servers add; kept in a server.met file that eMule and aMule read too.
 */
class ServerList(
    private val file: File,
    private val bundled: () -> List<ServerEntry>,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val _servers = MutableStateFlow<List<ServerEntry>>(emptyList())
    val servers: StateFlow<List<ServerEntry>> = _servers.asStateFlow()
    @Volatile var rules = ServerListRules()
    /** Servers the user blocks (by name or address) or the IP filter refuses: never added. */
    @Volatile var blocked: (ServerEntry) -> Boolean = { false }
        set(value) {
            field = value
            // Already listed ones go too, except those the user marked static.
            val gone = _servers.value.filter { !it.static && value(it) }
            if (gone.isNotEmpty()) removeAll(gone.map { it.id }.toSet())
        }
    /** The IP filter, for servers given by address (eMule's "filter servers too"). */
    @Volatile var ipBlocked: (InetAddress) -> Boolean = { false }

    /** Whether the IP filter blocks [e]'s address (eMule's "filter servers too"). */
    fun ipFiltered(e: ServerEntry): Boolean =
        e.host.all { it.isDigit() || it == '.' } && runCatching { ipBlocked(InetAddress.getByName(e.host)) }.getOrDefault(false)
    @Volatile private var dirty = false

    @Volatile private var loaded = false

    /** Loads the list once; every change calls it, so the order of calls never matters. */
    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) { if (!loaded) load() }
    }

    @Synchronized fun load() {
        loaded = true
        val saved = runCatching { if (file.isFile) ServerMet.read(file.readBytes(), ServerOrigin.DIRECTORY) else null }
            .onFailure {
                Journal.w(TAG, "Liste de serveurs illisible, gardée à côté, liste de l'appli reprise : ${it.message}")
                fr.lillite.partage.core.security.PrivateStore.keepCopy(file)
            }
            .getOrNull()
        // Saved entries keep their own origin in memory only; what came from the app stays marked so.
        val app = bundled()
        val appIds = app.map { it.id }.toSet()
        // Saved servers that the exclusion list refuses stay, shown as less safe (SV-7).
        val base = saved?.map { if (it.id in appIds) it.copy(origin = ServerOrigin.BUNDLED) else it }
        _servers.value = sorted(base ?: app)
        // New servers of an app update are added to an existing list.
        if (base != null) merge(app, ServerOrigin.BUNDLED)
        // The known less safe servers, shown and never used on their own (SV-8), except those the user removed.
        val gone = removedRisky()
        merge(RiskyServers.servers().filter { it.id !in gone }, ServerOrigin.RISKY)
        dirty = base == null
        save()
    }

    /**
     * AE-9: puts the app's own servers back (those pruned as dead during this run come back with
     * no failure counted), for when no server is left to dial. Returns the number put back.
     */
    fun restoreBundled(): Int = merge(bundled().map { it.copy(fails = 0) }, ServerOrigin.BUNDLED)

    /**
     * AE-9: asked when no server is left to dial, to read the directories again at once (the
     * app sets it; the 6-hour pace of the usual update does not apply to this rescue). Returns
     * whether a reading was started (false when the user turned list updates off).
     */
    @Volatile var rereadDirectories: (() -> Boolean)? = null

    /** Writes the list if it changed; atomic, so a crash never leaves half a file. */
    fun save() {
        if (!dirty) return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeBytesAtomically(ServerMet.write(_servers.value))
            dirty = false
        }.onFailure { Journal.w(TAG, "Liste de serveurs non sauvegardée : ${it.message}") }
    }

    /**
     * Adds what is new and refreshes what is known. The user's own choices on a known
     * server (priority, static, name they gave) are kept. Returns the number added.
     */
    fun merge(entries: List<ServerEntry>, origin: ServerOrigin): Int {
        ensureLoaded()
        var added = 0
        _servers.update { list ->
            val byId = LinkedHashMap<String, ServerEntry>().apply { list.forEach { put(it.id, it) } }
            for (raw in entries) {
                val e = withValidIpv6(raw)
                if (!acceptable(e, origin)) continue
                val old = byId[e.id]
                if (old == null) {
                    // a list, whoever wrote it, never brings choices the user did not make here
                    byId[e.id] = e.copy(
                        origin = origin, static = e.static && origin == ServerOrigin.USER, forced = false, link = ServerLinkChoice.AUTO,
                    )
                    added++
                } else if (origin != ServerOrigin.SERVER && origin != ServerOrigin.CLIENT && origin != ServerOrigin.RISKY) {
                    // A main list vouches for a server learnt elsewhere: it leaves quarantine.
                    val trustedNow = old.origin in ServerTrust.QUARANTINED && origin !in ServerTrust.QUARANTINED
                    // A directory knows the name and figures better than an old file; never the user's choices.
                    byId[e.id] = old.copy(
                        name = if (old.origin == ServerOrigin.USER) old.name else e.name.ifEmpty { old.name },
                        description = e.description.ifEmpty { old.description },
                        users = if (e.users > 0) e.users else old.users,
                        files = if (e.files > 0) e.files else old.files,
                        maxUsers = maxOf(old.maxUsers, e.maxUsers),
                        version = e.version.ifEmpty { old.version },
                        udpFlags = if (e.udpFlags != 0L) e.udpFlags else old.udpFlags,
                        ipv6 = old.ipv6.ifEmpty { e.ipv6 },
                        origin = if (trustedNow) origin else old.origin,
                    )
                }
            }
            sorted(byId.values.toList())
        }
        if (added > 0 || entries.isNotEmpty()) dirty = true
        if (added > 0) Journal.i(TAG, "$added serveur(s) ajouté(s) (${origin.label})")
        return added
    }

    fun add(e: ServerEntry): Boolean = merge(listOf(e.copy(origin = ServerOrigin.USER)), ServerOrigin.USER) > 0

    fun remove(id: String) = removeAll(setOf(id))

    fun removeAll(ids: Set<String>) {
        // A catalogue server the user removes stays removed (it is merged again at each start).
        val risky = ids.filter { RiskyServers.isListed(it) }
        if (risky.isNotEmpty()) rememberRemovedRisky(risky)
        edit { list -> list.filterNot { it.id in ids } }
    }

    /** Catalogue servers the user removed (one id per line, next to server.met). */
    private val removedRiskyFile: File get() = File(file.parentFile ?: File("."), "serveurs-moins-surs-retires.txt")

    private fun removedRisky(): Set<String> =
        runCatching { if (removedRiskyFile.isFile) removedRiskyFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet() else emptySet() }
            .getOrDefault(emptySet())

    private fun rememberRemovedRisky(ids: List<String>) {
        runCatching {
            removedRiskyFile.parentFile?.mkdirs()
            removedRiskyFile.writeTextAtomically((removedRisky() + ids).sorted().joinToString("\n", postfix = "\n"))
        }.onFailure { Journal.w(TAG, "Serveurs retirés non mémorisés : ${it.message}") }
    }

    fun setPriority(id: String, p: ServerPriority) = change(id) { it.copy(priority = p) }

    fun setStatic(id: String, static: Boolean) = change(id) { it.copy(static = static) }

    fun rename(id: String, name: String) = change(id) { it.copy(name = name.trim().take(120).ifEmpty { it.name }) }

    /** A status answer: figures, flags, ping; the failure count goes back to 0. */
    fun onStatus(id: String, s: ServerUdpStatus) = change(id) {
        it.copy(
            users = s.users, files = s.files, maxUsers = maxOf(s.maxUsers, it.maxUsers),
            softFiles = s.softFiles.takeIf { v -> v > 0 } ?: it.softFiles,
            hardFiles = s.hardFiles.takeIf { v -> v > 0 } ?: it.hardFiles,
            udpFlags = s.udpFlags, lowIdUsers = s.lowIdUsers,
            udpObfuscationPort = s.udpObfuscationPort, tcpObfuscationPort = s.tcpObfuscationPort,
            udpKey = s.udpKey, pingMs = s.pingMs, lastSeen = now(), fails = 0,
            // Two answers within a minute are one: the quarantine wants the server to last.
            answers = if (now() - it.lastSeen >= 60) (it.answers + 1).coerceAtMost(100) else it.answers,
        )
    }

    /** Why the server is not used yet (quarantine or exclusion), or null when it is. */
    fun quarantine(e: ServerEntry): String? = ServerTrust.quarantine(e, _servers.value)

    /** SV-1: the level shown for [e] (safe, being checked, less safe), its reason and signals. */
    fun safety(e: ServerEntry): SafetyVerdict = ServerTrust.safety(e, _servers.value, ipFiltered(e))

    /** SV-1: every server's level, by id, computed once for the whole list. */
    fun safetyOfAll(): Map<String, SafetyVerdict> = _servers.value.let { all -> ServerTrust.safetyOfAll(all) { ipFiltered(it) } }

    /** Whether the server is shown as less safe. */
    fun isRisky(id: String): Boolean = get(id)?.let { safety(it).level == ServerSafety.RISKY } ?: false

    /** The user chose this server (added it, made it static or forced it): used as before (SV-5). */
    private fun chosen(e: ServerEntry) = e.origin == ServerOrigin.USER || e.static || e.forced

    /**
     * SV-13, SV-15: less safe and not chosen by the user: reached only by a one-off connection,
     * never reconnected on its own and never given our list of shared files.
     */
    fun isRiskyForAuto(id: String): Boolean = get(id)?.let { !chosen(it) && safety(it).level == ServerSafety.RISKY } ?: false

    /**
     * SV-30: the user's choice for the login to this server; kept until they change it (SV-33).
     * [accepted]: a server not used on its own (less safe, being checked) is used from now on, the user
     * having read the warning (SV-34). Without it « Always » waits while the server is so.
     */
    fun setLink(id: String, choice: ServerLinkChoice, accepted: Boolean = false) = change(id) {
        it.copy(link = choice, forced = if (choice == ServerLinkChoice.ALWAYS) it.forced || accepted else it.forced && it.link != ServerLinkChoice.ALWAYS)
    }

    /**
     * The user picks [choice] in the list: a server listed twice, by its name and by its address, gets
     * « Never » (or loses it) under both. Looks names up: never on the interface thread. [accepted]: the
     * user confirmed the warning; a less safe server without it waits (SV-34).
     */
    fun choose(id: String, choice: ServerLinkChoice, accepted: Boolean = false) {
        val e = get(id) ?: return
        setLink(id, choice, accepted = accepted || (!isRisky(id) && quarantine(e) != null))
        val named = !e.host.first().isDigit()
        val mine = addresses(e.host)
        _servers.value.filter { it.id != id && it.port == e.port && (named || !it.host.first().isDigit()) && addresses(it.host).any(mine::contains) }.forEach {
            if (choice == ServerLinkChoice.NEVER) setLink(it.id, choice)
            else if (it.link == ServerLinkChoice.NEVER) setLink(it.id, ServerLinkChoice.AUTO)
        }
    }

    private fun addresses(host: String): Set<InetAddress> = runCatching { InetAddress.getAllByName(host).toSet() }.getOrDefault(emptySet())

    /** The user wants it tried again: its failures no longer count. */
    fun forgive(id: String) = change(id) { it.copy(fails = 0) }

    /**
     * SV-40: every server the app may use by itself is set to « Always » ([all]), or every choice goes
     * back to automatic. Less safe servers, those being checked and those set to « Never » are not
     * touched by [all]. Returns how many changed.
     */
    fun setLinkOfAll(all: Boolean): Int {
        val usable = if (all) candidates().filter { safety(it).level == ServerSafety.SAFE }.mapTo(HashSet()) { it.id } else emptySet()
        var n = 0
        edit { list ->
            n = 0
            list.map { e ->
                val link = if (!all) ServerLinkChoice.AUTO else if (e.link == ServerLinkChoice.AUTO && e.id in usable) ServerLinkChoice.ALWAYS else e.link
                if (link == e.link) e else e.copy(link = link, forced = e.forced && e.link != ServerLinkChoice.ALWAYS).also { n++ }
            }
        }
        return n
    }

    /** The user uses a server despite the quarantine (or stops forcing it). */
    fun setForced(id: String, forced: Boolean) = change(id) { it.copy(forced = forced) }

    /**
     * The server told its own IPv6 (CT_MOD_SVR_IP_V6): kept beside its IPv4 in one entry, and an
     * IPv6-only entry of the same server on the same port is absorbed (eMule Qt §4.3). A hostname
     * entry keeps resolving through DNS.
     */
    fun setIpv6(id: String, v6: String) = edit { list ->
        val e = list.firstOrNull { it.id == id } ?: return@edit list
        if (e.ipv6Only || !e.host.all { c -> c.isDigit() || c == '.' } || e.ipv6 == v6) return@edit list
        if (e.ipv6.isNotEmpty() && e.ipv6 != v6) return@edit list // already paired with another address
        list.filterNot { it.ipv6Only && it.host == v6 && it.port == e.port && it.origin != ServerOrigin.USER && !it.static && it.link == ServerLinkChoice.AUTO }
            .map { if (it.id == id) it.copy(ipv6 = v6) else it }
    }

    fun onDescription(id: String, name: String?, description: String?, version: String?) = change(id) {
        it.copy(
            name = if (it.origin == ServerOrigin.USER || name.isNullOrBlank()) it.name else name.trim().take(120),
            description = description?.trim()?.take(300) ?: it.description,
            version = version ?: it.version,
        )
    }

    /** A TCP login succeeded: the server is alive whatever UDP says. */
    fun onConnected(id: String, users: Long = 0, files: Long = 0) = change(id) {
        it.copy(lastSeen = now(), fails = 0, users = if (users > 0) users else it.users, files = if (files > 0) files else it.files)
    }

    fun onFailure(id: String) = change(id) { it.copy(fails = it.fails + 1) }

    /** Removes the servers that failed [ServerListRules.maxFails] times in a row; returns them. */
    fun pruneDead(): List<ServerEntry> {
        val max = rules.maxFails
        if (max <= 0) return emptyList()
        // The catalogue of less safe servers stays shown (SV-8): it lists dead addresses on purpose.
        val dead = _servers.value.filter { !it.static && it.link == ServerLinkChoice.AUTO && it.fails >= max && it.origin != ServerOrigin.USER && it.origin != ServerOrigin.RISKY }
        if (dead.isNotEmpty()) {
            removeAll(dead.map { it.id }.toSet())
            Journal.i(TAG, "${dead.size} serveur(s) mort(s) retiré(s) : " + dead.joinToString { it.name })
        }
        return dead
    }

    /**
     * Order in which servers are tried: priority, then those that answered, fewest
     * failures, then the busiest (more sources), then the closest.
     */
    fun candidates(): List<ServerEntry> = servers.also { ensureLoaded() }.value.let { all ->
        // SV-32: « Never » is out of everything; SV-34: « Always » on a less safe one was chosen behind the warning.
        all.filter {
            it.link != ServerLinkChoice.NEVER && ((it.link == ServerLinkChoice.ALWAYS && it.forced) || !ipFiltered(it)) && ServerTrust.quarantine(it, all) == null
        }
    }.sortedWith(
        compareBy<ServerEntry> { prioRank(it.priority) }
            .thenBy { if (it.static) 0 else 1 }
            // an IPv6 session always gives a low ID (the high ID is the IPv4): IPv4 first
            .thenBy { if (it.ipv6Only) 1 else 0 }
            .thenBy { it.fails }
            .thenBy { if (it.lastSeen > 0) 0 else 1 }
            .thenByDescending { it.users }
            .thenBy { if (it.pingMs > 0) it.pingMs else Long.MAX_VALUE },
    )

    fun get(id: String) = _servers.value.firstOrNull { it.id == id }

    /**
     * Downloads a list (1 MiB at most) in any format [ServerSources] reads (server.met, .gz,
     * servers.json, text) and merges it. Returns the number added.
     */
    fun updateFrom(url: String): Int {
        val origin = if (ServerTrust.isMainList(url)) ServerOrigin.DIRECTORY else ServerOrigin.SECONDARY
        return merge(ServerSources.read(download(url), origin), origin)
    }

    /** Reads a list picked by the user: server.met, server.met.gz, servers.json or text. */
    fun import(bytes: ByteArray): Int = merge(ServerSources.read(bytes, ServerOrigin.USER), ServerOrigin.USER)

    /**
     * The list as a server.met for eMule or aMule. SV-10: less safe servers the user did not
     * choose stay out unless [withRisky] (those clients have no quarantine and would use them).
     */
    fun export(withRisky: Boolean = false): ByteArray {
        ensureLoaded()
        val all = _servers.value
        return ServerMet.write(if (withRisky) all else all.filterNot { !chosen(it) && ServerTrust.safety(it, all, ipFiltered(it)).level == ServerSafety.RISKY })
    }

    private fun acceptable(e: ServerEntry, origin: ServerOrigin): Boolean {
        if (e.port !in 1..65535 || e.host.isBlank() || e.host.length > 253) return false
        if (blocked(e)) return false
        // An excluded server is kept, shown as less safe and never used on its own (SV-6), up to
        // MAX_KEPT_EXCLUDED of them (they are never asked, so never pruned as dead).
        if (origin != ServerOrigin.USER && origin != ServerOrigin.RISKY && get(e.id) == null) ServerTrust.excluded(e)?.let { why ->
            if (_servers.value.count { it.origin != ServerOrigin.RISKY && !chosen(it) && ServerTrust.excluded(it) != null } >= MAX_KEPT_EXCLUDED) return false
            Journal.i(TAG, "Serveur ${e.name} (${e.id}) gardé comme moins sûr : $why")
        }
        if (e.host.all { it.isDigit() || it == '.' }) {
            val a = runCatching { InetAddress.getByName(e.host) as? Inet4Address }.getOrNull() ?: return false
            // Local, reserved or multicast addresses are never real public servers (and could
            // be used to make the app knock on the home network); only the user may add one.
            if (origin == ServerOrigin.USER) return !a.isAnyLocalAddress && !a.isMulticastAddress
            if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return false
            val b0 = a.address[0].toInt() and 0xFF
            val b1 = a.address[1].toInt() and 0xFF
            if (b0 == 0 || b0 >= 240 || (b0 == 100 && b1 in 64..127)) return false
        } else if (':' in e.host) {
            // an IPv6 server (eMule Qt's extension): global unicast only, as for IPv6 sources
            val a = runCatching { InetAddress.getByName(e.host) as? java.net.Inet6Address }.getOrNull() ?: return false
            if (origin == ServerOrigin.USER) return !a.isAnyLocalAddress && !a.isMulticastAddress
            return Ipv6Rules.isGlobalUnicast(a)
        } else if (!e.host.matches(HOST_NAME)) {
            return false
        }
        return true
    }

    /** The IPv6 beside an IPv4 entry, kept only when it is a global unicast literal. */
    private fun withValidIpv6(e: ServerEntry): ServerEntry {
        if (e.ipv6.isEmpty()) return e
        val ok = !e.ipv6Only && runCatching { InetAddress.getByName(e.ipv6) as? java.net.Inet6Address }.getOrNull()
            ?.let { Ipv6Rules.isGlobalUnicast(it) } == true && ':' in e.ipv6
        return if (ok) e else e.copy(ipv6 = "")
    }

    private fun change(id: String, f: (ServerEntry) -> ServerEntry) = edit { list -> list.map { if (it.id == id) f(it) else it } }

    private fun edit(f: (List<ServerEntry>) -> List<ServerEntry>) {
        ensureLoaded()
        _servers.update { sorted(f(it)) }
        dirty = true
    }

    private fun sorted(l: List<ServerEntry>) = l.sortedWith(compareBy<ServerEntry> { prioRank(it.priority) }.thenByDescending { it.users }.thenBy { it.name.lowercase() })

    companion object {
        private const val TAG = "eMule serveur"

        /** Excluded servers learnt from lists, servers or links kept at most (SV-6). */
        const val MAX_KEPT_EXCLUDED = 300
        private val HOST_NAME = Regex("^[A-Za-z0-9]([A-Za-z0-9-]{0,62}\\.)+[A-Za-z]{2,63}$")

        /**
         * Public server lists, all read and merged (see the eMule sources report, 9 Dec. 2026):
         * - eMule Security: hand-checked, updated almost daily, aMule's default (https tried first);
         * - Shortypower: regenerated automatically, short and selective (aMule's documentation);
         * - Telemacore: every server probed by UDP every 6 h, open source; its JSON also gives
         *   users, files and version, and leaves out the servers it found dead;
         * - gruk.org: frozen since 4 Sept. 2026, kept as a fallback;
         * - emuling.gitlab.io: anonymous, a secondary list whose servers wait in quarantine;
         * - Sharing-Devils (added 31 Dec. 2026): the list of a server operator, one of eMule Qt's two
         *   defaults (20 servers that day); a secondary list too, its servers wait in quarantine.
         * A list is only a list of addresses: each server is checked again by UDP.
         */
        val DEFAULT_URLS = listOf(
            "http://upd.emule-security.org/server.met",
            "https://shortypower.org/server.met",
            "https://telemacore.github.io/ed2k-server-list/servers.json",
            "http://www.gruk.org/server.met",
            // Anonymous, unknown pace: its servers wait in quarantine (ServerTrust).
            "https://emuling.gitlab.io/server.met",
            // Server operator's own list, eMule Qt's default (31 Dec. 2026): quarantined too.
            "https://ed2k.sharing-devils.to/server.met",
        )

        /**
         * Lists that were defaults in earlier versions or that a new version adds: a saved list
         * of addresses gets the new ones once (never again after the user removes them).
         */
        fun withNewDefaults(saved: List<String>, offered: List<String>): List<String> {
            val add = DEFAULT_URLS.filter { it !in offered && it !in saved }
            if (add.isEmpty()) return saved
            // Each new address goes right after the default that precedes it, so the order stays.
            val out = saved.toMutableList()
            for (u in add) {
                val before = DEFAULT_URLS.subList(0, DEFAULT_URLS.indexOf(u)).lastOrNull { it in out }
                out.add(if (before == null) 0 else out.indexOf(before) + 1, u)
            }
            return out
        }

        fun prioRank(p: ServerPriority) = when (p) { ServerPriority.HIGH -> 0; ServerPriority.NORMAL -> 1; ServerPriority.LOW -> 2 }

        fun download(url: String): ByteArray = download(url, MAX_MET)

        /**
         * HTTP(S) GET with redirects (http and https only), at most [max] bytes. An http://
         * address is tried in https first: Android refuses plain HTTP except for the eMule list
         * sites allowed in network_security_config, and https hides what is fetched.
         */
        fun download(url: String, max: Int): ByteArray = request(url) { s ->
            val b = s.readUpTo(max + 1)
            if (b.size > max) error(Texts.get("ed2k.serverList.fichierTropGros"))
            b
        }

        /**
         * As [download], written straight to [to] (#326: the IP filter list, 13 MB packed, is
         * never held in memory). [to] is left partly written when it fails: the caller deletes it.
         */
        fun downloadTo(url: String, max: Int, to: File) = request(url) { s ->
            to.outputStream().use { out ->
                val buf = ByteArray(1 shl 16)
                var total = 0L
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > max) error(Texts.get("ed2k.serverList.fichierTropGros"))
                    out.write(buf, 0, n)
                }
            }
        }

        private fun <T> request(url: String, read: (InputStream) -> T): T {
            val uri = URI(url)
            require(uri.scheme == "http" || uri.scheme == "https") { Texts.get("ed2k.serverList.adresseNonPrise") }
            if (uri.scheme == "https") return fetch(url, read)
            val secure = runCatching { fetch("https" + url.substring(4), read) }
            secure.getOrNull()?.let { return it }
            return try {
                fetch(url, read)
            } catch (e: Exception) {
                val plain = generateSequence<Throwable>(e) { it.cause }.any { it is fr.lillite.partage.core.LocalHosts.PlainHttpRefused }
                if (plain || e.message.orEmpty().let { it.contains("Cleartext", ignoreCase = true) || it.contains("non chiffré") })
                    throw java.io.IOException(Texts.get("ed2k.serverList.httpNonChiffre", uri.host), e)
                throw e
            }
        }

        private fun <T> fetch(url: String, read: (InputStream) -> T): T {
            val uri = URI(url)
            require(uri.scheme == "http" || uri.scheme == "https") { Texts.get("ed2k.serverList.adresseNonPrise") }
            var target = uri.toURL()
            repeat(4) {
                fr.lillite.partage.core.LocalHosts.requireSecure(target.toURI())
                val c = fr.lillite.partage.core.net.NetGuard.open(target)
                c.instanceFollowRedirects = false
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.setRequestProperty("User-Agent", "PartageP2P")
                try {
                    when (c.responseCode) {
                        200 -> return c.inputStream.use(read)

                        301, 302, 303, 307, 308 -> {
                            val next = c.getHeaderField("Location") ?: error(Texts.get("ed2k.serverList.redirectionSansAdresse"))
                            val u = target.toURI().resolve(next)
                            require(u.scheme == "http" || u.scheme == "https") { Texts.get("ed2k.serverList.redirectionRefusee") }
                            target = u.toURL()
                        }
                        else -> error(Texts.get("ed2k.serverList.reponse", c.responseCode))
                    }
                } finally {
                    c.disconnect()
                }
            }
            error(Texts.get("ed2k.serverList.tropRedirections"))
        }

        private const val MAX_MET = 1 shl 20
    }
}
