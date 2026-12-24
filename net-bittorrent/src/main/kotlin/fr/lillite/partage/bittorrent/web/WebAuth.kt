package fr.lillite.partage.bittorrent.web

import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/** What a route asks of its caller (LE-2). */
enum class Right { PUBLIC, READ, WRITE, ADMIN }

/** How a caller proved who they are (LE-11, written in the sign-in log). */
enum class AuthMethod { PASSWORD, PASSWORD_AND_CODE, API_KEY, TRUSTED_NETWORK, SESSION }

/** A signed-in caller: [full] = every right of the account, false = read only (guest, read-only key). */
data class Caller(val full: Boolean, val method: AuthMethod, val byCookie: Boolean) {
    fun allows(r: Right): Boolean = when (r) {
        Right.PUBLIC, Right.READ -> true

        Right.WRITE -> full

        // LE-7: a trusted network never reaches the administration (settings, keys)
        Right.ADMIN -> full && method != AuthMethod.TRUSTED_NETWORK
    }
}

/** An API key (LE-5): its secret, and full rights or read only. */
class ApiKey(val secret: String, val full: Boolean)

/** One sign-in attempt, for the log and the phone's alert (CF-84, LE-11). */
data class WebLogin(val at: Long, val address: String, val outcome: Outcome, val guest: Boolean, val method: AuthMethod?) {
    enum class Outcome { OK, BAD_PASSWORD, BAD_CODE, BAD_KEY, LOCKED }
}

/** Who may sign in, and with what (LE-5..LE-11). */
data class WebAccess(
    /** In clear, for tests and the old settings; the app gives [passwordHash] instead and leaves this empty. */
    val password: String = "",
    val guestPassword: String? = null,
    /** CF-84: checks a one-time code for the full (true) or guest (false) account; null = no code asked. */
    val codeCheck: ((code: String, full: Boolean) -> Boolean)? = null,
    val apiKeys: List<ApiKey> = emptyList(),
    /** LE-6: a caller outside these networks gets 403 before anything is read. */
    val allowed: List<Cidr> = Cidr.LOCAL,
    /** LE-7: callers from these networks are signed in without a password (never as administrators). */
    val trusted: List<Cidr> = emptyList(),
    /** LE-6: names the Host header may give besides IP addresses, localhost and « .local » (« *.lan » for a whole suffix). */
    val hosts: List<String> = emptyList(),
    /** The full account's password as a slow hash only (PBKDF2, like qBittorrent); wins over [password]. */
    val passwordHash: PasswordHash? = null,
    /** The guest's, the same way; wins over [guestPassword]. */
    val guestHash: PasswordHash? = null,
) {
    init {
        require(passwordHash != null || password.length >= MIN_PASSWORD) { "Mot de passe de 8 caractères minimum" }
        require(guestPassword.isNullOrEmpty() || (guestPassword.length >= MIN_PASSWORD && guestPassword != password)) { "Mot de passe invité : 8 caractères minimum, différent de l'autre" }
        require(apiKeys.all { it.secret.length >= MIN_KEY }) { "Clé d'API trop courte" }
    }

    /** The full account's password. */
    fun isFull(clear: String): Boolean = passwordHash?.matches(clear) ?: WebAuth.constantEquals(clear, password)

    /** The guest's password (never when there is none). */
    fun isGuest(clear: String): Boolean = guestHash?.matches(clear) ?: (!guestPassword.isNullOrEmpty() && WebAuth.constantEquals(clear, guestPassword))

    companion object {
        const val MIN_PASSWORD = 8
        const val MIN_KEY = 32

        /** LE-5: 32 random bytes, written as 64 hexadecimal characters. */
        fun newKey(random: SecureRandom = SecureRandom()): String = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    }
}

/**
 * Sessions, keys, the lockout after wrong passwords and the sign-in log (LE-5..LE-11). One
 * instance per server; [access] can change while it runs (new key, new password).
 */
class WebAuth(access: WebAccess, private val onLogin: ((WebLogin) -> Unit)? = null, private val clock: () -> Long = System::currentTimeMillis) {
    private val sessions = ConcurrentHashMap<String, Pair<Long, Caller>>()
    private val failures = ConcurrentHashMap<String, Pair<Int, Long>>()
    private val lockLogged = ConcurrentHashMap<String, Long>()
    private val random = SecureRandom()

    /** Who may sign in; a new value (new password, new key) forgets the Basic passwords already checked. */
    @Volatile var access: WebAccess = access
        set(value) {
            field = value
            basicSeen.forget()
        }

    private val basicSeen = BasicSeen()

    /** LE-6: may this address talk to the server at all? */
    fun reachable(a: InetAddress): Boolean = access.allowed.any { it.contains(a) }

    /** Who sent a request: a signed-in caller, nobody, or a wrong API key (401, counted as a failure). */
    sealed interface Identity {
        data class Signed(val caller: Caller) : Identity
        data object Anonymous : Identity
        data object BadKey : Identity
    }

    fun identify(req: HttpRequest): Identity {
        byHeader(req)?.let { return it }
        val sid = req.cookie(COOKIE_API) ?: req.cookie(COOKIE_PAGE)
        if (sid != null) {
            val now = clock()
            sessions.entries.removeIf { now - it.value.first > SESSION_MS }
            sessions[sid]?.let { return Identity.Signed(it.second.copy(byCookie = true)) }
        }
        if (access.trusted.any { it.contains(req.remote) }) return Identity.Signed(Caller(full = true, method = AuthMethod.TRUSTED_NETWORK, byCookie = false))
        return Identity.Anonymous
    }

    private fun keyCaller(k: String, remote: InetAddress): Caller? {
        val ip = remote.hostAddress
        if (locked(ip)) return null
        val key = access.apiKeys.firstOrNull { constantEquals(it.secret, k) }
        if (key == null) {
            fail(ip, WebLogin.Outcome.BAD_KEY, AuthMethod.API_KEY)
            return null
        }
        return Caller(full = key.full, method = AuthMethod.API_KEY, byCookie = false)
    }

    /** No session is opened; a wrong password counts towards the lockout; never with a one-time code asked (it cannot carry one). */
    private fun basicCaller(password: String, remote: InetAddress): Caller? {
        val ip = remote.hostAddress
        if (locked(ip)) return null
        val a = access
        val (full, guest) = basicSeen.check(password, a)
        if ((!full && !guest) || a.codeCheck != null) {
            fail(ip, WebLogin.Outcome.BAD_PASSWORD, AuthMethod.PASSWORD, guest)
            return null
        }
        failures.remove(ip)
        return Caller(full = full, method = AuthMethod.PASSWORD, byCookie = false)
    }

    /** An API key, or a password sent with Basic: signed in, or refused (counted as a failure); null = neither sent. */
    private fun byHeader(req: HttpRequest): Identity? {
        val key = keyOf(req)
        if (key != null) return keyCaller(key, req.remote)?.let { Identity.Signed(it) } ?: Identity.BadKey
        val basic = basicOf(req) ?: return null
        return basicCaller(basic, req.remote)?.let { Identity.Signed(it) } ?: Identity.BadKey
    }

    sealed interface Login {
        data class Ok(val sid: String, val caller: Caller) : Login
        data object Wrong : Login
        data class Locked(val minutes: Long) : Login
    }

    /** Password (and code when asked) → a new session; failures count towards the lockout (LE-11). */
    fun login(remote: InetAddress, password: String, code: String?): Login {
        val ip = remote.hostAddress
        val now = clock()
        val f = failures[ip]
        if (f != null && f.first >= LOCK_AFTER && now - f.second < lockMs(f.first)) {
            if (lockLogged.put(ip, f.second) != f.second) log(ip, WebLogin.Outcome.LOCKED, false, null)
            return Login.Locked(lockMs(f.first) / 60_000)
        }
        // old failures are forgotten, so the table cannot grow without end
        if (failures.size > MAX_FAILURES) {
            failures.entries.removeIf { now - it.value.second > FORGET_MS }
            lockLogged.keys.retainAll(failures.keys)
        }
        val a = access
        val full = a.isFull(password)
        val guest = !full && a.isGuest(password)
        if (!full && !guest) return fail(ip, WebLogin.Outcome.BAD_PASSWORD, AuthMethod.PASSWORD).let { Login.Wrong }
        val check = a.codeCheck
        if (check != null && !check(code.orEmpty(), full)) {
            fail(ip, WebLogin.Outcome.BAD_CODE, AuthMethod.PASSWORD_AND_CODE, guest)
            return Login.Wrong
        }
        failures.remove(ip)
        lockLogged.remove(ip)
        val method = if (check != null) AuthMethod.PASSWORD_AND_CODE else AuthMethod.PASSWORD
        val caller = Caller(full = full, method = method, byCookie = true)
        val sid = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        sessions[sid] = now to caller
        log(ip, WebLogin.Outcome.OK, guest, method)
        return Login.Ok(sid, caller)
    }

    fun logout(req: HttpRequest) {
        (req.cookie(COOKIE_API) ?: req.cookie(COOKIE_PAGE))?.let { sessions.remove(it) }
    }

    /** Every session ends (password or code changed). */
    fun endSessions() = sessions.clear()

    fun locked(ip: String): Boolean {
        val f = failures[ip] ?: return false
        return f.first >= LOCK_AFTER && clock() - f.second < lockMs(f.first)
    }

    private fun fail(ip: String, outcome: WebLogin.Outcome, method: AuthMethod, guest: Boolean = false) {
        val now = clock()
        // keys and Basic count here too, not only login(): old failures are forgotten so the table stays small
        if (failures.size > MAX_FAILURES) {
            failures.entries.removeIf { now - it.value.second > FORGET_MS }
            lockLogged.keys.retainAll(failures.keys)
        }
        failures.compute(ip) { _, old -> ((old?.first ?: 0) + 1) to now }
        log(ip, outcome, guest, method)
    }

    private fun log(ip: String, outcome: WebLogin.Outcome, guest: Boolean, method: AuthMethod?) {
        runCatching { onLogin?.invoke(WebLogin(clock(), ip, outcome, guest, method)) }
    }

    companion object {
        const val COOKIE_PAGE = "sid"

        /** qBittorrent 5 names its cookie SID (LE-14). */
        const val COOKIE_API = "SID"
        const val SESSION_MS = 7L * 24 * 3600_000
        private const val LOCK_AFTER = 5
        private const val MAX_FAILURES = 1_000
        private const val FORGET_MS = 60L * 60_000

        /** Lockout after 5 wrong tries: 1 minute, then doubling up to an hour. */
        fun lockMs(fails: Int): Long = 60_000L * (1L shl (fails - LOCK_AFTER).coerceIn(0, 6)).coerceAtMost(60)

        fun constantEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(a.toByteArray()), MessageDigest.getInstance("SHA-256").digest(b.toByteArray()))
    }
}

/** LE-5: Authorization: Bearer, X-Api-Key, or the apikey parameter. */
private fun keyOf(req: HttpRequest): String? =
    req.headers["authorization"]?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()
        ?: req.headers["x-api-key"]?.trim()
        ?: req.query["apikey"]?.firstOrNull()

/** qBittorrent Web API 2.15.0: the password in « Authorization: Basic » (the user name is not checked); "" when unreadable. */
private fun basicOf(req: HttpRequest): String? {
    val h = req.headers["authorization"]?.takeIf { it.startsWith("Basic ", ignoreCase = true) } ?: return null
    val raw = runCatching { String(java.util.Base64.getDecoder().decode(h.substring(6).trim()), Charsets.UTF_8) }.getOrNull() ?: return ""
    return raw.substringAfter(':', "")
}
