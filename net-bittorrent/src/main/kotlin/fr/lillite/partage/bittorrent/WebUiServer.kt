package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.readUpTo
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Remote control from a computer on the same network: a page listing the torrents with
 * their speeds, and buttons to add a magnet, pause, resume, delete and switch the turtle mode.
 * Protected by a password; the session cookie is random and HttpOnly. Plain HTTP, so
 * meant for a trusted home network.
 */
class WebUiServer(
    private val engine: TorrentEngine,
    port: Int,
    private val password: String,
    bindAll: Boolean = true,
    /** Other networks shown on the same page (eMule), each with its own links and actions. */
    private val others: List<fr.lillite.partage.core.TransferEngine> = emptyList(),
    /** Guest account (eMule's low-rights web user): sees the list and speeds, changes nothing. */
    private val guestPassword: String? = null,
    /** CF-84: secret of the authenticator app; when set, a one-time code is asked after the password. */
    private val totpSecret: String? = null,
    /** CF-84: every sign-in attempt (address, time, outcome), for the log and the phone's alert. */
    private val onLogin: ((fr.lillite.partage.core.security.LoginEvent) -> Unit)? = null,
) : AutoCloseable {
    init {
        require(password.length >= 8) { "Mot de passe de 8 caractères minimum" }
        require(guestPassword.isNullOrEmpty() || (guestPassword.length >= 8 && guestPassword != password)) { "Mot de passe invité : 8 caractères minimum, différent de l'autre" }
    }

    private val server = ServerSocket(port, 50, if (bindAll) null else InetAddress.getLoopbackAddress())
    private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "web-ui").apply { isDaemon = true } }
    /** Session id -> (time it was created, full rights); a session lasts [SESSION_MS]. */
    private val sessions = ConcurrentHashMap<String, Pair<Long, Boolean>>()
    private val failures = ConcurrentHashMap<String, Pair<Int, Long>>()
    private val json = Json { encodeDefaults = true }
    @Volatile private var open = true
    /** Time step of the last one-time code accepted: a code is never accepted twice. */
    /** Step of the last one-time code accepted, per account (full, guest): a code never serves twice. */
    private val lastTotpStep = HashMap<Boolean, Long>()
    /** Lockouts already written to the log (ip → start of the lockout): one line per lockout, not per request. */
    private val lockLogged = java.util.concurrent.ConcurrentHashMap<String, Long>()

    val port: Int get() = server.localPort

    init { Thread({ loop() }, "web-ui-accept").apply { isDaemon = true }.start() }

    override fun close() { open = false; runCatching { server.close() }; pool.shutdownNow() }

    private fun loop() {
        while (open) {
            val s = try { server.accept() } catch (_: SocketException) { break }
            pool.execute { s.use { runCatching { serve(it) } } }
        }
    }

    @Serializable data class Row(val id: String, val net: String, val name: String, val state: String, val progress: Float, val size: Long, val down: Long, val up: Long, val peers: Int, val seeds: Int, val eta: Long?, val ratio: Double)
    @Serializable data class Snapshot(val torrents: List<Row>, val down: Long, val up: Long, val turtle: Boolean, val admin: Boolean = true)

    private fun serve(socket: Socket) {
        socket.soTimeout = 15_000
        val input = BufferedInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        val line = readLine(input) ?: return
        val headers = HashMap<String, String>()
        // Browsers send about fifteen headers: past [MAX_HEADERS] they are read but not kept,
        // and past [MAX_HEAD_BYTES] the connection is dropped, so a flood cannot fill the memory.
        var count = 0
        var headBytes = 0
        while (true) {
            val l = readLine(input) ?: return
            if (l.isEmpty()) break
            headBytes += l.length + 2
            if (headBytes > MAX_HEAD_BYTES) return
            if (++count > MAX_HEADERS) continue
            val c = l.indexOf(':')
            if (c > 0) headers[l.substring(0, c).trim().lowercase()] = l.substring(c + 1).trim()
        }
        if (count > MAX_HEADERS) return text(out, 431, "Trop d'en-têtes")
        val parts = line.split(' ')
        if (parts.size < 2) return
        val method = parts[0]
        val path = parts[1].substringBefore('?')
        val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 64 * 1024) ?: 0
        val body = if (len > 0) String(input.readUpTo(len), Charsets.UTF_8) else ""
        val form = parseForm(body)
        val ip = socket.inetAddress.hostAddress
        val token = headers["cookie"]?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("sid=") }?.substringAfter("sid=")
        val now = System.currentTimeMillis()
        sessions.entries.removeIf { now - it.value.first > SESSION_MS }
        val session = token?.let { sessions[it] }
        val authed = session != null
        val admin = session?.second == true

        when {
            // A name that resolves to us only by DNS rebinding is refused: the page is reached by IP address.
            !hostOk(headers) -> text(out, 421, "Adresse refusée : utilisez l'adresse IP de l'appareil")
            method == "GET" && path == "/" -> html(out, if (authed) PAGE else login(totpSecret != null))
            method == "POST" && path == "/login" && !sameOrigin(headers) -> text(out, 403, "Origine refusée")
            method == "POST" && path == "/login" -> {
                val f = failures[ip]
                if (f != null && f.first >= 5 && System.currentTimeMillis() - f.second < lockMs(f.first)) {
                    if (lockLogged.put(ip, f.second) != f.second) log(ip, fr.lillite.partage.core.security.LoginEvent.Outcome.LOCKED, false)
                    return text(out, 429, "Trop d'essais, réessayez dans ${(lockMs(f.first) / 60_000)} minute(s)")
                }
                // Old failures are forgotten, so the table cannot grow without end.
                if (failures.size > 1_000) { failures.entries.removeIf { now - it.value.second > 60L * 60_000 }; lockLogged.keys.retainAll(failures.keys) }
                val given = form["password"].orEmpty()
                val full = constantEquals(given, password)
                val guest = !full && !guestPassword.isNullOrEmpty() && constantEquals(given, guestPassword)
                // CF-84: the right password is not enough when a one-time code is asked
                val codeOk = (!full && !guest) || totpSecret == null || synchronized(lastTotpStep) {
                    fr.lillite.partage.core.security.Totp.verify(totpSecret, form["code"].orEmpty(), now, lastTotpStep[full] ?: Long.MIN_VALUE)
                        ?.also { lastTotpStep[full] = it } != null
                }
                val outcome = when {
                    !full && !guest -> fr.lillite.partage.core.security.LoginEvent.Outcome.BAD_PASSWORD
                    !codeOk -> fr.lillite.partage.core.security.LoginEvent.Outcome.BAD_CODE
                    else -> fr.lillite.partage.core.security.LoginEvent.Outcome.OK
                }
                log(ip, outcome, guest)
                if ((full || guest) && codeOk) {
                    failures.remove(ip); lockLogged.remove(ip)
                    val sid = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
                    sessions[sid] = System.currentTimeMillis() to full
                    write(out, "HTTP/1.1 303 See Other\r\nLocation: /\r\nSet-Cookie: sid=$sid; HttpOnly; SameSite=Strict; Path=/\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                } else {
                    failures[ip] = ((f?.first ?: 0) + 1) to System.currentTimeMillis()
                    write(out, "HTTP/1.1 303 See Other\r\nLocation: /?erreur\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                }
            }
            !authed -> text(out, 401, "Connexion requise")
            method == "POST" && path == "/logout" -> { token?.let { sessions.remove(it) }; text(out, 200, "ok") }
            method == "POST" && !admin -> text(out, 403, "Compte invité : lecture seule")
            // Every state change is a POST from the page itself (SameSite cookie + Origin check).
            method == "POST" && !sameOrigin(headers) -> text(out, 403, "Origine refusée")
            method == "GET" && path == "/api/torrents" -> {
                val list = engine.torrents.value.map { Row(it.id, "BitTorrent", it.name, it.state.name, it.progress, it.totalWanted, it.downRate, it.upRate, it.peers, it.seeds, it.etaSeconds, it.ratio.toDouble()) } +
                    others.flatMap { e -> e.transfers.value.map { Row(it.id, e.network.label, it.name, it.state.name, it.progress, it.totalBytes, it.downRate, it.upRate, it.peers, it.seeds, it.etaSeconds, 0.0) } }
                val st = engine.stats.value
                jsonOut(out, json.encodeToString(Snapshot.serializer(), Snapshot(list, list.sumOf { it.down }, list.sumOf { it.up }, st.altSpeedActive, admin)))
            }
            method == "POST" && path == "/api/add" -> {
                val link = form["link"].orEmpty().trim()
                val r = runCatching {
                    runBlocking {
                        when {
                            link.startsWith("magnet:") -> engine.addMagnet(link, AddOptions(origin = TorrentOrigin.WEB_UI)).id
                            link.startsWith("https://") || link.startsWith("http://") -> engine.addTorrentBytesEx(engine.fetchTorrent(link), AddOptions(origin = TorrentOrigin.WEB_UI, originDetail = fr.lillite.partage.core.PrivateTrackers.hostOf(link).orEmpty())).id
                            else -> {
                                val parsed = fr.lillite.partage.core.Links.parse(link) ?: error("Lien non reconnu")
                                val e = others.firstOrNull { it.accepts(parsed) } ?: error("Réseau non activé pour ce lien")
                                e.add(parsed)
                            }
                        }
                    }
                }
                r.fold({ text(out, 200, it) }, { text(out, 400, it.message ?: "erreur") })
            }
            method == "POST" && path == "/api/action" -> {
                val id = form["id"].orEmpty()
                if (engine.torrents.value.none { it.id == id }) {
                    val e = others.firstOrNull { o -> o.transfers.value.any { it.id == id } } ?: return text(out, 404, "Inconnu")
                    when (form["do"]) {
                        "pause" -> e.pause(id)
                        "resume" -> e.resume(id)
                        "remove" -> e.remove(id, deleteFiles = false)
                        "delete" -> e.remove(id, deleteFiles = true)
                        else -> return text(out, 400, "Action impossible sur ce réseau")
                    }
                    return text(out, 200, "ok")
                }
                when (form["do"]) {
                    "pause" -> engine.pause(id)
                    "resume" -> engine.resume(id)
                    "recheck" -> engine.recheck(id)
                    "remove" -> engine.remove(id, deleteFiles = false)
                    "delete" -> engine.remove(id, deleteFiles = true)
                    else -> return text(out, 400, "Action inconnue")
                }
                text(out, 200, "ok")
            }
            method == "POST" && path == "/api/turtle" -> {
                engine.apply(engine.settings.copy(altSpeed = form["on"] == "1"))
                text(out, 200, "ok")
            }
            else -> text(out, 404, "Introuvable")
        }
    }

    /** Host must be an IP address or localhost (with an optional port). */
    private fun hostOk(h: Map<String, String>): Boolean {
        val raw = h["host"]?.trim() ?: return false
        if (raw.startsWith("[")) return raw.substringAfter('[').substringBefore(']').matches(Regex("[0-9a-fA-F:.]+(%[\\w.-]+)?"))
        val host = raw.substringBefore(':')
        return host.equals("localhost", ignoreCase = true) || host.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}"))
    }

    private fun sameOrigin(h: Map<String, String>): Boolean {
        val origin = h["origin"] ?: return true // non-browser clients
        return origin.substringAfter("://") == h["host"]
    }

    private fun log(ip: String, outcome: fr.lillite.partage.core.security.LoginEvent.Outcome, guest: Boolean) {
        runCatching { onLogin?.invoke(fr.lillite.partage.core.security.LoginEvent(System.currentTimeMillis(), ip, outcome, guest)) }
    }

    /** Lockout after 5 wrong passwords: 1 minute, then doubling up to an hour. */
    private fun lockMs(fails: Int): Long = 60_000L * (1L shl (fails - 5).coerceIn(0, 6)).coerceAtMost(60)

    private fun constantEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(a.toByteArray()), MessageDigest.getInstance("SHA-256").digest(b.toByteArray()))

    private fun parseForm(body: String): Map<String, String> = body.split('&').filter { it.contains('=') }.associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8192) return null
            sb.append(c.toChar())
        }
    }

    private fun respond(out: OutputStream, code: Int, type: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (code) { 200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 421 -> "Misdirected Request"; 429 -> "Too Many Requests"; 431 -> "Request Header Fields Too Large"; else -> "Error" }
        write(out, "HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\n" +
            "X-Frame-Options: DENY\r\nX-Content-Type-Options: nosniff\r\nContent-Security-Policy: default-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'\r\nConnection: close\r\n\r\n")
        out.write(bytes); out.flush()
    }

    private fun html(out: OutputStream, s: String) = respond(out, 200, "text/html; charset=utf-8", s)
    private fun text(out: OutputStream, code: Int, s: String) = respond(out, code, "text/plain; charset=utf-8", s)
    private fun jsonOut(out: OutputStream, s: String) = respond(out, 200, "application/json", s)
    private fun write(out: OutputStream, s: String) { out.write(s.toByteArray(Charsets.ISO_8859_1)); out.flush() }

    companion object {
        private const val SESSION_MS = 7L * 24 * 3600_000
        private const val MAX_HEADERS = 100
        private const val MAX_HEAD_BYTES = 64 * 1024
        private const val STYLE = "body{font-family:system-ui,sans-serif;margin:0;background:#111;color:#eee}header{padding:12px 16px;background:#1d1d1d;display:flex;gap:12px;align-items:center;flex-wrap:wrap}" +
            "input{padding:8px;border-radius:6px;border:1px solid #444;background:#222;color:#eee}button{padding:8px 12px;border-radius:6px;border:0;background:#3a6ea5;color:#fff;cursor:pointer}" +
            "table{width:100%;border-collapse:collapse}td,th{padding:8px;border-bottom:1px solid #2a2a2a;text-align:left;font-size:14px}progress{width:120px}.b{background:#333;margin-right:4px}"

        private fun login(code: Boolean) = """<!DOCTYPE html><html lang="fr"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Partage P2P</title><style>$STYLE</style>
<body><header><b>Partage P2P</b></header><form method="post" action="/login" style="padding:16px;display:flex;gap:8px;flex-wrap:wrap">
<input type="password" name="password" placeholder="Mot de passe" autofocus>""" +
            (if (code) """<input name="code" inputmode="numeric" autocomplete="one-time-code" maxlength="6" placeholder="Code à 6 chiffres">""" else "") +
            """<button>Se connecter</button></form></body></html>"""

        private val PAGE = """<!DOCTYPE html><html lang="fr"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Partage P2P</title><style>$STYLE</style>
<body><header><b>Partage P2P</b><span id="rates"></span><span id="ctl"><input id="link" size="50" placeholder="Lien magnet, ed2k:// ou adresse d'un .torrent"><button onclick="add()">Ajouter</button>
<label><input type="checkbox" id="turtle" onchange="post('/api/turtle','on='+(this.checked?1:0))"> Vitesse réduite</label></span><span id="guest" hidden>Invité : lecture seule</span></header>
<table><thead><tr><th>Nom</th><th>Réseau</th><th>État</th><th>Progression</th><th>Taille</th><th>↓</th><th>↑</th><th>Pairs</th><th>Ratio</th><th></th></tr></thead><tbody id="rows"></tbody></table>
<script>
const fmt=b=>{const u=['o','Kio','Mio','Gio','Tio'];let i=0;while(b>=1024&&i<4){b/=1024;i++}return b.toFixed(i?1:0)+' '+u[i]};
const esc=s=>s.replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
async function post(u,b){const r=await fetch(u,{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:b});if(!r.ok)alert(await r.text());refresh()}
function act(id,d){if((d=='delete')&&!confirm('Supprimer aussi les fichiers ?'))return;post('/api/action','id='+id+'&do='+d)}
function add(){const l=document.getElementById('link');post('/api/add','link='+encodeURIComponent(l.value));l.value=''}
async function refresh(){const r=await fetch('/api/torrents');if(r.status==401){location.reload();return}const s=await r.json();
document.getElementById('rates').textContent='↓ '+fmt(s.down)+'/s · ↑ '+fmt(s.up)+'/s';document.getElementById('turtle').checked=s.turtle;
document.getElementById('ctl').hidden=!s.admin;document.getElementById('guest').hidden=s.admin;
document.getElementById('rows').innerHTML=s.torrents.map(t=>'<tr><td>'+esc(t.name)+'</td><td>'+esc(t.net)+'</td><td>'+esc(t.state)+'</td><td><progress value="'+t.progress+'"></progress> '+Math.floor(t.progress*100)+' %</td><td>'+fmt(t.size)+'</td><td>'+fmt(t.down)+'/s</td><td>'+fmt(t.up)+'/s</td><td>'+t.peers+' ('+t.seeds+')</td><td>'+t.ratio.toFixed(2)+'</td><td>'+
(!s.admin?[]:t.net=='BitTorrent'?['pause','resume','recheck','remove','delete']:['pause','resume','remove','delete']).map(d=>'<button class="b" onclick="act(\''+encodeURIComponent(t.id).replace(/'/g,'%27')+'\',\''+d+'\')">'+({pause:'Pause',resume:'Reprendre',recheck:'Vérifier',remove:'Retirer',delete:'Supprimer'})[d]+'</button>').join('')+'</td></tr>').join('')}
refresh();setInterval(refresh,2000);
</script></body></html>"""
    }
}
