package fr.lillite.partage.i2p

import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Router choices. Bandwidth in KB/s; [sharePercent] of it may carry other people's tunnels. */
data class I2pConfig(
    val samPort: Int = 7656,
    /** HTTP proxy used to reach .i2p sites (search on I2P trackers and indexes). */
    val httpProxyPort: Int = 4444,
    val bandwidthKBps: Int = 512,
    val sharePercent: Int = 50,
    /** Carry tunnels of other I2P users: the network needs it, it costs data and battery. */
    val transit: Boolean = true,
    val ipv6: Boolean = true,
    val logLevel: String = "warn",
    /** Fetch the first router list from the reseed servers when the local one is too short. */
    val reseed: Boolean = true,
    /**
     * CX-49: port of NTCP2 (TCP) and SSU2 (UDP), the only ones I2P opens to the Internet; fixed by
     * the app so that it can be opened on the box. 0 leaves i2pd's own choice.
     */
    val port: Int = 0,
    /**
     * Reseed from this .su3 file or https:// address instead of the reseed servers (when [reseed]
     * is on). Null: the reseed servers built into i2pd.
     */
    val reseedFile: String? = null,
) {
    companion object {
        /** Never created: the reseed asked for when reseeding is off, which fails at once. */
        const val NO_RESEED_FILE = "aucun-reseed.su3"
    }

    /** i2pd command-line options. Only local services, nothing reachable from outside but I2P itself. */
    fun args(dataDir: File): Array<String> = listOfNotNull(
        "--datadir=${dataDir.absolutePath}",
        "--log=file", "--logfile=${File(dataDir, "i2pd.log").absolutePath}", "--loglevel=$logLevel",
        "--sam.enabled=true", "--sam.address=127.0.0.1", "--sam.port=$samPort",
        // Each SAM session (libtorrent's) gets its own thread and io_context instead of the bridge's.
        // With the bridge's (i2pd's default), stopping the router deletes the bridge, and with it the
        // io_context, while the sessions' destinations live on in messages still queued in the
        // transports; a message dropped then posts to the freed io_context and i2pd aborts
        // (« pthread_mutex_lock called on a destroyed mutex », seen on a phone when the app was ended
        // by Android with torrents on I2P).
        "--sam.singlethread=false",
        "--httpproxy.enabled=true", "--httpproxy.address=127.0.0.1", "--httpproxy.port=$httpProxyPort",
        "--socksproxy.enabled=false", "--http.enabled=false", "--bob.enabled=false", "--i2cp.enabled=false",
        "--i2pcontrol.enabled=false", "--upnp.enabled=false",
        "--bandwidth=${bandwidthKBps.coerceIn(12, 1_000_000)}", "--share=${sharePercent.coerceIn(0, 100)}",
        // NTCP2 and SSU2 take this port when theirs is left at 0 (i2pd's defaults)
        if (port in 1..65535) "--port=$port" else null,
        // On/off switches of i2pd take no value: present means on. A wrong option makes i2pd exit
        // the whole process, hence the fixed list and the test of it.
        if (!transit) "--notransit" else null,
        if (ipv6) "--ipv6" else null,
        "--reseed.verify=true",
        if (!reseed) "--reseed.threshold=0" else null,
        // i2pd also reseeds at start when it knows too few floodfills, whatever the threshold, and
        // does so on the calling thread (the CI test hung an hour on a reseed server that never
        // answered). A reseed file that does not exist is tried first and nothing else: no network.
        // Never an empty value (« --reseed.urls= »): Boost rejects it and i2pd exits the process.
        if (!reseed) "--reseed.file=${File(dataDir, NO_RESEED_FILE).absolutePath}" else null,
        reseedFile?.takeIf { reseed && it.isNotBlank() }?.let { "--reseed.file=$it" },
    ).toTypedArray()
}

/** Router state for the screens. */
data class I2pStatus(
    val networkOk: Boolean,
    val uptimeSeconds: Long,
    val inKBps: Long,
    val outKBps: Long,
    val inboundTunnels: Int,
    val outboundTunnels: Int,
    val transitTunnels: Int,
    val tunnelSuccessPercent: Int,
    val knownRouters: Int,
    val samReady: Boolean,
    val received: Long,
    val sent: Long,
    /** CX-56: i2pd's RouterStatus in IPv4 (the box's forwarding) and in IPv6: [OK], [FIREWALLED] or [UNKNOWN]. */
    val statusV4: Int = UNKNOWN,
    val statusV6: Int = UNKNOWN,
    /** i2pd's RouterError: [ERROR_NONE], [ERROR_OFFLINE] (told by the app that the phone has no network)… */
    val error: Int = ERROR_NONE,
    /** The app has told the router that the phone has no network ([I2pRouter.setOnline]): it sends nothing. */
    val offline: Boolean = false,
) {
    /** Ready for torrents: the SAM bridge answers and tunnels exist both ways. */
    val ready: Boolean get() = samReady && inboundTunnels > 0 && outboundTunnels > 0

    /** The phone's clock is too far from the routers' time: I2P refuses it until the clock is right. */
    val clockSkew: Boolean get() = error == ERROR_CLOCK_SKEW

    companion object {
        const val OK = 0
        const val FIREWALLED = 1
        const val UNKNOWN = 2

        /** RouterError of i2pd (RouterContext.h): none, clock skew, offline, symmetric NAT, full cone NAT, no descriptors. */
        const val ERROR_NONE = 0
        const val ERROR_CLOCK_SKEW = 1
        const val ERROR_OFFLINE = 2

        /** RouterStatus of i2pd: 0 OK, 1 firewalled, 2 unknown, 3 proxy, 4 mesh. */
        fun from(v: LongArray) = I2pStatus(
            networkOk = v[0] == 0L || v[1] == 0L,
            uptimeSeconds = v[3], inKBps = v[4] / 1024, outKBps = v[5] / 1024,
            inboundTunnels = v[6].toInt(), outboundTunnels = v[7].toInt(), transitTunnels = v[8].toInt(),
            tunnelSuccessPercent = v[9].toInt(), knownRouters = v[10].toInt(), samReady = v[11] != 0L,
            received = v[12], sent = v[13],
            statusV4 = v[0].toInt(), statusV6 = v[1].toInt(), error = v[2].toInt(),
        )
    }
}

/** Starts the built-in router (once per process) and reads its state. */
object I2pRouter {
    /** Returned by [start] while i2pd is still starting (a reseed server that is slow to answer). */
    const val STARTING = "démarrage en cours"

    /** Given to onDone when a stop asked during the start stopped the router right after it. */
    const val STOPPED = "arrêté à la demande pendant le démarrage"

    /** Default wait of [start] before it returns [STARTING] and lets the start finish alone. */
    const val START_WAIT_MS = 30_000L

    @Volatile var running = false
        private set

    /** True while i2pd starts on its own thread (it may reseed there, for up to a minute per server). */
    @Volatile var starting = false
        private set

    /** Reason of the last start that failed, null after a good one. */
    @Volatile var lastError: String? = null
        private set

    private val lock = Any()
    private var initialized = false
    private var stopWhenStarted = false

    /**
     * Null when started, [STARTING] when i2pd is still starting after [waitMs] (it goes on alone,
     * [onDone] says how it ended), else the reason. The start runs on a thread of its own: i2pd may
     * reseed on it, and before the 0002 fix a reseed server that never answered held it, and with
     * it every [stop], forever.
     */
    fun start(
        dataDir: File,
        config: I2pConfig = I2pConfig(),
        waitMs: Long = START_WAIT_MS,
        onDone: (String?) -> Unit = {},
    ): String? {
        val done = CountDownLatch(1)
        var result: String? = null
        synchronized(lock) {
            if (running) return null
            // a newer start wins over a stop asked while the first one was still running
            if (starting) { stopWhenStarted = false; return STARTING }
            starting = true
            stopWhenStarted = false
            thread(name = "i2pd-native-start", isDaemon = true) {
                var r = runCatching { nativeStart(dataDir, config) }.getOrElse { it.message ?: it.toString() }
                synchronized(lock) {
                    starting = false
                    lastError = r
                    if (r == null) {
                        running = true
                        // the network was lost while i2pd started: said now (i2pd starts online)
                        if (!wantOnline) runCatching { I2pdNative.setOnline(false) }
                        // a stop asked while starting is done now, and said to the caller
                        if (stopWhenStarted) { stopLocked(); r = STOPPED }
                    }
                }
                result = r
                done.countDown()
                runCatching { onDone(r) }
            }
        }
        return if (done.await(waitMs, TimeUnit.MILLISECONDS)) result else STARTING
    }

    /** Called on the start thread only, one at a time. */
    private fun nativeStart(dataDir: File, config: I2pConfig): String? {
        dataDir.mkdirs()
        // i2pd initialises once per process: after a start that failed, only the start is tried again
        if (!initialized) {
            I2pdNative.init(dataDir.absolutePath, config.args(dataDir))?.let { return it }
            initialized = true
        }
        return I2pdNative.start()
    }

    /** Stops the router; while it is still starting, returns at once and stops it once started. */
    fun stop() {
        synchronized(lock) {
            if (starting) {
                stopWhenStarted = true
                return
            }
            stopLocked()
        }
    }

    private fun stopLocked() {
        if (!running) return
        I2pdNative.stop()
        running = false
    }

    /**
     * Whether the phone has a network, as i2pd's Android app tells it: offline, i2pd sends nothing
     * and stops judging the routers it cannot reach (it would forget most of them during a network
     * loss); online again, it tests its addresses and reachability anew. Kept for a router still
     * starting and given to it once it runs.
     */
    fun setOnline(online: Boolean) {
        synchronized(lock) {
            wantOnline = online
            if (running) I2pdNative.setOnline(online)
        }
    }

    /**
     * After the phone moved to another network: i2pd tests its new addresses and reachability at
     * once (offline then online again), instead of keeping those of the old network for an hour.
     */
    fun networkChanged() {
        synchronized(lock) {
            wantOnline = true
            if (!running) return
            I2pdNative.setOnline(false)
            I2pdNative.setOnline(true)
        }
    }

    /** What the app last said of the network; given to the router when its start ends. */
    @Volatile private var wantOnline = true

    fun status(): I2pStatus? {
        if (!running) return null
        val v = LongArray(14)
        return if (I2pdNative.status(v)) I2pStatus.from(v).copy(offline = !wantOnline) else null
    }

    /** True when a SAM bridge answers on [port] (built-in router or another I2P app). */
    fun samAnswers(port: Int = 7656, timeoutMs: Int = 2000): Boolean = samAnswers("127.0.0.1", port, timeoutMs)

    /** True when a SAM bridge answers at [host]:[port], such as another I2P app given as proxy. */
    fun samAnswers(host: String, port: Int, timeoutMs: Int = 2000): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), timeoutMs)
            s.soTimeout = timeoutMs
            s.getOutputStream().write("HELLO VERSION MIN=3.1 MAX=3.3\n".toByteArray())
            val reply = s.getInputStream().bufferedReader().readLine().orEmpty()
            reply.startsWith("HELLO REPLY") && "RESULT=OK" in reply
        }
    }.getOrDefault(false)
}
