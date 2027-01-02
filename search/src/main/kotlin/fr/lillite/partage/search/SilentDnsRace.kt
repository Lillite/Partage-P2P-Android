package fr.lillite.partage.search

import fr.lillite.partage.core.Journal
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * DG-80: the phone's resolver, raced against encrypted DNS once it has been silent for [grace]
 * (at once while the network is known to be silent). The caller ([FallbackDns]) decides which names
 * may be asked at all: this class never sees a name that may not leave.
 */
internal class SilentDnsRace(private val grace: Long, private val clock: () -> Long) {
    /** Until when the network's DNS is known to be silent (0: not known to be). */
    @Volatile private var silentUntil = 0L

    /** Another network, another DNS: its silence is not assumed. */
    fun forget() {
        silentUntil = 0L
    }

    /** The phone's answer and, when encrypted DNS was asked ([asked]), what it said. */
    class Outcome(val first: List<InetAddress>?, val found: FallbackDns.Found?, val asked: Boolean)

    /**
     * [phone]: the phone's resolver (blocking); [kept]: an encrypted answer still in memory; [ask]:
     * encrypted DNS. A late answer of the phone is still taken; a sinkhole is never a usable answer.
     */
    fun run(
        hostname: String,
        phone: () -> List<InetAddress>?,
        kept: () -> FallbackDns.Found?,
        ask: () -> FallbackDns.Found?,
    ): Outcome {
        val mine = CompletableFuture.supplyAsync({ phone() }, WAITERS)
        val wait = if (silentUntil > clock()) 0L else grace
        val quick = waitFor(hostname) { mine.get(wait, TimeUnit.MILLISECONDS) }
        if (quick !== TIMED_OUT) {
            if (wait > 0 || usable(quick)) silentUntil = 0L
            return Outcome(quick, null, false)
        }
        if (wait > 0) {
            silentUntil = clock() + SILENT_MS
            Journal.i("DNS", "$hostname : le DNS du réseau ne répond pas après $grace ms, DNS chiffré demandé en même temps")
        }
        kept()?.let { return Outcome(null, it, true) }
        return both(hostname, mine, CompletableFuture.supplyAsync({ ask() }, WAITERS))
    }

    /** The first usable answer; when one side has nothing, the other is waited for to its own end. */
    private fun both(
        hostname: String,
        mine: CompletableFuture<List<InetAddress>?>,
        theirs: CompletableFuture<FallbackDns.Found?>,
    ): Outcome {
        val done = CompletableFuture<Outcome>()
        mine.whenComplete { a, e ->
            if (e == null && usable(a)) {
                silentUntil = 0L
                done.complete(Outcome(a, null, true))
            } else {
                theirs.whenComplete { f, _ -> done.complete(Outcome(if (e == null) a else null, f, true)) }
            }
        }
        theirs.whenComplete { f, _ -> if (f != null) done.complete(Outcome(null, f, true)) }
        return waitFor(hostname) { done.get() }
    }

    /**
     * [get], its timeout read as [TIMED_OUT], its failure rethrown as the lookup's own, an
     * interruption as an I/O error for OkHttp (the interruption kept).
     */
    // The timeout is an answer here (the phone is silent), not an error to keep.
    @Suppress("SwallowedException")
    private fun <T> waitFor(hostname: String, get: () -> T): T = try {
        get()
    } catch (e: TimeoutException) {
        @Suppress("UNCHECKED_CAST")
        TIMED_OUT as T
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw java.io.InterruptedIOException(hostname).apply { initCause(e) }
    }

    companion object {
        /**
         * How long the phone's DNS is waited for alone. The slowest links of the RD laboratory
         * (satellite, 3G with losses) answer well within it; measured by the RD robot.
         */
        const val GRACE_MS = 1_500L

        /** How long a silent network's DNS is not waited for alone again. */
        const val SILENT_MS = 60_000L

        private val TIMED_OUT = emptyList<InetAddress>()

        /** Threads that wait for the phone's resolver (blocking) and for encrypted DNS: daemons, reused. */
        private val WAITERS = Executors.newCachedThreadPool { r -> Thread(r, "dns-course").apply { isDaemon = true } }

        fun usable(a: List<InetAddress>?) = !a.isNullOrEmpty() && a.none(FallbackDns::sinkhole)
    }
}
