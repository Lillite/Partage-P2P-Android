package fr.lillite.partage.core

/**
 * Reading Android's StrictMode reports (DG-7). A peer-to-peer app talks in clear on purpose (DHT,
 * UPnP, Kad and eD2k over UDP, BitTorrent and eD2k over TCP), so a « cleartext » report is only
 * worth an anomaly when it is plain web traffic (HTTP on port 80 or 8080). Everything here reads
 * text only: no Android type, usable by the desktop version too.
 */
object StrictModeText {
    /**
     * PF-D1: StrictMode watches debuggable builds always, and the optimised (published) build
     * while the detailed log is on, so switching the published APK to it loses no diagnosis.
     */
    fun wanted(debuggable: Boolean, detailedLog: Boolean): Boolean = debuggable || detailedLog

    /**
     * Cleartext detection is asked of Android 10 (API 29) and later only. On Android 9 the system
     * itself sends each report to the app's process without checking that the process is attached:
     * a report for a process of the app that just stopped, or that is still starting (the I2P one
     * shares the app's uid), makes the whole system restart (a null IApplicationThread in
     * ActivityManagerService, fixed by Android 10). The other checks stay.
     */
    fun cleartextCheck(sdk: Int): Boolean = sdk >= ANDROID_10

    private const val ANDROID_10 = 29


    /**
     * Protocol and destination port of the first packet in a cleartext report; [tracker] when it is a
     * BitTorrent request to an HTTP tracker (DG-38): many public trackers have no HTTPS at all;
     * [peer] when it carries something else than an HTTP request (DG-57): a peer listening on a web port.
     */
    data class Packet(val protocol: String, val port: Int, val tracker: Boolean = false, val peer: Boolean = false)

    private val DUMP_LINE = Regex("0x[0-9A-Fa-f]{8}((?: {1,3}[0-9A-Fa-f]{2}){1,16})")

    /** Reads the packet dump Android puts in the violation's message; null when there is none. */
    fun packet(message: String?): Packet? {
        if (message == null) return null
        val bytes = DUMP_LINE.findAll(message).flatMap { m -> m.groupValues[1].trim().split(Regex(" +")).asSequence() }
            .take(HEAD_BYTES).map { it.toInt(16) }.toList()
        if (bytes.size < 20) return null
        val (proto, l4) = when (bytes[0] ushr 4) {
            4 -> bytes[9] to (bytes[0] and 0x0F) * 4
            6 -> bytes[6] to 40
            else -> return null
        }
        if (bytes.size < l4 + 4) return null
        val port = (bytes[l4 + 2] shl 8) or bytes[l4 + 3]
        val text = if (proto == 6) segmentText(bytes, l4) else ""
        val protocol = when (proto) {
            6 -> "TCP"
            17 -> "UDP"
            else -> "IP/$proto"
        }
        return Packet(
            protocol, port,
            tracker = TRACKER_REQUEST.containsMatchIn(text.lineSequence().first()),
            peer = port in WEB_PORTS && text.isNotEmpty() && !HTTP_REQUEST.containsMatchIn(text),
        )
    }

    /** What the TCP segment starting at [l4] carries, one character per byte; empty when the dump stops before. */
    private fun segmentText(bytes: List<Int>, l4: Int): String {
        val data = l4 + ((bytes.getOrNull(l4 + 12) ?: return "") ushr 4) * 4
        return bytes.drop(data).joinToString("") { it.toChar().toString() }
    }
    private val HTTP_REQUEST = Regex("^(?:GET|POST|HEAD|PUT|DELETE|OPTIONS|PATCH|CONNECT|TRACE) ")

    /** « GET …announce?…info_hash=… » or the same with « scrape ». */
    private val TRACKER_REQUEST = Regex("^GET /\\S*(?:announce|scrape)\\S*[?&]info_hash=")

    /** Enough for the headers and the start of a tracker request; the rest of the packet is not needed. */
    private const val HEAD_BYTES = 512

    /**
     * The throttle's key: peers use random ports, so only well-known ports (DHT 6881, SSDP 1900,
     * NAT-PMP 5351, eD2k 4661-4672) keep their own line; every other port shares one per protocol.
     */
    fun throttleKey(p: Packet?): String = when {
        p == null -> "?"
        p.tracker -> "tracker"
        p.port in KNOWN_PORTS -> "${p.protocol}/${p.port}"
        else -> "${p.protocol}/autre"
    }
    private val KNOWN_PORTS = setOf(6881, 1900, 5351, 4661, 4662, 4665, 4672, 25401, 42069)

    /** True for plain web traffic, the one kind of cleartext worth fixing. */
    fun isPlainWeb(p: Packet?): Boolean = p != null && p.protocol == "TCP" && p.port in WEB_PORTS && !p.tracker && !p.peer
    private val WEB_PORTS = setOf(80, 8080)

    /** What a VM-policy violation means, in a few words, by its class name. */
    fun meaning(violation: String): String = when (violation) {
        "LeakedClosableViolation", "LeakedRegistrationObjectsViolation", "InstanceCountViolation" -> "ressource non fermée ou fuite"
        "CleartextNetworkViolation" -> "trafic web non chiffré"
        "FileUriExposedViolation" -> "lien file:// donné à une autre appli"
        "ContentUriWithoutPermissionViolation" -> "lien content:// donné sans permission"
        "UnsafeIntentLaunchViolation" -> "intent d'origine inconnue relancé"
        "IncorrectContextUseViolation" -> "contexte Android mal utilisé"
        "UntaggedSocketViolation" -> "socket sans étiquette de trafic"
        else -> "mauvaise pratique signalée par Android"
    }

    /** At most one line per key and per [periodMs]: expected cleartext is noted, not flooded. */
    class Throttle(private val periodMs: Long = 60_000, private val clock: () -> Long = System::currentTimeMillis) {
        private val last = HashMap<String, Long>()
        @Synchronized fun allow(key: String): Boolean {
            val now = clock()
            val prev = last[key]
            if (prev != null && now - prev < periodMs) return false
            last[key] = now
            if (last.size > 256) last.entries.removeIf { now - it.value >= periodMs }
            return true
        }
    }

    // ---- DG-25 : violations du système, sans code de l'appli ----

    /** Nos paquets : une pile qui en contient un concerne l'appli. */
    private val OURS = listOf("fr.lillite.", "org.dkf.", "org.libtorrent4j.", "com.frostwire.")

    /** Composants ajoutés par les fabricants de téléphones (OnePlus/Oppo, Xiaomi, Samsung, Huawei, Honor, Vivo, Transsion). */
    private val VENDORS = listOf(
        "com.oplus.", "com.coloros.", "com.oppo.", "com.heytap.", "com.miui.", "com.xiaomi.", "miui.", "com.samsung.",
        "com.sec.", "com.huawei.", "com.hihonor.", "com.vivo.", "com.transsion.",
    )

    /**
     * Le composant du fabricant à l'origine d'une violation dont la pile ([frames] : « classe.méthode »)
     * ne contient aucun code de l'appli ; null quand l'appli y est, ou qu'aucun fabricant n'y figure.
     */
    fun vendorOrigin(frames: List<String>): String? {
        if (frames.any { f -> OURS.any { f.startsWith(it) } }) return null
        val f = frames.firstOrNull { fr -> VENDORS.any { fr.startsWith(it) } } ?: return null
        return f.substringBeforeLast('.')
    }

    sealed interface Tally {
        /** La première : notée en entier, avec sa pile. */
        data object First : Tally

        /** Comptée en silence. */
        data object Silent : Tally

        /** La période est passée : [count] violations depuis la dernière ligne. */
        data class Summary(val count: Int, val minutes: Long) : Tally
    }

    /** Une ligne par composant au plus toutes les [periodMs], avec le nombre de violations depuis la précédente. */
    class VendorTally(private val periodMs: Long = 10 * 60_000L, private val clock: () -> Long = System::currentTimeMillis) {
        private val since = HashMap<String, Long>()
        private val count = HashMap<String, Int>()

        @Synchronized fun record(key: String): Tally {
            val now = clock()
            val start = since[key]
            if (start == null) { since[key] = now; count[key] = 0; return Tally.First }
            val n = (count[key] ?: 0) + 1
            if (now - start < periodMs) { count[key] = n; return Tally.Silent }
            since[key] = now; count[key] = 0
            return Tally.Summary(n, (now - start) / 60_000L)
        }
    }
}
