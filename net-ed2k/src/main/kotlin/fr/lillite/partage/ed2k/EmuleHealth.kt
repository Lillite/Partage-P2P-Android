package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts

/** EM-10: how a point of the eMule health check stands. */
enum class HealthLevel(private val labelKey: String) {
    GOOD("ed2k.healthLevel.good.label"),
    INFO("ed2k.emuleHealth.savoir"),
    FIX("ed2k.emuleHealth.corriger"),
    ;

    val label: String get() = Texts.get(labelKey)
}

/** EM-14: one-tap fixes. The screen shows an action only when it can run it. */
enum class HealthAction(private val labelKey: String) {
    START("ed2k.emuleHealth.demarrerEmule"),
    ALLOW_MOBILE("ed2k.emuleHealth.autoriserDonneesMobiles"),
    RECONNECT("ed2k.healthAction.reconnect.label"),
    RETRY_PORTS("ed2k.emuleHealth.reessayerOuverturePort"),
    TEST_PORTS("ed2k.healthAction.testPorts.label"),
    UPDATE_SERVER_LIST("ed2k.emuleHealth.mettreJourListe"),
    RELOAD_KAD("ed2k.emuleHealth.rechargerContactsKad"),
    UPDATE_IP_FILTER("ed2k.emuleHealth.mettreJourFiltre"),
    PICK_FOLDER("ed2k.emuleHealth.choisirDossier"),
    ENABLE_UPLOAD("ed2k.emuleHealth.activerEnvoi"),
    VPN_HELP("ed2k.healthAction.vpnHelp.label"),
    RECOMMENDED("ed2k.emuleHealth.reglagesRecommandes"),
    ;

    val label: String get() = Texts.get(labelKey)
}

/**
 * One point of the check: [simple] says it in plain words (EM-13), [technical] keeps the details
 * underneath, [action] fixes it in one tap when there is a fix.
 */
data class HealthPoint(
    val id: String,
    val level: HealthLevel,
    val title: String,
    val simple: String,
    val technical: String = "",
    val action: HealthAction? = null,
)

/** EM-12: the sentence at the top of the screen and of the eMule tab's banner. */
data class HealthSummary(val level: HealthLevel, val text: String)

/** What the check looks at: the engine's state plus what only the app knows. */
data class HealthInput(
    /** eD2k servers or Kad switched on in the settings. */
    val enabled: Boolean,
    val serversOn: Boolean,
    val kadOn: Boolean,
    /** Why the app keeps eMule paused here (mobile data, VPN down, quota…), null when it may run. */
    val pausedReason: String? = null,
    /** eMule is paused only because mobile data is not allowed: one tap allows it. */
    val pausedForMobile: Boolean = false,
    val onMobileData: Boolean = false,
    /** eMule is bound to the VPN (« Lier eMule au VPN »). */
    val viaVpn: Boolean = false,
    /** Null when the engine is not built yet. */
    val state: Ed2kState? = null,
    /** Milliseconds since eMule started (0 when stopped): the first minutes are « connecting ». */
    val sinceStartMs: Long = 0,
    val lastPortTest: PortTestResult? = null,
    val ipFilterOn: Boolean = true,
    val ipFilterRanges: Int = 0,
    val folderWritable: Boolean = true,
    val freeBytes: Long = Long.MAX_VALUE,
    val minFreeBytes: Long = 0,
    val uploadOn: Boolean = true,
    /** Phone clock minus the time of a server on the Internet, seconds; null when unknown. */
    val clockSkewSeconds: Long? = null,
    /** Ed2kEngine.retryPortMapping and reconnectServer are available (connection specification, lot 2). */
    val portActions: Boolean = false,
) {
    /** eMule is switched on, allowed here, and its engine runs. */
    val runningHere: Boolean get() = enabled && pausedReason == null && state?.running == true
}

/**
 * EM-10 to EM-13: the eMule health check, in plain words. Plain Kotlin: the screen gives the
 * input every 2 s while it is visible and shows the points; nothing here acts on the engine.
 */
object EmuleHealth {
    /** Before this, no server and no Kad contact is « still connecting », not a problem. */
    const val CONNECTING_MS = 120_000L
    const val CLOCK_SKEW_S = 300L

    val HIGH_ID: String get() = Texts.get("ed2k.emuleHealth.autresClientsPeuvent")
    val LOW_ID: String get() = Texts.get("ed2k.emuleHealth.peuxTelechargerMais")
    val CGNAT: String get() = Texts.get("ed2k.emuleHealth.operateurPartageTon")
    val KAD: String get() = Texts.get("ed2k.emuleHealth.kadReseauEmule")

    fun check(i: HealthInput): List<HealthPoint> {
        val s = i.state
        val p = mutableListOf(ConnectionPoints.engine(i, s))
        if (!i.runningHere || s == null) return p + DevicePoints.storage(i)
        val early = i.sinceStartMs in 0 until CONNECTING_MS
        if (i.serversOn) p += ConnectionPoints.servers(i, s, early)
        if (i.kadOn) p += ConnectionPoints.kad(i, s, early)
        p += PortPoints.portsPoint(i, s)
        p += ConnectionPoints.portTest(i)
        p += DevicePoints.ipFilter(i)
        p += DevicePoints.upload(i)
        DevicePoints.clock(i)?.let { p += it }
        return p + DevicePoints.storage(i)
    }

    /** EM-12: one sentence for the top of the screen and the banner. */
    fun summary(i: HealthInput, points: List<HealthPoint> = check(i)): HealthSummary {
        val s = i.state
        val fix = points.any { it.level == HealthLevel.FIX }
        return when {
            !i.enabled -> HealthSummary(HealthLevel.INFO, Texts.get("ed2k.emuleHealth.emuleCoupe"))
            i.pausedReason != null -> HealthSummary(HealthLevel.FIX, Texts.get("ed2k.emuleHealth.emulePause", i.pausedReason))
            s == null || !s.running -> HealthSummary(HealthLevel.FIX, Texts.get("ed2k.emuleHealth.emuleArrete"))
            isolated(s) -> isolatedSummary(i)
            s.reachability == Reachability.OPEN -> if (fix) HealthSummary(HealthLevel.FIX, Texts.get("ed2k.emuleHealth.emuleMarchePoint")) else HealthSummary(HealthLevel.GOOD, "eMule marche bien")
            else -> HealthSummary(if (fix) HealthLevel.FIX else HealthLevel.INFO, Texts.get("ed2k.emuleHealth.emuleMarcheMoins"))
        }
    }

    /** Neither a server nor a Kad contact. */
    private fun isolated(s: Ed2kState) = s.server == null && (s.kad?.contacts ?: 0) == 0

    private fun isolatedSummary(i: HealthInput) =
        if (i.sinceStartMs in 0 until CONNECTING_MS) HealthSummary(HealthLevel.INFO, Texts.get("ed2k.emuleHealth.connexion")) else HealthSummary(HealthLevel.FIX, Texts.get("ed2k.emuleHealth.emuleTrouveAucun"))

    private val IPV4 = Regex("""\b(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}\b""")
    private val IPV6 = Regex("""\b(?:[0-9a-fA-F]{1,4}:){2,7}[0-9a-fA-F]{0,4}\b""")

    /** EM-16: addresses masked (the first two numbers of an IPv4 kept, to tell a box from a VPN). */
    fun mask(text: String, nickname: String = ""): String {
        var t = IPV4.replace(text) { "${it.groupValues[1]}.${it.groupValues[2]}.x.x" }
        t = IPV6.replace(t) { "x:x:x:x" }
        if (nickname.isNotBlank()) t = t.replace(nickname, "(pseudo)")
        return t
    }

    /** EM-16: the plain-text diagnostic copied by « Copier le diagnostic », addresses and nickname masked. */
    fun report(i: HealthInput, extra: List<String> = emptyList(), nickname: String = ""): String {
        val points = check(i)
        val sb = StringBuilder()
        sb.append(Texts.get("ed2k.emuleHealth.etatEmule")).append(summary(i, points).text).append('\n')
        for (pt in points) {
            sb.append("[").append(pt.level.label).append("] ").append(pt.title).append(" : ").append(pt.simple)
            if (pt.technical.isNotEmpty()) sb.append(" (").append(pt.technical).append(')')
            sb.append('\n')
        }
        extra.forEach { sb.append(it).append('\n') }
        return mask(sb.toString().trimEnd(), nickname)
    }
}

/**
 * EM-18: gentle self-repair. Decides, from the state, when the app should try again by itself:
 * no server for 3 min while the list has some, or Kad without a contact for 2 min. Each repair at
 * most once every 10 min, so that servers never see us hammering (anti-ban).
 */
class EmuleSelfRepair(private val minGapMs: Long = 10 * 60_000L) {
    enum class Repair { RECONNECT, RELOAD_KAD }

    private var noServerSince = -1L
    private var noKadSince = -1L
    private val last = mutableMapOf<Repair, Long>()

    /** Repairs due at [now] for [state]; the caller runs them and writes them to the journal. */
    fun due(now: Long, state: Ed2kState, serversOn: Boolean, kadOn: Boolean): List<Repair> {
        if (!state.running) {
            noServerSince = -1
            noKadSince = -1
            return emptyList()
        }
        val out = mutableListOf<Repair>()
        noServerSince = since(serversOn && state.server == null && state.knownServers > 0, noServerSince, now)
        if (noServerSince >= 0 && now - noServerSince >= 3 * 60_000L && ready(Repair.RECONNECT, now)) out += Repair.RECONNECT
        noKadSince = since(kadOn && state.kad?.contacts == 0, noKadSince, now)
        if (noKadSince >= 0 && now - noKadSince >= 2 * 60_000L && ready(Repair.RELOAD_KAD, now)) out += Repair.RELOAD_KAD
        out.forEach { last[it] = now }
        return out
    }

    /** When the problem started: kept while it lasts, -1 once it is gone. */
    private fun since(problem: Boolean, start: Long, now: Long) = when {
        !problem -> -1L
        start < 0 -> now
        else -> start
    }

    private fun ready(r: Repair, now: Long) = last[r]?.let { now - it >= minGapMs } ?: true
}
