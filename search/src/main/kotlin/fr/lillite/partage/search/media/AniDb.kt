package fr.lillite.partage.search.media

import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.LangTitle
import fr.lillite.partage.core.MediaDb
import fr.lillite.partage.core.TitleSource
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkIds
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.normalize
import fr.lillite.partage.search.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * AniDB titles, searched on the phone. AniDB publishes every anime title (all languages) in one
 * daily file, meant for « client sided anime search »: the app fetches it at most once every
 * 36 hours, never twice in a day even after a failure, and keeps the last good copy. No request
 * to AniDB is made per search, so a search can never get anyone banned.
 */
class AniDbTitles(
    private val dir: File,
    private val client: OkHttpClient = Http.client,
    private val url: String = "https://anidb.net/api/anime-titles.xml.gz",
    private val now: () -> Long = System::currentTimeMillis,
) : MediaDb, TitleSource {
    override val name = "AniDB"
    override val kinds = setOf(WorkKind.ANIME)

    data class Title(val text: String, val type: String, val lang: String) {
        /** Searchable form, made once when the file is read (not at every search). */
        val norm: String = normalize(text)
    }
    data class Anime(val aid: Int, val titles: List<Title>)

    private val file get() = File(dir, "anime-titles.xml.gz")
    private val attempt get() = File(dir, "anime-titles.essai")
    private val lock = Mutex()

    /** The one try of the day outlives the search that began it: a search given up must not lose it until tomorrow. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Recherche"))
    private var fetching: Deferred<Result<Long>>? = null
    @Volatile private var loaded: Pair<Long, List<Anime>>? = null

    /** The titles file, fetched again only when old enough and not tried in the last 24 hours. */
    suspend fun ensure(): List<Anime> = lock.withLock {
        val f = file
        val age = if (f.exists()) now() - f.lastModified() else Long.MAX_VALUE
        val lastTry = attempt.takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull() ?: 0L
        val due = fetching == null && age > REFRESH_MS && now() - lastTry > RETRY_MS
        if (due) {
            fetching = scope.async {
                runCatching {
                    attempt.writeTextAtomically(now().toString())
                    Http.download(client, url, f, mapOf("User-Agent" to APP_UA), maxBytes = 64L shl 20)
                }.onSuccess { f.setLastModified(now()) }
            }
        }
        fetching?.let { running ->
            // with an old copy at hand, the update is waited for once (by the search that began it), and not for long
            val done = if (f.exists()) withTimeoutOrNull(if (due) UPDATE_WAIT_MS else 1) { running.await() } else running.await()
            if (done != null) fetching = null
            done?.onFailure { if (!f.exists()) throw IOException(Texts.get("search.anidb.listDown", it.message)) }
        }
        // read before the file: an update arriving meanwhile is seen at the next search
        val stamp = f.lastModified()
        loaded?.let { (of, list) -> if (of == stamp) return@withLock list }
        val list = withContext(Dispatchers.IO) { GZIPInputStream(f.inputStream()).bufferedReader().use { parseTitles(it.readText()) } }
        loaded = stamp to list
        list
    }

    override suspend fun search(text: String): List<Work> = find(ensure(), text)

    /** Every title of the anime in the list already on the phone (OE-20): no request to AniDB for it. */
    override suspend fun titles(work: Work): List<LangTitle> {
        val aid = work.ids.anidb ?: return emptyList()
        return ensure().firstOrNull { it.aid == aid }?.titles?.map { LangTitle(it.text, it.lang.ifEmpty { null }, name) }.orEmpty()
    }

    fun find(all: List<Anime>, text: String, max: Int = 20): List<Work> {
        val q = normalize(text).split(' ').filter { it.isNotEmpty() }
        if (q.isEmpty()) return emptyList()
        val whole = q.joinToString(" ")
        return all.mapNotNull { a ->
            var best = 0
            for (t in a.titles) {
                val n = t.norm
                if (!q.all { n.contains(it) }) continue
                var score = when { n == whole -> 100; n.startsWith(whole) -> 70; n.contains(whole) -> 50; else -> 30 }
                if (t.type == "main") score += 10 else if (t.type == "official") score += 5
                best = maxOf(best, score)
            }
            if (best == 0) null else best to a
        }.sortedWith(compareByDescending<Pair<Int, Anime>> { it.first }.thenBy { it.second.aid }).take(max).map { toWork(it.second) }
    }

    private fun toWork(a: Anime): Work {
        fun pick(type: String, vararg langs: String) = langs.firstNotNullOfOrNull { l -> a.titles.firstOrNull { it.type == type && it.lang == l }?.text }
        val main = a.titles.firstOrNull { it.type == "main" }?.text ?: a.titles.first().text
        val title = pick("official", "fr", "en") ?: main
        return Work(
            title = title,
            kind = WorkKind.ANIME,
            originalTitle = pick("official", "ja"),
            altTitles = listOf(main) + a.titles.filter { it.type == "official" || it.type == "syn" }.map { it.text },
            ids = WorkIds(anidb = a.aid),
            sources = setOf(name),
            page = "https://anidb.net/anime/${a.aid}",
        )
    }

    companion object {
        const val REFRESH_MS = 36L * 3600 * 1000
        const val RETRY_MS = 24L * 3600 * 1000
        private const val UPDATE_WAIT_MS = 10_000L
        private val ANIME = Regex("<anime aid=\"(\\d+)\">")
        private val TITLE = Regex("<title(?=[^>]*)([^>]*)>([^<]*)</title>")
        private val LANG = Regex("xml:lang=\"([^\"]+)\"")
        private val TYPE = Regex("type=\"([^\"]+)\"")

        /** The file is one tag per line: a tiny reader that also runs on Android and on a PC. */
        fun parseTitles(xml: String): List<Anime> {
            val out = ArrayList<Anime>(16_000)
            var aid = -1
            var titles = ArrayList<Title>()
            for (line in xml.lineSequence()) {
                ANIME.find(line)?.let { m ->
                    if (aid >= 0 && titles.isNotEmpty()) out += Anime(aid, titles)
                    aid = m.groupValues[1].toInt(); titles = ArrayList()
                }
                TITLE.find(line)?.let { m ->
                    val attrs = m.groupValues[1]
                    titles += Title(unescape(m.groupValues[2]), TYPE.find(attrs)?.groupValues?.get(1).orEmpty(), LANG.find(attrs)?.groupValues?.get(1).orEmpty())
                }
            }
            if (aid >= 0 && titles.isNotEmpty()) out += Anime(aid, titles)
            return out
        }

        private val ENTITY = Regex("&(#x?[0-9a-fA-F]+|amp|lt|gt|quot|apos);")
        fun unescape(s: String): String = if ('&' !in s) s else ENTITY.replace(s) { m ->
            when (val e = m.groupValues[1]) {
                "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
                else -> runCatching { String(Character.toChars(if (e[1] == 'x') e.substring(2).toInt(16) else e.substring(1).toInt())) }.getOrDefault(m.value)
            }
        }
    }
}

/** What AniDB says about one file. */
data class AniDbFile(
    val fid: Int, val aid: Int, val eid: Int, val gid: Int,
    val animeTitle: String, val englishTitle: String?, val episode: String, val episodeTitle: String?, val group: String?,
) {
    val page get() = "https://anidb.net/file/$fid"
}

/**
 * Identifies a file found on eMule (its ed2k hash and size) through AniDB's UDP API: which anime,
 * which episode, which group. Only when the user asks, file by file, with their own AniDB account.
 *
 * AniDB's rules, kept to the letter: a registered client name; no more than one packet every
 * 2 s, then one every 4 s once a few have gone (their long-term rule); every answer kept on the
 * phone so the same file is never asked twice; log out after 30 idle minutes; on « banned »,
 * « busy » or « out of service », stop asking for 30 minutes (doubling each time). When the user
 * gives their UDP API key, everything goes encrypted (their password never travels in clear).
 */
class AniDbUdp(
    private val user: String,
    private val password: String,
    private val apiKey: String?,
    private val clientName: String = "partagep2p",
    private val clientVersion: Int = 1,
    private val cache: File,
    private val transport: Transport = UdpTransport(),
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    interface Transport {
        fun send(data: ByteArray)
        /** One datagram, or null after [timeoutMs]. */
        fun receive(timeoutMs: Int): ByteArray?
        fun close() {}
    }

    class UdpTransport(private val host: String = "api.anidb.net", private val port: Int = 9000) : Transport {
        private val socket by lazy { DatagramSocket().also { it.connect(InetSocketAddress(host, port)) } }
        override fun send(data: ByteArray) {
            fr.lillite.partage.core.net.NetGuard.check()
            socket.send(DatagramPacket(data, data.size))
        }
        override fun receive(timeoutMs: Int): ByteArray? {
            socket.soTimeout = timeoutMs
            val buf = ByteArray(1400)
            val p = DatagramPacket(buf, buf.size)
            return try { socket.receive(p); buf.copyOf(p.length) } catch (_: SocketTimeoutException) { null }
        }
        override fun close() = socket.close()
    }

    private val lock = Mutex()
    private var session: String? = null
    private var cipher: SecretKeySpec? = null
    private var lastPacket = 0L
    private var sent = 0
    /** The pause AniDB asked for, kept beside the cache so a new session or a restart keeps it. */
    private val pauseFile = File(cache.parentFile, "pause.txt")
    private var pausedUntil = 0L
    private var pauses = 0
    private var tagCount = 0

    init {
        runCatching { pauseFile.readText().trim().split(' ').let { p -> pausedUntil = p[0].toLong(); pauses = p[1].toInt() } }
    }

    private fun savePause() = runCatching { pauseFile.writeTextAtomically("$pausedUntil $pauses") }

    sealed class Result {
        data class Found(val file: AniDbFile) : Result()
        object Unknown : Result()
        data class Several(val fids: List<Int>) : Result()
    }

    suspend fun identify(ed2k: String, size: Long): Result = lock.withLock {
        val key = ed2k.lowercase() + "|" + size
        cached(key)?.let { return@withLock it }
        if (now() < pausedUntil) throw IOException(Texts.get("search.anidb.pause", (pausedUntil - now() + 59_999) / 60_000))
        if (session == null) login()
        var reply = command("FILE size=$size&ed2k=${ed2k.lowercase()}&fmask=$FMASK&amask=$AMASK&s=$session")
        if (reply.code == 501 || reply.code == 506) { session = null; login(); reply = command("FILE size=$size&ed2k=${ed2k.lowercase()}&fmask=$FMASK&amask=$AMASK&s=$session") }
        val result = when (reply.code) {
            220 -> Result.Found(parseFile(reply.data ?: throw IOException(Texts.get("search.anidb.incomplete"))))
            320 -> Result.Unknown
            322 -> Result.Several(reply.data.orEmpty().split('|').mapNotNull { it.trim().toIntOrNull() })
            else -> throw IOException("AniDB : ${reply.code} ${reply.message}")
        }
        remember(key, result)
        result
    }

    /** Ends the session (when leaving, or after 30 idle minutes, as AniDB asks). */
    suspend fun logout() = lock.withLock {
        val s = session ?: return@withLock
        runCatching { command("LOGOUT s=$s") }
        session = null; cipher = null
    }

    suspend fun logoutIfIdle() { if (session != null && now() - lastPacket > IDLE_MS) logout() }

    private suspend fun login() {
        cipher = null
        if (!apiKey.isNullOrBlank()) {
            val r = command("ENCRYPT user=${enc(user)}&type=1")
            if (r.code != 209) throw IOException(Texts.get("search.anidb.encrypt", r.code, r.message))
            val salt = r.message.substringBefore(' ')
            cipher = SecretKeySpec(MessageDigest.getInstance("MD5").digest((apiKey + salt).toByteArray()), "AES")
        }
        val r = command("AUTH user=${enc(user)}&pass=${enc(password)}&protover=3&client=$clientName&clientver=$clientVersion&enc=UTF8")
        when (r.code) {
            200, 201 -> session = r.message.substringBefore(' ')
            500 -> throw IOException(Texts.get("search.anidb.login"))
            503 -> throw IOException(Texts.get("search.anidb.client", clientName))
            504 -> throw IOException(Texts.get("search.anidb.banned", clientName))
            else -> throw IOException(Texts.get("search.anidb.refused", r.code, r.message))
        }
    }

    data class Reply(val code: Int, val message: String, val data: String?)

    private suspend fun command(text: String): Reply {
        // AniDB: 1 packet every 2 s at most; past the first few, 1 every 4 s
        val gap = if (sent < 5 || now() - lastPacket > 600_000) SHORT_GAP_MS else LONG_GAP_MS
        if (now() - lastPacket > 600_000) sent = 0
        val wait = lastPacket + gap - now()
        if (wait > 0) sleep(wait)
        lastPacket = now(); sent++
        // a tag on each message: a late answer to an earlier one is never taken for this one
        val tag = "p" + (++tagCount)
        val bytes = "$text&tag=$tag".replaceFirst(" &tag=", " tag=").toByteArray(Charsets.UTF_8)
        val c = cipher
        val raw = withContext(Dispatchers.IO) {
            transport.send(if (c != null) aes(Cipher.ENCRYPT_MODE, c, bytes) else bytes)
            val until = System.nanoTime() + TIMEOUT_MS * 1_000_000L
            var got: String? = null
            while (got == null) {
                val left = ((until - System.nanoTime()) / 1_000_000L).toInt()
                if (left <= 0) break
                val reply = transport.receive(left) ?: break
                val text = runCatching { String(if (c != null) aes(Cipher.DECRYPT_MODE, c, reply) else reply, Charsets.UTF_8) }.getOrNull() ?: continue
                if (text.startsWith("$tag ")) got = text.removePrefix("$tag ")
            }
            got
        } ?: throw IOException(Texts.get("search.anidb.noAnswer"))
        val first = raw.substringBefore('\n').trim()
        val code = first.substringBefore(' ').toIntOrNull() ?: throw IOException(Texts.get("search.anidb.unreadable"))
        val r = Reply(code, first.substringAfter(' ', ""), raw.substringAfter('\n', "").trim().ifEmpty { null })
        if (code in BACK_OFF) {
            pauses++
            pausedUntil = now() + PAUSE_MS * (1L shl minOf(pauses - 1, 4))
            savePause()
            session = null; cipher = null
            throw IOException(Texts.get("search.anidb.stop", r.message.ifBlank { code.toString() }, (pausedUntil - now()) / 60_000))
        }
        if (code in 200..399 && pauses != 0) { pauses = 0; savePause() }
        return r
    }

    private fun aes(mode: Int, key: SecretKeySpec, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/ECB/PKCS5Padding").apply { init(mode, key) }.doFinal(data)

    private fun enc(s: String) = s.replace("&", "&amp;").replace("\n", "<br />")

    // ---- the answers, kept for good on the phone: one line per file ----
    private fun cached(key: String): Result? {
        if (!cache.exists()) return null
        val line = cache.useLines { lines -> lines.lastOrNull { it.startsWith("$key\t") } } ?: return null
        val parts = line.split('\t')
        return when (parts.getOrNull(1)) {
            "ok" -> Result.Found(parseFile(parts.drop(3).joinToString("\t")))
            // « unknown » ages: AniDB may add the file later
            "unknown" -> if (now() - (parts.getOrNull(2)?.toLongOrNull() ?: 0L) < UNKNOWN_TTL_MS) Result.Unknown else null
            "several" -> Result.Several(parts.getOrNull(3).orEmpty().split('|').mapNotNull { it.toIntOrNull() })
            else -> null
        }
    }

    private fun remember(key: String, r: Result) {
        cache.parentFile?.mkdirs()
        val line = when (r) {
            is Result.Found -> "$key\tok\t${now()}\t${r.file.raw()}"
            Result.Unknown -> "$key\tunknown\t${now()}\t"
            is Result.Several -> "$key\tseveral\t${now()}\t${r.fids.joinToString("|")}"
        }
        cache.appendText(line.replace("\n", " ") + "\n")
    }

    private fun AniDbFile.raw() = listOf(fid, aid, eid, gid, animeTitle, englishTitle.orEmpty(), episode, episodeTitle.orEmpty(), group.orEmpty())
        .joinToString("|") { it.toString().replace("|", "/").replace("\t", " ") }

    companion object {
        /** File fields: aid, eid, gid (then fid always first in the answer). */
        const val FMASK = "7000000000"
        /** Anime fields: romaji name, English name, episode number, episode name, group name. */
        const val AMASK = "00A0C080"
        const val SHORT_GAP_MS = 2_000L
        const val LONG_GAP_MS = 4_000L
        const val TIMEOUT_MS = 20_000
        const val IDLE_MS = 30L * 60 * 1000
        const val PAUSE_MS = 30L * 60 * 1000
        const val UNKNOWN_TTL_MS = 7L * 24 * 3600 * 1000
        /** Banned, busy, out of service, timeouts on AniDB's side: stop asking for a while. */
        val BACK_OFF = setOf(555, 598, 600, 601, 602, 604)

        fun parseFile(line: String): AniDbFile {
            val f = line.split('|').map { it.replace('`', '\'').replace("<br />", " ").trim() }
            if (f.size < 9) throw IOException(Texts.get("search.anidb.incomplete"))
            return AniDbFile(
                fid = f[0].toIntOrNull() ?: 0, aid = f[1].toIntOrNull() ?: 0, eid = f[2].toIntOrNull() ?: 0, gid = f[3].toIntOrNull() ?: 0,
                animeTitle = f[4], englishTitle = f[5].ifBlank { null }, episode = f[6], episodeTitle = f[7].ifBlank { null }, group = f[8].ifBlank { null },
            )
        }
    }
}
