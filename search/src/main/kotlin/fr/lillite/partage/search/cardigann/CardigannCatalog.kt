package fr.lillite.partage.search.cardigann

import fr.lillite.partage.core.Due
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.security.SealedFile
import fr.lillite.partage.search.Http
import fr.lillite.partage.search.trackers.NativeTracker
import fr.lillite.partage.search.trackers.NativeTrackers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The sites the app can search through Cardigann definitions. The list and the definitions are
 * downloaded from Prowlarr's public index (Jackett's as a second source) and kept in [dir]; nothing
 * is shipped in the app. Refreshed once a week, or when the user asks.
 */
class CardigannCatalog(private val dir: File, private val client: OkHttpClient = Http.client) {
    @Serializable
    data class Site(
        val id: String,
        val name: String,
        val description: String = "",
        val type: String = "public",
        val language: String = "",
        val links: List<String> = emptyList(),
        val login: Boolean = false,
    ) {
        val needsAccount get() = type != "public" || login
    }

    @Serializable
    data class State(
        val sites: List<Site> = emptyList(),
        /** Null = the default choice ([DEFAULT_ON]). */
        val enabled: Set<String>? = null,
        /** Mirror chosen per site. */
        val mirrors: Map<String, String> = emptyMap(),
        /** Settings changed by the user, per site (sort order, category…). */
        val config: Map<String, Map<String, String>> = emptyMap(),
        val updatedAt: Long = 0,
        /** RS-159, RS-164: the weekly probe of the project's robot, by site (empty until read once). */
        val probes: Map<String, SiteProbes.Probe> = emptyMap(),
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }
    private val stateFile = File(dir, "catalogue.json")
    private val defsDir = File(dir, "definitions")
    private val _state = MutableStateFlow(load())
    val state: StateFlow<State> = _state.asStateFlow()
    private val parsed = ConcurrentHashMap<String, Pair<Long, CardigannDefinition>>()

    fun enabledIds(s: State = _state.value): Set<String> =
        s.enabled ?: SiteProbes.defaultOn(DEFAULT_ON, BLOCKED, CHOSEN_OFF, s.sites, s.probes)

    /**
     * RS-164: the signs of a fake copy the weekly probe saw on this site that count (empty: none, or
     * never probed); for a site of the app's own list, only a program to install.
     */
    fun copySigns(id: String, s: State = _state.value): List<String> = SiteProbes.signs(id, DEFAULT_ON, s.probes)

    /**
     * Sites shown to the user: the downloaded list and ours, without the known traps.
     * [readMissing] false (screens, on the main thread): our own definitions not read yet by
     * [warm] are left out for that moment instead of being read from the screen (PF-C15, seen by
     * the latency audit on the optimized build); [warmed] tells the screen to ask again.
     */
    fun sites(readMissing: Boolean = true): List<Site> {
        val list = _state.value.sites.filter { it.id !in BLOCKED }
        val known = list.map { it.id }.toSet()
        val natives = NativeTrackers.ALL.filter { it.id !in known }.map { siteOf(it) }
        val ours = BUILTIN.filter { it !in known }.mapNotNull { if (readMissing || _warmed.value) builtin(it) else parsed[it]?.second }
        return (list + ours.map { siteOf(it) } + natives).sortedBy { it.name.lowercase() }
    }

    /** What the settings screen shows for a site: its definition, or the tracker coded in the app. */
    fun info(id: String): fr.lillite.partage.search.SiteInfo? = NativeTrackers.get(id) ?: definition(id)

    fun isStale(now: Long = System.currentTimeMillis()) = Due.passed(_state.value.updatedAt, WEEK_MS, now)

    fun setEnabled(id: String, on: Boolean) = update { s ->
        val set = enabledIds(s).toMutableSet()
        if (on) set += id else set -= id
        s.copy(enabled = set)
    }

    /** Several sites at once (« Tout cocher », « Tout décocher »): one change, one write. */
    fun setEnabledMany(ids: Collection<String>, on: Boolean) = update { s ->
        val set = enabledIds(s).toMutableSet()
        if (on) set += ids.filter { it !in BLOCKED } else set -= ids.toSet()
        s.copy(enabled = set)
    }

    /** Whether the site can be searched as it is on the phone (its definition is here, or it is coded in the app). */
    fun hasDefinition(id: String): Boolean = id in BUILTIN || NativeTrackers.get(id) != null || File(defsDir, "$id.yml").exists()

    fun setMirror(id: String, link: String?) = update { s ->
        s.copy(mirrors = if (link == null) s.mirrors - id else s.mirrors + (id to link))
    }

    fun setConfig(id: String, key: String, value: String?) = update { s ->
        val cur = s.config[id].orEmpty()
        val next = if (value == null) cur - key else cur + (key to value)
        s.copy(config = s.config + (id to next))
    }

    /**
     * Downloads the list of sites and the definitions of the chosen ones. Keeps what it had when
     * the network fails. Returns the number of definitions now available.
     */
    suspend fun refresh(): Int {
        val list = runCatching { fetchList() }
            .onFailure { Journal.w(TAG, "Liste des sites indisponible : ${it.message}") }.getOrNull()
        if (list != null && list.isNotEmpty()) {
            val known = list.map { it.id }.toSet()
            val extra = JACKETT_EXTRA.filter { it !in known }.mapNotNull { id ->
                runCatching { siteOf(CardigannDefinition.parse(fetchDefinition(id))) }.getOrNull()
                    ?: _state.value.sites.firstOrNull { it.id == id }
            }
            update { it.copy(sites = (list + extra).sortedBy { s -> s.name.lowercase() }) }
        }
        // RS-159, RS-164: the robot's weekly probe; unread, the last one read is kept
        fetchProbes()?.let { p -> update { it.copy(probes = p) } }
        var ok = 0
        for (id in enabledIds()) {
            if (id in BLOCKED || id in BUILTIN || NativeTrackers.get(id) != null) continue
            val text = runCatching { fetchDefinition(id) }
                .onFailure { Journal.w(TAG, "Définition $id indisponible : ${it.message}") }.getOrNull()
            if (text != null && runCatching { CardigannDefinition.parse(text) }.isSuccess) {
                File(defsDir, "$id.yml").writeTextAtomically(text, sync = false)
                parsed.remove(id)
                ok++
            } else if (File(defsDir, "$id.yml").exists()) ok++
        }
        // A site seen for the first time (no list yet) gets a minimal entry from its definition.
        if (_state.value.sites.isEmpty()) update { s ->
            s.copy(sites = enabledIds(s).mapNotNull { definition(it) }.map { siteOf(it) }.sortedBy { it.name.lowercase() })
        }
        update { it.copy(updatedAt = System.currentTimeMillis()) }
        return ok
    }

    /** Downloads one definition now (the user just switched the site on). */
    suspend fun fetchNow(id: String): Boolean {
        if (id in BUILTIN || NativeTrackers.get(id) != null) return true
        _unavailable.update { it - id }
        val ok = fetchAndWrite(id)
        if (!ok) _unavailable.update { it + id }
        // the screens waiting for this definition read it again (or say it could not be had)
        _fetched.update { it + 1 }
        return ok
    }

    private suspend fun fetchAndWrite(id: String): Boolean {
        val text = runCatching { fetchDefinition(id) }.getOrNull() ?: return false
        if (runCatching { CardigannDefinition.parse(text) }.isFailure) return false
        val written = runCatching {
            defsDir.mkdirs()
            File(defsDir, "$id.yml").writeTextAtomically(text)
        }.onFailure { Journal.w("Sites", "Définition $id non enregistrée : ${it.javaClass.simpleName}") }
        parsed.remove(id)
        return written.isSuccess
    }

    private val _fetched = MutableStateFlow(0)

    /** One more each time [fetchNow] ends, written or not: a screen showing « downloading » reads again. */
    val fetched: StateFlow<Int> = _fetched.asStateFlow()

    private val _unavailable = MutableStateFlow<Set<String>>(emptySet())

    /** Sites whose last [fetchNow] found no readable definition (no network, site gone from the lists). */
    val unavailable: StateFlow<Set<String>> = _unavailable.asStateFlow()

    fun definition(id: String): CardigannDefinition? {
        val f = File(defsDir, "$id.yml")
        if (!f.exists()) return builtin(id)
        val stamp = f.lastModified()
        parsed[id]?.let { if (it.first == stamp) return it.second }
        val d = runCatching { CardigannDefinition.parse(f.readText()) }
            .onFailure { Journal.w(TAG, "Définition $id illisible : ${it.message}") }.getOrNull() ?: return null
        parsed[id] = stamp to d
        return d
    }

    /** One search source per chosen site whose definition is here. */
    fun sources(): List<fr.lillite.partage.core.PagedSearchSource> {
        readSecretsAgain()
        val s = _state.value
        val natives = enabledIds(s).mapNotNull { NativeTrackers.get(it) }.map { t ->
            t.source((s.config[t.id].orEmpty() + _secrets.value[t.id].orEmpty()), s.mirrors[t.id], client)
        }
        return natives + enabledIds(s).filter { it !in BLOCKED && NativeTrackers.get(it) == null }.sorted().mapNotNull { id ->
            val d = definition(id) ?: return@mapNotNull null
            runCatching { CardigannSource(d, s.config[id].orEmpty() + _secrets.value[id].orEmpty(), s.mirrors[id]?.takeIf { m -> d.links.any { it.trimEnd('/') == m.trimEnd('/') } }, client) }.getOrNull()
        }
    }

    /** The source of one enabled site (its latest uploads feed an RSS « site:<id> »); null when off or unknown. */
    fun sourceFor(id: String): fr.lillite.partage.core.PagedSearchSource? {
        readSecretsAgain()
        val s = _state.value
        if (id !in enabledIds(s) || id in BLOCKED) return null
        NativeTrackers.get(id)?.let { t -> return t.source((s.config[t.id].orEmpty() + _secrets.value[t.id].orEmpty()), s.mirrors[t.id], client) }
        val d = definition(id) ?: return null
        return runCatching { CardigannSource(d, s.config[id].orEmpty() + _secrets.value[id].orEmpty(), s.mirrors[id]?.takeIf { m -> d.links.any { it.trimEnd('/') == m.trimEnd('/') } }, client) }.getOrNull()
    }

    // ---- network ----

    private suspend fun fetchProbes(): Map<String, SiteProbes.Probe>? {
        for (url in SiteProbes.URLS) {
            val text = runCatching { Http.get(client, url) }.getOrNull() ?: continue
            SiteProbes.parse(text).takeIf { it.isNotEmpty() }?.let { return it }
        }
        Journal.w(TAG, "Sonde des sites publics indisponible")
        return null
    }

    private suspend fun fetchList(): List<Site> {
        val text = Http.get(client, "$PROWLARR/$VERSION")
        val arr = json.parseToJsonElement(text) as? JsonArray ?: return emptyList()
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            val id = s("id") ?: s("file") ?: return@mapNotNull null
            Site(
                id = id,
                name = s("name") ?: id,
                description = s("description").orEmpty(),
                type = s("type") ?: "public",
                language = s("language").orEmpty(),
                links = (o["links"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty(),
                login = o["login"].let { it != null && it !is JsonNull },
            )
        }
    }

    /** Prowlarr's index, then GitHub (current and previous format), then Jackett. */
    private suspend fun fetchDefinition(id: String): String {
        require(ID.matches(id)) { "Identifiant invalide" }
        val urls = listOf(
            "$PROWLARR/$VERSION/$id",
            "$RAW_PROWLARR/v$VERSION/$id.yml",
            "$RAW_PROWLARR/v${VERSION - 1}/$id.yml",
            "$RAW_JACKETT/$id.yml",
        )
        var last: Exception? = null
        for (u in urls) {
            try {
                val t = Http.get(client, u)
                if (t.contains("search:") && t.contains("id:")) return t
            } catch (e: Exception) { last = e }
        }
        throw last ?: IllegalStateException(Texts.get("search.cardigannCatalog.definitionIntrouvable"))
    }

    /**
     * Reads the definitions shipped in the app once, ahead of time and off the main thread
     * (PF-C15): read on first use, the list of sites parsed them from the screen, a few hundred
     * resource reads on the main thread. The same definitions, kept as before.
     */
    fun warm() {
        try {
            BUILTIN.forEach { builtin(it) }
        } finally {
            _warmed.value = true
        }
    }

    private val _warmed = MutableStateFlow(false)

    /** True once [warm] has read our own definitions: from then on [sites] never reads a file for them. */
    val warmed: StateFlow<Boolean> = _warmed.asStateFlow()

    private fun builtin(id: String): CardigannDefinition? {
        if (id !in BUILTIN) return null
        parsed[id]?.let { return it.second }
        if (id in unreadable) return null
        val text = CardigannCatalog::class.java.getResourceAsStream("/cardigann/$id.yml")?.use { String(it.readBytes(), Charsets.UTF_8) }
        val d = text?.let { t -> runCatching { CardigannDefinition.parse(t) }.getOrNull() }
        if (d == null) {
            // read once: a missing or broken definition is never read again (from a screen above all)
            unreadable += id
            return null
        }
        parsed[id] = 0L to d
        return d
    }

    private val unreadable: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun siteOf(d: CardigannDefinition) = Site(d.id, d.name, d.description, d.type, d.language, d.links, d.login != null)
    private fun siteOf(t: NativeTracker) = Site(t.id, t.name, t.description, t.type, t.language, t.links, t.needsSession)

    // ---- keys (API key, passkey…): sealed apart, never in catalogue.json ----

    private var seal: (ByteArray) -> ByteArray = { it }
    private var open: (ByteArray) -> ByteArray = { it }
    private val secretsFile = File(dir, "cles.bin")
    private val sealed = SealedFile(secretsFile, TAG)
    private val _secrets = MutableStateFlow<Map<String, Map<String, String>>>(emptyMap())
    /** The keys typed per site (shown masked in the site's settings). */
    val secrets: StateFlow<Map<String, Map<String, String>>> = _secrets.asStateFlow()

    /** Where the keys are kept, sealed by [seal] (the Android Keystore in the app). */
    fun initSecrets(seal: (ByteArray) -> ByteArray, open: (ByteArray) -> ByteArray) {
        this.seal = seal; this.open = open
        _secrets.value = sealed.read(::decodeSecrets).orEmpty()
    }

    private fun decodeSecrets(raw: ByteArray): Map<String, Map<String, String>> = json.decodeFromString(SECRETS, String(open(raw), Charsets.UTF_8))

    /** The keys a passing Keystore error hid at the start, once they can be read. */
    private fun readSecretsAgain() {
        synchronized(this) { mergeSecrets(sealed.retrySometimes(::decodeSecrets)) }
    }

    /** Whether [missed], just read, was added to the keys (a key typed since then wins). */
    private fun mergeSecrets(missed: Map<String, Map<String, String>>?): Boolean {
        if (missed != null) _secrets.value = missed + _secrets.value.mapValues { (id, now) -> missed[id].orEmpty() + now }
        return missed != null
    }

    /** A key of a site; blank removes it. */
    fun setSecret(id: String, key: String, value: String?) = synchronized(this) {
        mergeSecrets(sealed.retry(::decodeSecrets))
        fun change() {
            val cur = _secrets.value[id].orEmpty()
            val next = if (value.isNullOrBlank()) cur - key else cur + (key to value.trim())
            _secrets.value = (_secrets.value - id).let { if (next.isEmpty()) it else it + (id to next) }
        }
        change()
        runCatching {
            sealed.replace({ mergeSecrets(sealed.retry(::decodeSecrets)).also { if (it) change() } }) { seal(json.encodeToString(SECRETS, _secrets.value).toByteArray(Charsets.UTF_8)) }
        }.onFailure { Journal.w(TAG, "Clés non enregistrées : ${it.message}") }
    }

    fun hasSecret(id: String, key: String) = !_secrets.value[id]?.get(key).isNullOrBlank()

    private fun update(f: (State) -> State) {
        synchronized(this) {
            val next = f(_state.value)
            _state.value = next
            runCatching {
                stateFile.writeTextAtomically(json.encodeToString(State.serializer(), next))
            }.onFailure { Journal.w(TAG, "Catalogue non enregistré : ${it.message}") }
        }
    }

    private fun load(): State =
        runCatching { stateFile.takeIf { it.isFile }?.let { json.decodeStored(State.serializer(), it.readText(), it) } }.getOrNull() ?: State()

    companion object {
        private val SECRETS = kotlinx.serialization.builtins.MapSerializer(
            String.serializer(),
            kotlinx.serialization.builtins.MapSerializer(String.serializer(), String.serializer()),
        )
        private const val TAG = "Cardigann"
        private const val WEEK_MS = 7L * 24 * 3600 * 1000
        const val VERSION = 12
        private const val PROWLARR = "https://indexers.prowlarr.com/master"
        private const val RAW_PROWLARR = "https://raw.githubusercontent.com/Prowlarr/Indexers/master/definitions"
        private const val RAW_JACKETT = "https://raw.githubusercontent.com/Jackett/Jackett/master/src/Jackett.Common/Definitions"
        private val ID = Regex("[a-z0-9][a-z0-9._-]{0,80}")

        /**
         * Sites searched by default: every public site of Prowlarr's list (checked on 9 Dec. 2026)
         * that is general, not adult-only, not a clone, and not already a built-in source (The
         * Pirate Bay, YTS, Internet Archive, LimeTorrents, Torrent Downloads, Knaben, Torrents-CSV).
         * Adult, software-crack and I2P sites are in the list, switched off.
         */
        val DEFAULT_ON = setOf(
            "1337x", "52bt", "acgrip", "anibt", "anisource", "bangumi-moe", "bigfangroup", "btetree", "btdirectory",
            "byrutor", "catorrent", "damagnet", "dmhy", "ebookbay", "extratorrent-st", "eztv", "filemood", "linuxtracker",
            "magnetcat", "magnetdownload", "megapeer", "mikan", "nekobt", "newstudio", "nipponsei", "noname-club", "nyaasi",
            "pandacd", "pctorrent", "rutor", "shanaproject", "tokyotosho", "torrentby", "torrentbyte", "torrentdownload",
            "torrentkitty", "torrentproject2", "torrentsome", "torrenttip", "uindex", "world-torrent", "zamundalife",
            // MixtapeTorrent is left out: it only works in plain HTTP (its HTTPS is broken), refused outside the home network
            "mactorrentsdownload", "blueroms",
            // Jackett only
            "therarbg", "anirena", "rutracker-ru",
            // ours
            "subsplease", "audiobookbay", "academictorrents", "fitgirl", "dodi",
            // coded in the app (RS-151, RS-153, RS-154)
            "divxtotal", "epublibre", "dontorrent", "tamilmv", "anilibria",
            // through their own access for programs (RS-211, RS-213)
            "torlock", "bt4g",
        )

        /**
         * RS-159: the public sites the app keeps off on purpose, whatever the weekly probe says of
         * them (checked against Prowlarr's list of 9 Dec. 2026): already a built-in source (searched
         * once, never twice), adult, cracked software, I2P only, or HTTP only (MixtapeTorrent). They
         * stay in the list, and the user can turn each on.
         */
        val CHOSEN_OFF = setOf(
            // built-in sources
            "thepiratebay", "yts", "internetarchive", "limetorrents", "torrentdownloads", "knaben", "torrentscsv",
            "torrents-csv", "btdigg", "bitsearch", "solidtorrents",
            // adult
            "ehentai", "freejavtorrent", "mypornclub", "onejav", "pornotorrent", "pornrips", "pornxlab", "sexypics",
            "sukebeinyaasi", "xxxclub", "xxxtor", "u3c3", "97d",
            // cracked software
            "crackingpatching", "plugintorrent", "skidrowrepack", "vsthouse", "vstorrent", "vsttorrents", "torrent-pirat",
            // I2P only, HTTP only, a copy of another site
            "postman", "mixtapetorrent", "animetosho-xyz",
        )

        /**
         * Definitions written for this app (in the app's resources), for sites that Prowlarr and
         * Jackett handle in C# code rather than in a definition.
         */
        val BUILTIN = setOf("subsplease", "audiobookbay", "rutracker-org", "academictorrents", "fitgirl", "dodi")

        /** Public sites that only Jackett describes: added to Prowlarr's list. */
        val JACKETT_EXTRA = listOf("therarbg", "anirena", "rutracker-ru", "uztracker", "hdtorrents")

        /** Clones of closed sites that redirect to scams or malware (see the search sources document). */
        val BLOCKED = setOf(
            "torrent9", "torrent9clone", "cpasbien", "cpasbienclone", "oxtorrent", "oxtorrent-co", "kickasstorrents-to",
            "kickasstorrents-ws", "torrentgalaxyclone", "rarbg", "rarbgclone", "torrentz2eu", "torrentz2nz", "zooqle", "ettv",
        )
    }
}
