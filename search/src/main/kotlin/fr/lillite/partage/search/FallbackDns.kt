package fr.lillite.partage.search

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The phone's resolver first; when it fails or answers with a sinkhole (0.0.0.0, 127.x, ::1:
 * what operators answer for sites blocked by DNS), the name is asked again over DNS over
 * HTTPS from public resolvers reached by IP. Answers are cached for their TTL (1 min at least).
 *
 * DG-80: a network whose DNS does not answer at all is not waited for until the system gives up
 * (5 s twice by default, 10 s): after [grace] without an answer, encrypted DNS is asked too, and the
 * first usable answer wins. A late answer of the phone is still taken. For [SILENT_MS] after such a
 * silence the two are asked together, so that not every name waits [grace]; [networkChanged] forgets it.
 */
class FallbackDns(
    private val endpoints: List<String> = DEFAULT_ENDPOINTS,
    private val system: Dns = Dns.SYSTEM,
    private val clock: () -> Long = System::currentTimeMillis,
    client: OkHttpClient? = null,
    private val grace: Long = GRACE_MS,
) : Dns {
    private val http: OkHttpClient = client ?: newClient()
    private val cache = ConcurrentHashMap<String, Pair<List<InetAddress>, Long>>()
    /** Names whose phone answer led to a server that could not prove it was the site: asked over encrypted DNS. */
    private val distrusted = ConcurrentHashMap<String, Long>()
    private val json = Json { ignoreUnknownKeys = true }

    /** VP-6: ends the encrypted DNS requests under way. */
    fun cut() = http.dispatcher.cancelAll()

    private fun refused(hostname: String): Nothing = throw UnknownHostException(Texts.get("search.i2p.noDns", hostname))

    /** LD-41: names no DNS server may hear of: I2P names, and « .invalid » (RFC 6761). */
    private fun neverAsked(hostname: String): Boolean {
        val h = hostname.trim().trimEnd('.').lowercase()
        return fr.lillite.partage.core.LocalHosts.isI2pHost(h) || h == "invalid" || h.endsWith(".invalid")
    }

    /** An address, a name of the local network or one no DNS server may hear of: encrypted DNS has nothing to say. */
    private fun noOtherWay(hostname: String) =
        neverAsked(hostname) || isIpLiteral(hostname) || fr.lillite.partage.core.LocalHosts.isLocalHost(hostname)

    /** DG-80: until when the network's DNS is known to be silent (0: not known to be). */
    @Volatile private var silentUntil = 0L

    /** DG-80: another network, another DNS: its silence is not assumed. */
    fun networkChanged() { silentUntil = 0L }

    private fun usable(a: List<InetAddress>?) = !a.isNullOrEmpty() && a.none(::sinkhole)

    /** The phone's answer: its addresses, or null when it knows no address (as before DG-80). */
    private fun phone(hostname: String): List<InetAddress>? = try { system.lookup(hostname) } catch (e: UnknownHostException) { null }

    /**
     * DG-80: the phone's answer, raced against encrypted DNS once the phone has been silent for
     * [grace] (at once while the network is known to be silent). Returns the phone's answer and,
     * when encrypted DNS was asked, what it said ([Raced.asked]); never asks for a name that may
     * not leave ([noOtherWay]).
     */
    private class Raced(val first: List<InetAddress>?, val found: Found?, val asked: Boolean)

    private fun race(hostname: String): Raced {
        val mine = CompletableFuture.supplyAsync({ phone(hostname) }, WAITERS)
        val wait = if (silentUntil > clock()) 0L else grace
        val quick = try { mine.get(wait, TimeUnit.MILLISECONDS) } catch (e: TimeoutException) { TIMED_OUT } catch (e: ExecutionException) { throw e.cause ?: e }
        if (quick !== TIMED_OUT) {
            if (wait > 0 || usable(quick)) silentUntil = 0L
            return Raced(quick, null, false)
        }
        if (wait > 0) {
            silentUntil = clock() + SILENT_MS
            Journal.i("DNS", "$hostname : le DNS du réseau ne répond pas après $grace ms, DNS chiffré demandé en même temps")
        }
        cache[hostname]?.let { (a, until) -> if (clock() < until) return Raced(null, Found(a, until - clock(), "mémoire"), true) }
        val theirs = CompletableFuture.supplyAsync({ ask(hostname) }, WAITERS)
        // The first usable answer; when one side has nothing, the other is waited for to its own end.
        val done = CompletableFuture<Raced>()
        mine.whenComplete { a, e ->
            if (e == null && usable(a)) { silentUntil = 0L; done.complete(Raced(a, null, true)) }
            else theirs.whenComplete { f, _ -> done.complete(Raced(if (e == null) a else null, f, true)) }
        }
        theirs.whenComplete { f, _ -> if (f != null) done.complete(Raced(null, f, true)) }
        return try { done.get() } catch (e: ExecutionException) { throw e.cause ?: e }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        // LD-41: an I2P name (and the placeholder of a missing I2P router) is never asked of a DNS server
        if (neverAsked(hostname)) return refused(hostname)
        if ((distrusted[hostname] ?: 0L) > clock()) cache[hostname]?.let { (a, until) -> if (clock() < until) return a }
        // a name of the local network (this phone included) is at home there: no DNS server on the Internet is asked
        if (noOtherWay(hostname)) return phone(hostname)?.takeIf { it.isNotEmpty() } ?: throw UnknownHostException(hostname)
        val raced = race(hostname)
        val first = raced.first
        if (usable(first)) return first!!
        raced.found?.let { found ->
            if (found.by != "mémoire") cache[hostname] = found.addresses to clock() + found.ttl
            return found.addresses
        }
        if (!raced.asked) {
            cache[hostname]?.let { (a, until) -> if (clock() < until) return a }
            ask(hostname)?.let { found ->
                Journal.i("DNS", "$hostname bloqué par le résolveur du réseau : adresse obtenue en DNS chiffré (${found.by})")
                cache[hostname] = found.addresses to clock() + found.ttl
                return found.addresses
            }
        }
        // DG-61: a blocked site's answer is this phone itself (::1, 0.0.0.0): going there would only talk
        // to the app's own ports. Only a name of the local network may lead here.
        val here = first.orEmpty().filterNot(::sinkhole)
        if (here.isNotEmpty()) return here
        throw UnknownHostException(Texts.get("search.dns.notFound", hostname))
    }

    /**
     * The secure connection to [hostname] failed (a certificate for another name, a refused cipher):
     * some operators send blocked names to their own server instead of a sinkhole. Asks the name over
     * encrypted DNS; when that gives other addresses, they are used for a while and true is returned,
     * so the caller can try once more. The certificate is still checked as strictly: only the
     * address changes, and only a server that proves it is the site is accepted.
     */
    fun distrust(hostname: String): Boolean {
        if (noOtherWay(hostname) || (distrusted[hostname] ?: 0L) > clock()) return false
        val phone = runCatching { system.lookup(hostname) }.getOrNull().orEmpty()
        val found = ask(hostname) ?: return false
        if (!elsewhere(phone, found.addresses)) return false // same answer: the site itself is at fault
        Journal.i("DNS", "$hostname : le réseau mène à un autre serveur (blocage probable) : adresse obtenue en DNS chiffré (${found.by})")
        cache[hostname] = found.addresses to clock() + found.ttl
        distrusted[hostname] = clock() + found.ttl
        return true
    }

    private class Found(val addresses: List<InetAddress>, val ttl: Long, val by: String)

    /** The first encrypted DNS server that knows [hostname], and for how long its answer is kept (ms). */
    private fun ask(hostname: String): Found? = endpoints.firstNotNullOfOrNull { ep ->
        runCatching { resolve(ep, hostname) }.getOrNull()?.takeIf { it.first.isNotEmpty() }
            ?.let { (a, ttl) -> Found(a, ttl.coerceIn(60, 3_600) * 1_000L, ep.toHttpUrl().host) }
    }

    /**
     * Whether the phone was led to another place than [known]. Only addresses of the same kind are
     * compared: a phone without IPv6 is not told of a site's IPv6 addresses, and one shared address is enough.
     */
    private fun elsewhere(phone: List<InetAddress>, known: List<InetAddress>): Boolean {
        if (phone.isEmpty()) return true
        fun kind(a: InetAddress) = a.address.size
        val comparable = known.filter { k -> phone.any { kind(it) == kind(k) } }
        // a site on IPv6 only, and a false IPv4 address for the phone
        if (comparable.isEmpty()) return phone.all { it is Inet4Address }
        val seen = phone.map { it.hostAddress }.toSet()
        return comparable.none { it.hostAddress in seen }
    }

    /**
     * DG-72: the address of [hostname] by encrypted DNS alone, for a site whose phone answer is known to
     * be wrong: the page may stay open for longer than an answer is kept. An old answer is better than none.
     */
    fun encrypted(hostname: String): List<InetAddress> {
        if (neverAsked(hostname)) return refused(hostname)
        val kept = cache[hostname]
        if (kept != null && clock() < kept.second) return kept.first
        val found = ask(hostname)
        if (found == null) {
            val old = kept?.first ?: throw UnknownHostException(Texts.get("search.dns.notFound", hostname))
            cache[hostname] = old to clock() + 60_000L // not asked again for each picture of the page
            return old
        }
        cache[hostname] = found.addresses to clock() + found.ttl
        return found.addresses
    }

    /**
     * DG-72: the app's web page could not reach [hostname] by the phone's own answer: whether
     * encrypted DNS gives another way (a sinkhole, no answer, or an operator's own server).
     */
    fun otherWay(hostname: String): Boolean {
        if (noOtherWay(hostname)) return false
        if ((distrusted[hostname] ?: 0L) > clock()) return true
        val phone = runCatching { system.lookup(hostname) }.getOrNull().orEmpty()
        if (phone.isNotEmpty() && phone.none(::sinkhole)) return distrust(hostname)
        return runCatching { lookup(hostname) }.getOrNull().orEmpty().let { a -> a.isNotEmpty() && a.none(::sinkhole) }
    }

    /** JSON DNS (Cloudflare, Google and Quad9 all serve it): A then AAAA. */
    private fun resolve(endpoint: String, host: String): Pair<List<InetAddress>, Long>? {
        val out = ArrayList<InetAddress>()
        var ttl = Long.MAX_VALUE
        for (type in listOf("A", "AAAA")) {
            val url = endpoint.toHttpUrl().newBuilder().addQueryParameter("name", host).addQueryParameter("type", type).build()
            val body = http.newCall(Request.Builder().url(url).header("Accept", "application/dns-json").build()).execute().use { r ->
                if (!r.isSuccessful) return null
                r.body.string()
            }
            val root = json.parseToJsonElement(body).jsonObject
            if (root["Status"]?.jsonPrimitive?.int != 0) continue
            (root["Answer"] as? JsonArray)?.forEach { a ->
                val o = a as? JsonObject ?: return@forEach
                val t = o["type"]?.jsonPrimitive?.int
                if (t != 1 && t != 28) return@forEach
                val data = o["data"]?.jsonPrimitive?.content ?: return@forEach
                if (!isIpLiteral(data)) return@forEach
                val addr = InetAddress.getByName(data)
                if (sinkhole(addr)) return@forEach
                out += InetAddress.getByAddress(host, addr.address)
                o["TTL"]?.jsonPrimitive?.content?.toLongOrNull()?.let { ttl = minOf(ttl, it) }
            }
        }
        // IPv4 first: mobile networks without IPv6 fail slowly otherwise.
        return out.sortedBy { if (it is Inet4Address) 0 else 1 } to (if (ttl == Long.MAX_VALUE) 300 else ttl)
    }

    companion object {
        /**
         * DG-80: how long the phone's DNS is waited for alone. The slowest links of the RD laboratory
         * (satellite, 3G with losses) answer well within it; measured by ReseauxDifficilesDnsTest.
         */
        const val GRACE_MS = 1_500L

        /** DG-80: how long a silent network's DNS is not waited for alone again. */
        const val SILENT_MS = 60_000L

        private val TIMED_OUT = emptyList<InetAddress>()

        /** Threads that wait for the phone's resolver (blocking) and for encrypted DNS: daemons, reused. */
        private val WAITERS = Executors.newCachedThreadPool { r -> Thread(r, "dns-course").apply { isDaemon = true } }
        /** Client for the encrypted DNS requests: short timeouts, addresses raced (CX-18). */
        internal fun newClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS)
            .dns(Dns.SYSTEM)
            // VP-5: the same rule as the shared client
            .addInterceptor(Http.KillSwitch)
            .fastFallback(true)
            .build()

        val DEFAULT_ENDPOINTS = listOf(
            "https://1.1.1.1/dns-query",
            "https://8.8.8.8/resolve",
            "https://9.9.9.9:5053/dns-query",
        )

        fun sinkhole(a: InetAddress): Boolean = a.isAnyLocalAddress || a.isLoopbackAddress

        private val V4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        fun isIpLiteral(s: String): Boolean = V4.matches(s) || (s.contains(':') && s.all { it.isLetterOrDigit() || it == ':' || it == '.' })
    }
}
