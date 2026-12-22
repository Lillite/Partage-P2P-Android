package fr.lillite.partage.core.trackers.robot

import fr.lillite.partage.core.trackers.CatalogBuilder
import fr.lillite.partage.core.trackers.CatalogLoader
import fr.lillite.partage.core.trackers.ProbeResult
import fr.lillite.partage.core.trackers.SourceStatus
import fr.lillite.partage.core.trackers.TrackerCatalog
import fr.lillite.partage.core.trackers.TrackerEntry
import fr.lillite.partage.core.trackers.TrackerFamily
import fr.lillite.partage.core.trackers.TrackerLists
import fr.lillite.partage.core.trackers.TrackerProbe
import fr.lillite.partage.core.trackers.TrackerSources
import fr.lillite.partage.core.trackers.TrackerState
import fr.lillite.partage.core.trackers.TrackerUrl
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.security.SecureRandom
import java.time.Duration
import java.util.Hashtable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.naming.directory.InitialDirContext

/**
 * The « catalogue des trackers » robot (.github/workflows/catalogue-trackers.yml), once a day:
 * reads every list of [TrackerSources] with its mirrors, merges, applies the blacklists, tests
 * every tracker once (UDP, HTTP(S), WebSocket, and I2P HTTP through i2pd), and writes the
 * catalogue the phones download.
 *
 * Arguments: <output directory> [previous catalogue.json, or « - »] [offline lists directory]. With the
 * third argument the lists are read from files named <source id>.txt and nothing is tested: the
 * mode of the CI check that runs on every pull request.
 */
fun main(args: Array<String>) {
    val out = File(args.getOrNull(0) ?: "catalogue-trackers").apply { mkdirs() }
    val previous = args.getOrNull(1)?.takeIf { it != "-" }?.let(::File)?.takeIf { it.isFile }?.readText()?.let(TrackerCatalog::fromJson)
    val offline = args.getOrNull(2)?.let(::File)
    val now = System.currentTimeMillis() / 1000

    val lists = HashMap<String, List<String>>()
    val black = HashMap<String, List<TrackerLists.Listed>>()
    val status = ArrayList<SourceStatus>()
    for (s in TrackerSources.all) {
        var text: String? = null
        var from: String? = null
        var error: String? = null
        if (offline != null) {
            val f = File(offline, "${s.id}.txt")
            if (f.isFile) { text = f.readText(); from = f.name } else error = "absent"
        } else {
            // Ticket 82 : une panne passagère (erreur d'entrée-sortie, HTTP 5xx) est redemandée une fois après 30 s.
            val r = CatalogLoader.fetchMirrors(s.mirrors)
            val body = r.body
            if (body != null) {
                text = body.toString(Charsets.UTF_8); from = r.from
                if (r.rounds > 1) println("${s.id} : lue au second essai")
            } else if (s.mirrors.isNotEmpty()) {
                error = r.reason ?: "réponse refusée"
            }
        }
        if (s.mirrors.isEmpty()) continue
        if (text == null) { status += SourceStatus(s.id, false, error = error); continue }
        val n = when (s.format) {
            TrackerSources.Format.LINES -> TrackerLists.parseLines(text).also { lists[s.id] = it }.size
            TrackerSources.Format.HTML -> TrackerLists.parseHtml(text).also { lists[s.id] = it }.size
            TrackerSources.Format.BLACKLIST -> TrackerLists.parseBlacklist(text, "liste noire de ${s.name}").also { black[s.id] = it }.size
        }
        status += SourceStatus(s.id, true, n, from)
        println("${s.id} : $n entrées ($from)")
    }

    lists["i2psnark"] = TrackerSources.i2psnark
    status += SourceStatus("i2psnark", true, TrackerSources.i2psnark.size, "liste intégrée")
    val draft = CatalogBuilder.build(previous, lists, black, emptyMap(), status, now)
    val probes = if (offline != null) emptyMap() else probeAll(draft, now)
    val catalog = CatalogBuilder.build(previous, lists, black, probes, status, now)
    writeOutputs(out, catalog, previous)
    println("Catalogue : ${catalog.entries.size} trackers, ${catalog.usable.size} utilisables")
}

/** Today's tests. A tracker dead for 30 days is tested once a week; blacklisted harm never. */
private fun probeAll(c: TrackerCatalog, now: Long): Map<String, ProbeResult> {
    val day = 86_400L
    val due = c.entries.filter { e ->
        when (e.state) {
            TrackerState.HARMFUL, TrackerState.OPT_OUT, TrackerState.ALIAS -> false
            TrackerState.DEAD -> e.lastAlive > now - 30 * day || e.firstSeen > now - 30 * day || e.lastTested < now - 7 * day + 3_600
            else -> true
        }
    }
    val i2pProxy = System.getenv("I2P_HTTP_PROXY")?.takeIf { it.contains(':') }?.let {
        Proxy(Proxy.Type.HTTP, InetSocketAddress(it.substringBeforeLast(':'), it.substringAfterLast(':').toInt()))
    }
    val opts = TrackerProbe.Options(timeoutMs = 8_000, txt = ::dnsTxt, i2pHttpProxy = i2pProxy)
    val i2pOpts = opts.copy(timeoutMs = 60_000)
    println("Tests du jour : ${due.size} trackers${if (i2pProxy != null) ", I2P par $i2pProxy" else ", sans I2P"}")
    val pool = Executors.newFixedThreadPool(64)
    val i2pPool = Executors.newFixedThreadPool(8)
    val futures = due.associate { e ->
        val key = TrackerUrl.parse(e.url)!!.key
        key to when {
            e.family.isWebTorrent -> CompletableFuture.supplyAsync({ probeWebSocket(e.url) }, pool)
            e.family == TrackerFamily.I2P_HTTP && i2pProxy != null -> CompletableFuture.supplyAsync({ TrackerProbe.probe(e.url, i2pOpts) }, i2pPool)
            else -> CompletableFuture.supplyAsync({ TrackerProbe.probe(e.url, opts) }, pool)
        }
    }
    val results = futures.mapValues { (_, f) ->
        runCatching { f.get(5, TimeUnit.MINUTES) }.getOrElse { ProbeResult(ProbeResult.Verdict.NO_ANSWER, detail = "délai dépassé") }
    }
    pool.shutdownNow(); i2pPool.shutdownNow()
    results.values.groupingBy { it.verdict }.eachCount().forEach { (v, n) -> println("  $v : $n") }
    return results
}

/** DNS TXT records (BEP 34), through the JDK's DNS provider. */
private fun dnsTxt(name: String): List<String> {
    val env = Hashtable<String, String>()
    env["java.naming.factory.initial"] = "com.sun.jndi.dns.DnsContextFactory"
    env["com.sun.jndi.dns.timeout.initial"] = "2000"
    env["com.sun.jndi.dns.timeout.retries"] = "1"
    val ctx = InitialDirContext(env)
    try {
        val attr = ctx.getAttributes(name, arrayOf("TXT")).get("TXT") ?: return emptyList()
        return (0 until attr.size()).map { attr.get(it).toString() }
    } finally {
        ctx.close()
    }
}

private val random = SecureRandom()

/**
 * A WebTorrent tracker (JSON over WebSocket): announce a random torrent with no offer, expect an
 * « announce » answer with no peer, then say we stopped.
 */
private fun probeWebSocket(url: String): ProbeResult {
    val t0 = System.nanoTime()
    val answer = CompletableFuture<String>()
    val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build()
    val ws = runCatching {
        client.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(8)).buildAsync(
            URI(url),
            object : WebSocket.Listener {
                val buf = StringBuilder()
                override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                    buf.append(data)
                    if (last) { answer.complete(buf.toString()); buf.setLength(0) }
                    webSocket.request(1)
                    return null
                }
                override fun onError(webSocket: WebSocket, error: Throwable) { answer.completeExceptionally(error) }
            },
        ).get(10, TimeUnit.SECONDS)
    }.getOrElse { return ProbeResult(ProbeResult.Verdict.NO_ANSWER, detail = it.cause?.message ?: it.message) }
    try {
        val hash = latin1(ByteArray(20).also(random::nextBytes))
        val peer = latin1("-LT2100-".toByteArray() + ByteArray(12).also(random::nextBytes))
        fun msg(event: String) = """{"action":"announce","info_hash":${json(hash)},"peer_id":${json(peer)},"numwant":0,"uploaded":0,"downloaded":0,"left":1,"event":"$event","offers":[]}"""
        ws.sendText(msg("started"), true).get(8, TimeUnit.SECONDS)
        val reply = runCatching { answer.get(10, TimeUnit.SECONDS) }.getOrElse {
            return ProbeResult(ProbeResult.Verdict.NO_ANSWER, detail = "connexion acceptée, annonce sans réponse")
        }
        val latency = ((System.nanoTime() - t0) / 1_000_000).toInt()
        runCatching { ws.sendText(msg("stopped"), true).get(3, TimeUnit.SECONDS) }
        return when {
            "failure reason" in reply -> ProbeResult(ProbeResult.Verdict.REGISTERED_ONLY, detail = reply.take(160))
            "\"action\":\"announce\"" in reply.replace(" ", "") -> {
                val complete = Regex("\"complete\"\\s*:\\s*(\\d+)").find(reply)?.groupValues?.get(1)?.toInt() ?: 0
                val offers = "\"offer\"" in reply
                if (complete > 0 || offers) ProbeResult(ProbeResult.Verdict.FAKE_PEERS, latency, detail = reply.take(160))
                else ProbeResult(ProbeResult.Verdict.OK, latency, ipv4 = true)
            }
            else -> ProbeResult(ProbeResult.Verdict.PARKED, detail = "réponse non WebTorrent")
        }
    } finally {
        runCatching { ws.sendClose(WebSocket.NORMAL_CLOSURE, "").get(3, TimeUnit.SECONDS) }
        ws.abort()
    }
}

private fun latin1(b: ByteArray) = String(b, Charsets.ISO_8859_1)

private fun json(s: String) = buildString {
    append('"')
    s.forEach { c ->
        when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c.code < 0x20 || c.code > 0x7E -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
    }
    append('"')
}

private fun writeOutputs(out: File, c: TrackerCatalog, previous: TrackerCatalog?) {
    File(out, "catalogue.json").writeText(c.toJson())
    File(out, "catalogue-app.json").writeText(c.forApp().toJson())
    File(out, "catalogue.txt").writeText(c.toText())
    val usable = c.usable.sortedByDescending { it.score }
    fun family(name: String, pick: (TrackerEntry) -> Boolean) = File(out, "$name.txt").writeText(usable.filter(pick).joinToString("\n") { it.url } + "\n")
    family("udp") { it.family == TrackerFamily.UDP }
    family("http") { it.family == TrackerFamily.HTTP }
    family("https") { it.family == TrackerFamily.HTTPS }
    family("webtorrent") { it.family.isWebTorrent }
    family("i2p") { it.family.isI2p }
    family("yggdrasil") { it.family == TrackerFamily.YGGDRASIL }
    family("ipv6") { it.ipv6 == true && it.ipv4 == false || TrackerUrl.parse(it.url)?.ipv6Literal == true }

    // Report and problems (the workflow opens an issue when problems.txt is not empty).
    val problems = ArrayList<String>()
    val prevCounts = previous?.sources?.associate { it.id to it.count }.orEmpty()
    c.sources.forEach { s ->
        if (!s.ok) problems += "La liste ${s.id} est injoignable (${s.error})."
        val before = prevCounts[s.id] ?: 0
        if (s.ok && before >= 10 && s.count * 2 < before) problems += "La liste ${s.id} a perdu plus de la moitié de ses entrées ($before → ${s.count})."
    }
    if (c.usable.size < 50) problems += "Seulement ${c.usable.size} trackers utilisables."
    File(out, "problems.txt").writeText(problems.joinToString("\n"))
    val byState = c.entries.groupingBy { it.state }.eachCount().toSortedMap()
    val prevUsable = previous?.usable?.map { it.url }?.toSet().orEmpty()
    val newOnes = usable.filter { it.url !in prevUsable }
    File(out, "rapport.md").writeText(buildString {
        appendLine("# Catalogue des trackers publics")
        appendLine()
        appendLine("${c.entries.size} trackers connus, **${c.usable.size} utilisables**, ${newOnes.size} nouveaux depuis hier.")
        appendLine()
        appendLine("| État | Nombre |\n| --- | --- |")
        byState.forEach { (k, v) -> appendLine("| $k | $v |") }
        appendLine()
        appendLine("| Liste | Lue | Entrées | Depuis |\n| --- | --- | --- | --- |")
        c.sources.forEach { appendLine("| ${it.id} | ${if (it.ok) "oui" else "non : ${it.error}"} | ${it.count} | ${it.from ?: ""} |") }
        if (problems.isNotEmpty()) { appendLine(); appendLine("## Problèmes"); problems.forEach { appendLine("- $it") } }
    })
}
