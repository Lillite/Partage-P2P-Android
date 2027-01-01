package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.HourCounter
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.lang.HarvestLanguage
import fr.lillite.partage.core.lang.HarvestLanguages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/** RS-74, RS-76: what the harvest may do now, read before each step (settings, mobile data, app on screen). */
data class HarvestConfig(
    /** RS-74: rotating keyword searches on Kad. */
    val kad: Boolean = true,
    /** RS-76: gentle searches on the connected server (TCP) and the server list (UDP). */
    val servers: Boolean = true,
    /**
     * Nothing runs now: the user wants no harvest on mobile data and the phone is on it, or the app
     * is not on screen and the phone is not on Wi-Fi with its charger.
     */
    val held: Boolean = false,
    /** RS-139: words also from the DHT index, the Flux and the works searched; the productive ones come back sooner. */
    val variedWords: Boolean = true,
    /** RS-168: one word in three taken from the language table, each language in turn (RS-167). */
    val languageTour: Boolean = true,
    /** RS-169: the frequent words of a language over [HarvestWords.LANGUAGE_SHARE] of the index weigh less. */
    val languageBrake: Boolean = true,
    /** RS-140: each server of the UDP round gets its own word (each still gets one search every 3 min at most). */
    val serverRound: Boolean = true,
    /** RS-149: the servers the harvest may ask (ids « host:port »); empty = every server. */
    val chosenServers: Set<String> = emptySet(),
    /**
     * RS-146: a TCP harvest search whose server has more answers asks for its next page
     * (OP_QUERY_MORE_RESULT) instead of a new word, [MORE_PAGES] pages at most a word, at the same pace.
     */
    val serverMore: Boolean = true,
)

/** RS-147: [h] naming [server] too, [fr.lillite.partage.core.LIVE_FEED_MAX_VIA] servers at most. */
internal fun viaAdded(h: SearchHit, server: String): SearchHit =
    if (server in h.via || h.via.size >= fr.lillite.partage.core.LIVE_FEED_MAX_VIA) h else h.copy(via = h.via + server)

/**
 * RS-74: the words the harvest asks for, in turn: the most frequent words of the local index (what
 * eMule users really name their files) and fixed words every file list uses (extensions, years,
 * video qualities, languages). Kad indexes words of 3 bytes at least: shorter ones are left out.
 * RS-139 ([varied]): also the words of [names] (the DHT index, the Flux, the works searched), stop
 * words left out; a word that brought fresh files comes back sooner, one that brought none
 * [EMPTY_RUNS] times in a row only every [RESTED_EVERY] turns of the list.
 */
class HarvestWords(
    private val frequent: () -> List<String> = { emptyList() },
    private val year: Int = java.time.Year.now().value,
    private val languages: List<HarvestLanguage> = HarvestLanguages.ALL,
    /** RS-169: [frequent] with the words of a language over the share given weighing less (null = [frequent] alone). */
    private val balanced: ((Double) -> List<String>)? = null,
) {
    /** RS-139: names to take words from, set by the app (read once per turn of the list). */
    @Volatile var names: () -> List<String> = { emptyList() }

    /** RS-139: off = the list of RS-74 alone, in its order. */
    @Volatile var varied: Boolean = true

    /** RS-168: off = no word of the language table (the fixed words alone, as before). */
    @Volatile var languageTour: Boolean = true

    /** RS-169: off = the frequent words as they are, whatever their language. */
    @Volatile var languageBrake: Boolean = true

    private var languageTurn = 0

    /** RS-168: for each language, the index of its next word in the table. */
    private val wordTurns = HashMap<String, Int>()

    private val queue = ArrayDeque<String>()
    private val tally = LinkedHashMap<String, WordTally>()
    private var turns = 0
    private val forgotten = HashSet<String>()

    private class WordTally(var asked: Int = 0, var fresh: Long = 0, var empty: Int = 0)

    /** The next word; a new turn of the list reads its sources (SQL, the Flux) outside the lock. */
    fun next(): String {
        synchronized(this) { queue.removeFirstOrNull()?.let { return it } }
        val v = varied
        val brake = balanced?.takeIf { languageBrake }
        val base = runCatching { brake?.invoke(LANGUAGE_SHARE) ?: frequent() }.getOrDefault(emptyList())
        val more = if (v) HarvestText.wordsOf(runCatching { names() }.getOrDefault(emptyList())) else emptyList()
        synchronized(this) {
            if (queue.isEmpty()) refill(base + more, v)
            return queue.removeFirst()
        }
    }

    /** RS-139: the search for [word] brought [fresh] files the harvest had not seen. */
    @Synchronized
    fun told(word: String, fresh: Int) {
        val t = tally.remove(word) ?: WordTally()
        t.asked++
        t.fresh += fresh
        t.empty = if (fresh > 0) 0 else t.empty + 1
        // the latest told last: the oldest go first when the tally is full
        tally[word] = t
        if (tally.size > MAX_TALLY) tally.remove(tally.keys.first())
    }

    /**
     * RS-143: [words] (accent-free) leave the list and what is known of them: the works they came from
     * are no longer searched, and nothing of them is kept.
     */
    @Synchronized
    fun forget(words: Set<String>) {
        forgotten += words
        queue.removeAll(::isForgotten)
        tally.keys.removeAll(::isForgotten)
    }

    /** RS-143: a word of a work forgotten (in memory only, until the app stops): never asked again. */
    @Synchronized
    fun isForgotten(w: String): Boolean = w in forgotten || fr.lillite.partage.core.index.Ed2kStore.normOf(w) in forgotten

    /** Words left in this turn of the list. */
    @get:Synchronized val waiting: Int get() = queue.size

    /** RS-139: fresh files per search of [word], null when never told. */
    @Synchronized
    fun yieldOf(word: String): Double? = tally[word]?.let { it.fresh.toDouble() / it.asked }

    /** RS-145: the [n] words that brought the most new files a search (searched at least once). */
    @Synchronized
    fun best(n: Int): List<Pair<String, Double>> =
        tally.entries.filter { it.value.asked > 0 }.map { it.key to it.value.fresh.toDouble() / it.value.asked }.sortedByDescending { it.second }.take(n)

    private fun refill(found: List<String>, varied: Boolean) {
        turns++
        val fixed = FIXED + (year downTo year - YEARS).map { it.toString() }
        // the index's words first (they change with what the user meets), then the names', then the fixed ones
        val all = (found + fixed).map { it.lowercase().trim() }
            .filter { it.toByteArray(Charsets.UTF_8).size >= MIN_BYTES && !(varied && it in HarvestText.STOP) }.distinct()
        // RS-143: names read before a work was forgotten may still hold its words
        val turn = (if (varied) ordered(all) else all).filterNot(::isForgotten)
        queue.addAll(withLanguages(turn).ifEmpty { fixed })
    }

    /**
     * RS-168: one word in [LANGUAGE_EVERY] from the language table, over the whole turn: the languages
     * in turn (from where the last turn stopped), each with its next word; a word already in the turn
     * or already placed is not asked twice. Every language comes at least once a turn (its words are
     * added at the end of a short turn), at the pace the harvest already keeps (no search more).
     */
    private fun withLanguages(turn: List<String>): List<String> {
        if (!languageTour || languages.isEmpty()) return turn
        val placed = turn.toHashSet()
        val words = languages.map { l ->
            l.code to l.ask.map { it.lowercase().trim() }.filter { it.toByteArray(Charsets.UTF_8).size >= MIN_BYTES && !isForgotten(it) }
        }.filter { it.second.isNotEmpty() }
        if (words.isEmpty()) return turn
        val pick = {
            // the next language that still has a word not placed in this turn, and that word
            var found: String? = null
            var tries = 0
            while (found == null && tries++ < words.size) {
                val (code, list) = words[languageTurn % words.size]
                languageTurn = languageTurn % words.size + 1
                val from = wordTurns.getOrDefault(code, 0)
                found = list.indices.map { list[(from + it) % list.size] }.firstOrNull { it !in placed }?.also { w ->
                    wordTurns[code] = list.indexOf(w) + 1
                    placed += w
                }
            }
            found
        }
        val out = ArrayList<String>(turn.size + turn.size / (LANGUAGE_EVERY - 1) + words.size)
        turn.forEachIndexed { i, w ->
            out += w
            if ((i + 1) % (LANGUAGE_EVERY - 1) == 0) pick()?.let(out::add)
        }
        // a turn shorter than the languages: the ones not reached yet come at its end
        val atEnd = words.size - (turn.size / (LANGUAGE_EVERY - 1)).coerceAtMost(words.size)
        repeat(atEnd) { pick()?.let(out::add) }
        return out
    }

    /** The best yield first (a word never tried counts [UNTRIED] fresh file a search), the rested last, or left for this turn. */
    private fun ordered(words: List<String>): List<String> {
        val (rested, rest) = words.partition { (tally[it]?.empty ?: 0) >= EMPTY_RUNS }
        val sorted = rest.sortedByDescending { yieldOf(it) ?: UNTRIED }
        return if (turns % RESTED_EVERY == 0 || sorted.isEmpty()) sorted + rested else sorted
    }

    companion object {
        /** Kad's shortest keyword (eMule: 3 bytes). */
        const val MIN_BYTES = 3

        /** Years asked, back from this one. */
        const val YEARS = 30

        /** RS-139: brought nothing this many times in a row: rested. */
        const val EMPTY_RUNS = 2

        /** RS-139: the rested words are asked again once in this many turns of the list. */
        const val RESTED_EVERY = 4

        /** RS-139: the yield given to a word never tried (one fresh file a search). */
        const val UNTRIED = 1.0

        /** RS-139: words whose yield is kept, the oldest forgotten first. */
        const val MAX_TALLY = 5_000

        /** RS-168: one word in this many comes from the language table. */
        const val LANGUAGE_EVERY = 3

        /** RS-169: a language with more of the index than this share gives up words to the others. */
        const val LANGUAGE_SHARE = 0.40

        val FIXED = listOf(
            "mp3", "flac", "avi", "mkv", "mp4", "pdf", "epub", "iso", "zip", "rar", "jpg", "exe",
            "1080p", "720p", "2160p", "x264", "x265", "hevc", "bluray", "webrip", "dvdrip", "hdtv",
            "french", "english", "vostfr", "multi", "german", "spanish", "italian", "truefrench",
        )
    }
}

/**
 * RS-74, RS-76: the spacing of the harvest. Kad: one search every [KAD_GAP_MS] at most, so that no
 * Kad node ever gets more than 3 keyword requests a minute from us (eMule's own limit,
 * PacketTracking.cpp: KADEMLIA2_SEARCH_KEY_REQ 3 a minute and per IP), and none for
 * [USER_PAUSE_MS] after a search of the user (theirs first, and the same nodes may be asked).
 * Servers: one search a minute at most on the connected server (TCP), the UDP search to the server
 * list every [UDP_GAP_MS] (each server gets it, as a global search of the user).
 */
class HarvestPace(private val clock: () -> Long = System::currentTimeMillis) {
    private var kadAt = Long.MIN_VALUE / 2
    private var namesAt = Long.MIN_VALUE / 2
    private var tcpAt = Long.MIN_VALUE / 2
    private var udpAt = Long.MIN_VALUE / 2
    private var userAt = Long.MIN_VALUE / 2

    @Synchronized fun userSearched() { userAt = clock() }

    @Synchronized fun kadReady(): Boolean = clock().let { it - kadAt >= KAD_GAP_MS && it - userAt >= USER_PAUSE_MS }

    @Synchronized fun kadRan() { kadAt = clock() }

    /** A Kad search starts now; returns the previous start, for [kadRetry]. */
    @Synchronized fun kadStarted(): Long = kadAt.also { kadAt = clock() }

    /** The search could not start (Kad off or busy): its turn comes back at once. */
    @Synchronized fun kadRetry(before: Long) { kadAt = before }

    @Synchronized fun namesReady(): Boolean = clock() - namesAt >= NAMES_GAP_MS

    @Synchronized fun namesRan() { namesAt = clock() }

    @Synchronized fun tcpReady(): Boolean = clock().let { it - tcpAt >= TCP_GAP_MS && it - userAt >= USER_PAUSE_MS }

    @Synchronized fun tcpRan() { tcpAt = clock() }

    @Synchronized fun udpReady(): Boolean = clock().let { it - udpAt >= UDP_GAP_MS && it - userAt >= USER_PAUSE_MS }

    @Synchronized fun udpRan() { udpAt = clock() }

    companion object {
        const val KAD_GAP_MS = 20_000L
        const val NAMES_GAP_MS = 30_000L
        const val TCP_GAP_MS = 60_000L
        const val UDP_GAP_MS = 180_000L
        const val USER_PAUSE_MS = 60_000L
    }
}

/**
 * RS-76: a server that complains is left alone: a message of it that speaks of flood, spam, limits
 * or bans after a harvest search stops the harvest of every server until the next launch.
 */
object ServerRefusal {
    // whole words only (any letter, accented ones too, the same on the JVM and on Android): « band »,
    // « urban », « bannière », « unlimited » or a MOTD's « soft limit » are no refusal
    private val WORDS = Regex(
        """(?<![\p{L}\p{N}])(flood\w*|spam\w*|too many|too fast|trop de|trop vite|slow down|ralenti\w*|bann?(ed|i|ie|is)?|refus\w*|""" +
            """abus\w*|blacklist\w*|kick(ed)?|limit (reached|exceeded)|limite (atteinte|dépassée))(?![\p{L}\p{N}])""",
        RegexOption.IGNORE_CASE,
    )

    fun isRefusal(message: String): Boolean = WORDS.containsMatchIn(message)

    /**
     * The messages of [now] that were not in [before]: the list keeps only the last 50, so the
     * longest end of [before] that starts [now] is what was already there.
     */
    fun newMessages(before: List<String>, now: List<String>): List<String> {
        for (k in minOf(before.size, now.size) downTo 1) {
            if (before.subList(before.size - k, before.size) == now.subList(0, k)) return now.drop(k)
        }
        return now
    }
}

/**
 * RS-78: files other clients publish as sources at our Kad node come with their MD4 and size but no
 * name: kept here (the oldest dropped past [max]) until a Kad notes search of the hash names them.
 */
class UnnamedHashes(private val max: Int = 5_000) {
    private val waiting = LinkedHashMap<String, Long>()
    private val seen = HashSet<String>()

    @Volatile var received: Long = 0
        private set

    @Volatile var named: Long = 0
        private set

    /** A hash published at our node; false when already known (waiting or named). */
    @Synchronized
    fun add(md4: String, size: Long): Boolean {
        val key = md4.lowercase()
        if (size <= 0 || !seen.add(key)) return false
        received++
        waiting[key] = size
        while (waiting.size > max) waiting.remove(waiting.keys.first())
        if (seen.size > max * 4) seen.retainAll(waiting.keys)
        return true
    }

    /** The oldest hash still to name, taken out (one notes search each). */
    @Synchronized
    fun next(): Pair<String, Long>? {
        val k = waiting.keys.firstOrNull() ?: return null
        return k to waiting.remove(k)!!
    }

    /**
     * A name came for [md4], by a search or a note published at our node: counted only when it was
     * waiting, or [taken] out by [next] for that search.
     */
    @Synchronized
    fun named(md4: String, taken: Boolean = false) {
        val key = md4.lowercase()
        if (waiting.remove(key) != null || taken) named++
        seen += key
    }

    /** Size of [md4] while it waits for a name (a note may come without one). */
    @Synchronized fun sizeOf(md4: String): Long? = waiting[md4.lowercase()]

    val size: Int @Synchronized get() = waiting.size
}

/**
 * RS-77, RS-78: what other clients publish at our Kad node: counted within the hour, sources kept
 * « to name » ([unnamed]), notes naming their file at once.
 */
class NodePublishes(
    private val onKad: (SearchHit) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    /** False while the Kad harvest is off: notes are counted, not shown (the feed as before lot 15). */
    private val naming: () -> Boolean = { true },
) {
    val unnamed = UnnamedHashes()

    /** RS-77: files published at our node within the hour (keywords, sources and notes). */
    val published = HourCounter()

    /** RS-78: a source published at our node (hash and size, no name). */
    fun sourcePublished(md4: String, size: Long) {
        published.add(1, clock())
        unnamed.add(md4, size)
    }

    /** RS-78: a note published at our node names its file at once. */
    fun notePublished(md4: String, size: Long, name: String) {
        published.add(1, clock())
        val known = size.takeIf { it > 0 } ?: unnamed.sizeOf(md4) ?: return
        if (name.isBlank() || !naming()) return
        unnamed.named(md4)
        onKad(Ed2kHarvest.named(md4, known, name, Ed2kHarvest.KAD_NOTE))
    }

    /** RS-77: a keyword publication at our node (already in the feed by its own path). */
    fun keywordPublished() = published.add(1, clock())
}

/** RS-77, RS-78, RS-81: what the harvest did, for the Flux and the diagnostic. */
data class HarvestStatus(
    val kadSearches: Long,
    val kadFiles: Long,
    val serverSearches: Long,
    val serverFiles: Long,
    val serverRefused: String?,
    val unnamedWaiting: Int,
    val unnamedReceived: Long,
    val unnamedNamed: Long,
    val publishedLastHour: Long,
)

/**
 * RS-73 to RS-78: the eMule side of the live feed. Kad answers (the user's searches and the rotating
 * keyword harvest) and the servers' answers go to the feed; files published at our node without a
 * name get one from their Kad notes. One action per step, each with its own pace ([HarvestPace]).
 */
class Ed2kHarvest(
    private val config: () -> HarvestConfig,
    /** The words asked; the app sets [HarvestWords.names] (RS-139). */
    val words: HarvestWords,
    /** One Kad keyword search; null when Kad is off or busy (the user's searches go first). */
    private val kadSearch: suspend (String) -> List<SearchHit>?,
    /** The name most Kad notes give the file, null when none. */
    private val notesName: suspend (String, Long) -> String?,
    /**
     * One search on the connected server (TCP); null without a logged-in server or while the user
     * searches, [NO_ANSWER] when the server did not answer in time.
     */
    private val serverSearch: suspend (String) -> List<SearchHit>?,
    /** One UDP search to the server list; null when the global search is off. */
    private val globalSearch: suspend (String) -> List<SearchHit>?,
    /** Messages of the servers so far (newest last), and the connected server, to see a refusal. */
    private val serverMessages: () -> List<String>,
    private val connectedServer: () -> String?,
    private val onKad: (SearchHit) -> Unit,
    private val onServer: (SearchHit) -> Unit,
    val pace: HarvestPace = HarvestPace(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Harvest Kad searches at once, 1 to [KAD_IN_FLIGHT]: the engine leaves [USER_KAD_SLOTS] slots to the user. */
    private val kadInFlightMax: () -> Int = { KAD_IN_FLIGHT },
    /** RS-140: the servers of the list that may get a UDP search now, in order. */
    private val roundTargets: () -> List<String> = { emptyList() },
    /**
     * RS-140: one UDP round, a word for each server (server id to word): the answers by server, null
     * when the global search is off or the user's runs. Null: the single [globalSearch] of RS-76.
     */
    private val round: (suspend (Map<String, String>) -> Map<String, List<SearchHit>>?)? = null,
    /** RS-140: a round may be sent now (a session, no global search of the user, global search on, UDP up). */
    private val roundOpen: () -> Boolean = { true },
    /** RS-149: every server of the list, to see which chosen ones are still in it. */
    private val knownServers: () -> Collection<String> = { emptyList() },
    /**
     * RS-146: the next page of the last TCP harvest search, as [serverSearch] answers; asked only when
     * [serverHasMore] says the connected server still holds that search and has more of it.
     */
    private val serverMore: suspend () -> List<SearchHit>? = { null },
    private val serverHasMore: () -> Boolean = { false },
) {
    /** RS-139: the files seen, to count what each word brings that is new (2 MB, made at the first harvest answer). */
    val seen by lazy { SeenHashes() }

    /** RS-140, RS-149: the servers of the UDP round. */
    val serverRound = HarvestRound(clock)

    /** RS-150: what each server brought. */
    val serverYields = ServerYields(clock)

    /** RS-77, RS-78: what other clients publish at our node. */
    val node = NodePublishes(onKad, clock) { config().let { it.kad && !it.held } }
    val unnamed: UnnamedHashes get() = node.unnamed
    val published: HourCounter get() = node.published

    @Volatile private var refused: String? = null

    /** RS-76: the TCP harvest only, stopped on the server that did not answer one of its searches. */
    @Volatile private var tcpOff: String? = null

    @Volatile private var muteServer: String? = null

    @Volatile private var kadSearches = 0L

    @Volatile private var kadFiles = 0L
    private val kadInFlight = AtomicInteger()
    private val servers = ServerTally()

    /** The last harvest search on a server: a disconnection soon after it counts as a refusal. */
    private var tcpServer: String? = null
    private var tcpAt = 0L
    private var messagesBefore: List<String> = emptyList()

    /** RS-146: the word of the last TCP harvest search, its server, and how many next pages it had. */
    private var moreWord: String? = null
    private var moreServer: String? = null
    private var morePages = 0

    fun status(): HarvestStatus = HarvestStatus(
        kadSearches, kadFiles, servers.searches, servers.files, refused ?: tcpOff,
        unnamed.size, unnamed.received, unnamed.named, published.count(clock()),
    )

    /** Tests and the app: the reason the server harvest stopped, null while it may run. */
    val serverRefused: String? get() = refused

    /**
     * Runs until cancelled. Each kind has its own lane, one look every [TICK_MS]: a Kad search that
     * waits up to 40 s for its answers delays neither the next Kad search, nor the names, nor the servers.
     */
    suspend fun run() = coroutineScope {
        launch {
            harvestLane {
                watchServers()
                serverStep()
            }
        }
        launch { harvestLane { kadStep(this@coroutineScope) } }
        launch { harvestLane { namesStep() } }
    }

    /** One step of every lane in turn, each search awaited (tests): watches the servers, then at most one search of each kind. */
    suspend fun step() {
        watchServers()
        kadStep(null)
        namesStep()
        serverStep()
    }

    /**
     * RS-74: one Kad keyword every [HarvestPace.KAD_GAP_MS], counted from its START, so the 40 s a
     * search may wait for its answers do not stretch the gap. In [scope] the search runs on its own,
     * [KAD_IN_FLIGHT] at most at once so the user keeps the other Kad search slots.
     */
    private suspend fun kadStep(scope: CoroutineScope?) {
        val c = config()
        words.varied = c.variedWords
        words.languageTour = c.languageTour
        words.languageBrake = c.languageBrake
        val full = kadInFlight.get() >= kadInFlightMax().coerceIn(1, KAD_IN_FLIGHT)
        if (!c.kad || c.held || full) return
        if (!pace.kadReady()) return
        val word = words.next()
        val before = pace.kadStarted()
        kadInFlight.incrementAndGet()
        val search: suspend () -> Unit = {
            try {
                val hits = kadSearch(word)
                // Kad off or every slot taken: tried again at the next look, not 20 s later
                if (hits == null) {
                    pace.kadRetry(before)
                } else {
                    synchronized(this) {
                        kadSearches++
                        kadFiles += hits.size
                    }
                    words.told(word, hits.count(seen::add))
                    hits.forEach { onKad(it.copy(origin = KAD_HARVEST)) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                // a search run on its own must not end the other lanes (nor the app): logged, next word later
                Journal.d(TAG, "Moisson Kad : ${e.message}")
            } finally {
                kadInFlight.decrementAndGet()
            }
        }
        if (scope == null) search() else scope.launch { search() }
    }

    private suspend fun namesStep() {
        val c = config()
        if (!c.kad || c.held || !pace.namesReady()) return
        val (md4, size) = unnamed.next() ?: return
        pace.namesRan()
        val name = notesName(md4, size) ?: return
        unnamed.named(md4, taken = true)
        onKad(named(md4, size, name, KAD_NAMED))
    }

    private suspend fun serverStep() {
        val c = config()
        words.varied = c.variedWords
        words.languageTour = c.languageTour
        words.languageBrake = c.languageBrake
        if (!c.servers || c.held || refused != null) return
        // RS-149: the connected server only when chosen (or when none of the chosen is still in the list)
        val chosen = HarvestRound.effective(knownServers(), c.chosenServers)
        if (pace.tcpReady()) connectedServer()?.takeIf { it != muteServer && (chosen.isEmpty() || it in chosen) }?.let { tcpStep(it, c.serverMore) }
        if (refused == null && pace.udpReady()) udpStep(c.serverRound, chosen)
    }

    private suspend fun tcpStep(server: String, nextPages: Boolean) {
        messagesBefore = serverMessages()
        // RS-146: the next page of the same word while the server has more, else a new word
        val again = moreWord?.takeIf { nextPages && morePages < MORE_PAGES && moreServer == server && !words.isForgotten(it) && serverHasMore() }
        val word = again ?: words.next()
        val hits = (if (again != null) serverMore() else serverSearch(word)) ?: return
        // RS-146: a next page unanswered (the server may not keep the search between two pages) stops the pages, never the server
        if (again != null && hits === NO_ANSWER) {
            // it was sent: it counts in the pace
            pace.tcpRan()
            moreWord = null
            return
        }
        if (again != null) morePages++ else {
            moreWord = word
            moreServer = server
            morePages = 0
        }
        if (hits === NO_ANSWER) {
            // a mute server kept the user's search waiting: never again this launch
            muteServer = server
            tcpOff = "serveur $server muet après une recherche de moisson"
            serverYields.refused(server, ServerYields.Refusal.MUTE)
            Journal.w(TAG, "Moisson TCP arrêtée sur ce serveur jusqu'au prochain lancement : $tcpOff")
            return
        }
        pace.tcpRan()
        tcpServer = server
        tcpAt = clock()
        val fresh = hits.count(seen::add)
        serverYields.answered(server, hits.size, fresh)
        // RS-147: each file says which server gave it
        servers.told(word, hits.map { it.copy(via = listOf(server)) }, fresh = fresh)
    }

    /**
     * RS-76: the UDP search to the server list every 3 min, the same word for all. RS-140 ([own]): by
     * [round], each server gets its own word; RS-149: only the [chosen] servers (all when empty). A
     * server still gets one search every 3 min at most, counted from the send.
     */
    private suspend fun udpStep(own: Boolean, chosen: Set<String>) {
        val r = round
        if (r == null || (!own && chosen.isEmpty())) {
            val word = words.next()
            val hits = globalSearch(word) ?: return
            pace.udpRan()
            servers.told(word, hits)
            return
        }
        // nothing drawn from the list while no round can go out (the words would be lost, and the list read again every tick)
        val targets = if (roundOpen()) serverRound.targets(roundTargets(), chosen).shuffled() else emptyList()
        if (targets.isEmpty()) return
        val one = if (own) null else words.next()
        val asked = targets.associateWith { one ?: words.next() }
        // the 3 min of each server count from the send, even if this lane is stopped while it waits for the answers
        pace.udpRan()
        serverRound.sent(asked.keys)
        val answers = r(asked) ?: return
        servers.round(asked, answers)
        servers.searches++
    }

    /** RS-76, RS-139: the server searches and their files; the answers go to the feed, the fresh files to the word's tally. */
    private inner class ServerTally {
        var searches = 0L
        var files = 0L

        /** [fresh]: the new files already counted (RS-150), else counted here. */
        fun told(word: String, hits: List<SearchHit>, count: Boolean = true, fresh: Int? = null) {
            if (count) searches++
            files += hits.size
            words.told(word, fresh ?: hits.count(seen::add))
            hits.forEach { onServer(it.copy(origin = SERVER_HARVEST)) }
        }

        /** RS-140, RS-150: the answers of a round, per server and per word. */
        fun round(asked: Map<String, String>, answers: Map<String, List<SearchHit>>) {
            serverRound.answered(asked.keys, answers.keys).forEach { serverYields.refused(it, ServerYields.Refusal.SILENT) }
            val mine = answers.entries.filter { it.key in asked }
            // RS-150: each server's new files, counted once: the first server to bring a file has it, and so does its word
            val freshBy = HashMap<String, String>()
            mine.forEach { (id, hits) ->
                serverYields.answered(id, hits.size, hits.count { h -> seen.add(h).also { new -> if (new) freshBy[h.link] = asked.getValue(id) } })
            }
            // a word asked of several servers (one word for all) is told once, with all its answers;
            // RS-147: a file given by several servers is one file that names them all
            val byWord = mine.groupBy({ asked.getValue(it.key) }, { (id, hits) -> hits.map { it.copy(via = listOf(id)) } })
                .mapValues { (_, lists) -> lists.flatten().groupBy { it.link }.values.map { same -> same.first().copy(via = same.flatMap { it.via }.distinct()) } }
            asked.values.toSet().forEach { w -> byWord[w].orEmpty().let { hits -> told(w, hits, count = false, fresh = hits.count { freshBy[it.link] == w }) } }
        }
    }

    /** A complaint of a server, or the server gone within a minute of a harvest search: stopped. */
    private fun watchServers() {
        if (refused != null || tcpServer == null) return
        val all = serverMessages()
        val complaint = ServerRefusal.newMessages(messagesBefore, all).firstOrNull { ServerRefusal.isRefusal(it) }
        messagesBefore = all
        val now = clock()
        val why = when {
            complaint != null -> "message du serveur : ${complaint.take(MESSAGE_CHARS)}"
            now - tcpAt <= WATCH_MS && connectedServer() != tcpServer -> "serveur $tcpServer perdu juste après une recherche de moisson"
            else -> null
        }
        if (why != null) {
            refused = why
            tcpServer?.let { serverYields.refused(it, if (complaint != null) ServerYields.Refusal.MESSAGE else ServerYields.Refusal.LOST, complaint?.let { shownMessage(it, MESSAGE_CHARS) }) }
            Journal.w(TAG, "Moisson des serveurs arrêtée jusqu'au prochain lancement : $why")
        }
        if (now - tcpAt > WATCH_MS) tcpServer = null
    }

    /** RS-73: a search of the user on Kad was answered: shown in the feed too. */
    fun userKadAnswers(hits: List<SearchHit>) {
        pace.userSearched()
        hits.forEach { onKad(it.copy(origin = KAD_SEARCHED)) }
    }

    /** RS-75: the servers answered a search of the user. */
    fun userServerAnswers(hits: List<SearchHit>) {
        pace.userSearched()
        hits.forEach { onServer(it.copy(origin = SERVER_SEARCHED)) }
    }

    companion object {
        private const val TAG = "eMule moisson"
        const val TICK_MS = 2_000L

        /** RS-74: harvest Kad searches waiting for their answers at once, at most (5 slots by default: 3 stay the user's). */
        const val KAD_IN_FLIGHT = 2

        /** Kad search slots kept for the user: with 3 slots or fewer the harvest keeps a single search, as before. */
        const val USER_KAD_SLOTS = 3

        /** A server lost within this time after a harvest search is taken as a refusal. */
        const val WATCH_MS = 60_000L
        private const val MESSAGE_CHARS = 120

        /** Every word of [query] in [name], accents and case left out (UDP answers carry no request id). */
        fun matchesAll(query: String, name: String): Boolean {
            val raw = query.split(' ').filter { it.isNotBlank() }
            // a search with operators or by hash: every answer is kept (better a stray file than a lost one)
            if (raw.any { it in OPERATORS || it.contains("::") || it.contains('"') }) return true
            val n = fr.lillite.partage.core.normalize(name)
            // words to leave out (-mot) ask nothing of the name
            val words = raw.filter { !it.startsWith("-") }
            return words.flatMap { fr.lillite.partage.core.normalize(it).split(' ') }.filter { it.isNotBlank() }.all { it in n }
        }

        private val OPERATORS = setOf("OR", "AND", "NOT")

        /** RS-146: next pages asked at most for one TCP harvest word. */
        const val MORE_PAGES = 4

        /** What [serverSearch] returns when the server did not answer (compared by identity). */
        val NO_ANSWER: List<SearchHit> = java.util.Collections.unmodifiableList(ArrayList())

        const val KAD_HARVEST = "Kad (moisson)"
        const val KAD_SEARCHED = "Kad (vu en cherchant)"
        const val KAD_NAMED = "Kad (nommé par les notes)"
        const val KAD_NOTE = "Kad (note publiée chez nous)"
        const val SERVER_HARVEST = "eD2k (moisson des serveurs)"
        const val SERVER_SEARCHED = "eD2k (vu en cherchant)"

        fun named(md4: String, size: Long, name: String, origin: String): SearchHit {
            val safe = Links.safeName(KadNote.fixUtf8(name))
            val hex = md4.lowercase()
            return SearchHit(safe, size, Links.ed2kLink(safe, size, hex), NetworkId.KAD, origin, ContentId.Ed2kHash(hex))
        }
    }
}

/** One lane of [Ed2kHarvest.run]: [block] every [Ed2kHarvest.TICK_MS] until cancelled, an error only logged. */
private suspend fun harvestLane(block: suspend () -> Unit) {
    while (true) {
        runCatching { block() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else Journal.d("eMule moisson", "Moisson : ${it.message}") }
        delay(Ed2kHarvest.TICK_MS)
    }
}

private val UNSHOWN = Regex("""[\p{Cntrl}\p{Cf}\s]+""")

/** RS-150: a server's message as the page shows it: one line, no control nor direction marks, [max] whole characters at most. */
internal fun shownMessage(message: String, max: Int): String {
    val flat = message.replace(UNSHOWN, " ").trim()
    return if (flat.codePointCount(0, flat.length) <= max) flat else flat.substring(0, flat.offsetByCodePoints(0, max)) + "…"
}
