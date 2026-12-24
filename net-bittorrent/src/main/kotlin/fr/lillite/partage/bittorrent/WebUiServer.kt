package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.qbtapi.QbtApi
import fr.lillite.partage.bittorrent.qbtapi.QbtContext
import fr.lillite.partage.bittorrent.qbtapi.QbtHooks
import fr.lillite.partage.bittorrent.web.ApiKey
import fr.lillite.partage.bittorrent.web.Caller
import fr.lillite.partage.bittorrent.web.Cidr
import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.bittorrent.web.PasswordHash
import fr.lillite.partage.bittorrent.web.Right
import fr.lillite.partage.bittorrent.web.Route
import fr.lillite.partage.bittorrent.web.Router
import fr.lillite.partage.bittorrent.web.WebAccess
import fr.lillite.partage.bittorrent.web.WebAuth
import fr.lillite.partage.bittorrent.web.WebLogin
import fr.lillite.partage.bittorrent.web.WebServer
import fr.lillite.partage.bittorrent.web.WebTls
import fr.lillite.partage.core.security.LoginEvent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** LE-14: the qBittorrent-compatible API under /api/v2, with what only the app knows. */
class QbtSetup(val hooks: QbtHooks, val stateDir: File)

/**
 * Remote control from a computer or another app: a page listing the transfers with their speeds,
 * and buttons to add a link, pause, resume, check, delete and switch the turtle mode (CF-84), and
 * the qBittorrent-compatible API (LE-14..LE-25). Built on [WebServer] (LE-1..LE-11): HTTPS on the
 * same port when [tls] is given, API keys, allowed and trusted networks, the lockout, the
 * security headers. Every route of the first version is kept, with the same answers.
 */
class WebUiServer(
    private val engine: TorrentEngine,
    port: Int,
    password: String,
    bindAll: Boolean = true,
    /** Other networks shown on the same page (eMule), each with its own links and actions. */
    private val others: List<fr.lillite.partage.core.TransferEngine> = emptyList(),
    /** Guest account (eMule's low-rights web user): sees the list and speeds, changes nothing. */
    guestPassword: String? = null,
    /** CF-84: secret of the authenticator app; when set, a one-time code is asked after the password. */
    private val totpSecret: String? = null,
    /** CF-84: every sign-in attempt (address, time, outcome, method), for the log and the phone's alert. */
    private val onLogin: ((LoginEvent) -> Unit)? = null,
    /** LE-3: HTTPS on the same port; null = plain HTTP. */
    tls: WebTls? = null,
    /** LE-5: API keys (full or read-only). */
    apiKeys: List<ApiKey> = emptyList(),
    /** LE-6: who may reach the server at all. */
    allowed: List<Cidr> = Cidr.LOCAL,
    /** LE-7: networks signed in without a password, never with the admin right. */
    trusted: List<Cidr> = emptyList(),
    /** LE-6: names besides IP addresses, localhost and « .local » that the Host header may give (« nas.lan », « *.ts.net »). */
    hosts: List<String> = emptyList(),
    /** LE-14: the qBittorrent API; null = not served. */
    qbt: QbtSetup? = null,
    /** A route's failure, for the app's log. */
    onError: (String, Throwable) -> Unit = { _, _ -> },
    /** The full account's password as a slow hash only (the app's way); [password] may then be "". */
    passwordHash: PasswordHash? = null,
    /** The guest's, the same way. */
    guestHash: PasswordHash? = null,
) : AutoCloseable {
    /** Step of the last one-time code accepted, per account (full, guest): a code never serves twice. */
    private val lastTotpStep = HashMap<Boolean, Long>()
    private val json = Json { encodeDefaults = true }

    val auth = WebAuth(
        WebAccess(
            password = password,
            guestPassword = guestPassword,
            codeCheck = totpSecret?.let { secret -> { code, full -> checkCode(secret, code, full) } },
            apiKeys = apiKeys,
            allowed = allowed,
            trusted = trusted,
            hosts = hosts,
            passwordHash = passwordHash,
            guestHash = guestHash,
        ),
        onLogin = { l -> runCatching { onLogin?.invoke(l.toEvent()) } },
    )

    /** The qBittorrent API of this server, when served (its context holds the sync states). */
    val qbtApi: QbtApi? = qbt?.let { QbtApi(QbtContext(engine, it.hooks, it.stateDir), auth) }

    private val server = WebServer(port, bindAll, auth, Router(pageRoutes() + qbtApi?.routes.orEmpty()), tls, onError = onError)

    val port: Int get() = server.port
    val secure: Boolean get() = server.secure

    /** How the last connections ended, for a diagnostic. */
    val recentConnections: List<String> get() = server.recentConnections

    /** LE-3: SHA-256 of the certificate served, empty in plain HTTP. */
    val fingerprint: String get() = server.fingerprint

    override fun close() {
        server.close()
        qbtApi?.close()
    }

    @Serializable data class Row(val id: String, val net: String, val name: String, val state: String, val progress: Float, val size: Long, val down: Long, val up: Long, val peers: Int, val seeds: Int, val eta: Long?, val ratio: Double)

    @Serializable data class Snapshot(val torrents: List<Row>, val down: Long, val up: Long, val turtle: Boolean, val admin: Boolean = true)

    private fun checkCode(secret: String, code: String, full: Boolean): Boolean = synchronized(lastTotpStep) {
        fr.lillite.partage.core.security.Totp.verify(secret, code, System.currentTimeMillis(), lastTotpStep[full] ?: Long.MIN_VALUE)
            ?.also { lastTotpStep[full] = it } != null
    }

    private fun WebLogin.toEvent() = LoginEvent(
        at,
        address,
        when (outcome) {
            WebLogin.Outcome.OK -> LoginEvent.Outcome.OK
            WebLogin.Outcome.BAD_PASSWORD -> LoginEvent.Outcome.BAD_PASSWORD
            WebLogin.Outcome.BAD_CODE -> LoginEvent.Outcome.BAD_CODE
            WebLogin.Outcome.BAD_KEY -> LoginEvent.Outcome.BAD_KEY
            WebLogin.Outcome.LOCKED -> LoginEvent.Outcome.LOCKED
        },
        guest,
        method?.name.orEmpty(),
    )

    /** The routes of the first version (CF-84), same paths, same answers. */
    private fun pageRoutes(): List<Route> = listOf(
        Route(Router.GET, "/", Right.PUBLIC) { _, c -> HttpResponse.html(if (c != null) PAGE else login(totpSecret != null)) },
        Route(Router.POST, "/login", Right.PUBLIC) { r, _ -> signIn(r) },
        Route(Router.POST, "/logout", Right.READ) { r, _ ->
            auth.logout(r)
            HttpResponse.text(200, "ok")
        },
        Route(Router.GET, "/api/torrents", Right.READ) { _, c -> HttpResponse.json(json.encodeToString(Snapshot.serializer(), snapshot(c))) },
        Route(Router.POST, "/api/add", Right.WRITE) { r, _ ->
            runCatching { add(r.param("link").orEmpty().trim()) }.fold({ HttpResponse.text(200, it) }, { HttpResponse.text(400, it.message ?: "erreur") })
        },
        Route(Router.POST, "/api/action", Right.WRITE) { r, _ -> action(r.param("id").orEmpty(), r.param("do")) },
        Route(Router.POST, "/api/turtle", Right.WRITE) { r, _ ->
            engine.apply(engine.settings.copy(altSpeed = r.param("on") == "1"))
            HttpResponse.text(200, "ok")
        },
    )

    private fun signIn(r: HttpRequest): HttpResponse = when (val l = auth.login(r.remote, r.param("password").orEmpty(), r.param("code"))) {
        is WebAuth.Login.Ok -> HttpResponse.redirect("/")
            .with("Set-Cookie", "${WebAuth.COOKIE_PAGE}=${l.sid}; HttpOnly; SameSite=Strict; Path=/${if (r.secure) "; Secure" else ""}")

        WebAuth.Login.Wrong -> HttpResponse.redirect("/?erreur")

        is WebAuth.Login.Locked -> HttpResponse.text(429, "Trop d'essais, réessayez dans ${l.minutes} minute(s)")
    }

    private fun snapshot(c: Caller?): Snapshot {
        val list = engine.torrents.value.map { Row(it.id, "BitTorrent", it.name, it.state.name, it.progress, it.totalWanted, it.downRate, it.upRate, it.peers, it.seeds, it.etaSeconds, it.ratio.toDouble()) } +
            others.flatMap { e -> e.transfers.value.map { Row(it.id, e.network.label, it.name, it.state.name, it.progress, it.totalBytes, it.downRate, it.upRate, it.peers, it.seeds, it.etaSeconds, 0.0) } }
        return Snapshot(list, list.sumOf { it.down }, list.sumOf { it.up }, engine.stats.value.altSpeedActive, c?.allows(Right.WRITE) == true)
    }

    private fun add(link: String): String = runBlocking {
        when {
            link.startsWith("magnet:") -> engine.addMagnet(link, AddOptions(origin = TorrentOrigin.WEB_UI)).id

            link.startsWith("https://") || link.startsWith("http://") -> engine.addTorrentBytesEx(
                engine.fetchTorrent(link),
                AddOptions(origin = TorrentOrigin.WEB_UI, originDetail = fr.lillite.partage.core.PrivateTrackers.hostOf(link).orEmpty()),
            ).id

            else -> {
                val parsed = fr.lillite.partage.core.Links.parse(link) ?: error("Lien non reconnu")
                val e = others.firstOrNull { it.accepts(parsed) } ?: error("Réseau non activé pour ce lien")
                e.add(parsed)
            }
        }
    }

    private fun action(id: String, what: String?): HttpResponse {
        if (engine.torrents.value.any { it.id == id }) return torrentAction(id, what)
        val e = others.firstOrNull { o -> o.transfers.value.any { it.id == id } } ?: return HttpResponse.text(404, "Inconnu")
        when (what) {
            "pause" -> e.pause(id)
            "resume" -> e.resume(id)
            "remove" -> e.remove(id, deleteFiles = false)
            "delete" -> e.remove(id, deleteFiles = true)
            else -> return HttpResponse.text(400, "Action impossible sur ce réseau")
        }
        return HttpResponse.text(200, "ok")
    }

    private fun torrentAction(id: String, what: String?): HttpResponse {
        when (what) {
            "pause" -> engine.pause(id)
            "resume" -> engine.resume(id)
            "recheck" -> engine.recheck(id)
            "remove" -> engine.remove(id, deleteFiles = false)
            "delete" -> engine.remove(id, deleteFiles = true)
            else -> return HttpResponse.text(400, "Action inconnue")
        }
        return HttpResponse.text(200, "ok")
    }

    companion object {
        /** Every address: the app narrows it with the « allowed networks » setting (LE-6). */
        val EVERYWHERE: List<Cidr> = listOfNotNull(Cidr.parse("0.0.0.0/0"), Cidr.parse("::/0"))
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
