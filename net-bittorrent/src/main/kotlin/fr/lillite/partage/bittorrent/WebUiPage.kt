package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.qbtapi.QbtPaths
import fr.lillite.partage.bittorrent.web.Caller
import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.bittorrent.web.Right
import fr.lillite.partage.bittorrent.web.Route
import fr.lillite.partage.bittorrent.web.Router
import fr.lillite.partage.bittorrent.web.WebAuth
import fr.lillite.partage.bittorrent.web.WebShare
import fr.lillite.partage.bittorrent.web.WebShares
import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.security.MessageDigest

/**
 * LE-28..LE-35: the web page, served as files of the module (no script or style written in the
 * answer, so that the page runs under a CSP without « unsafe-inline »), and the few routes only the
 * page needs besides the qBittorrent API: who is signed in, the settings form, the temporary links.
 */
internal object WebUiPage {
    private const val ROOT = "/fr/lillite/partage/bittorrent/webui/"

    /** Every file the page is made of, with its type: nothing else under /ui/ is ever served. */
    private val FILES = mapOf(
        "app.js" to "text/javascript; charset=utf-8",
        "app.css" to "text/css; charset=utf-8",
        "login.js" to "text/javascript; charset=utf-8",
        "icon.svg" to "image/svg+xml",
        "i18n/fr.json" to "application/json",
        "i18n/en.json" to "application/json",
    )

    private val cache = java.util.concurrent.ConcurrentHashMap<String, Pair<ByteArray, String>>()

    private fun resource(name: String): Pair<ByteArray, String>? = cache[name] ?: WebUiPage::class.java.getResourceAsStream(ROOT + name)?.use { it.readBytes() }?.let { b ->
        val tag = "\"" + MessageDigest.getInstance("SHA-256").digest(b).take(12).joinToString("") { "%02x".format(it) } + "\""
        (b to tag).also { cache[name] = it }
    }

    /** A file of the page; revalidated by its ETag, so that a new version of the app is seen at once. */
    fun file(req: HttpRequest, name: String): HttpResponse {
        val type = FILES[name] ?: return HttpResponse.text(404, "Introuvable")
        val (bytes, tag) = resource(name) ?: return HttpResponse.text(404, "Introuvable")
        if (req.headers["if-none-match"] == tag) return HttpResponse.empty(304).with("ETag", tag).with("Cache-Control", "no-cache")
        return HttpResponse.bytes(type, bytes).with("ETag", tag).with("Cache-Control", "no-cache")
    }

    /** The page itself (signed in) or the sign-in page; [code]: a one-time code is asked too. */
    fun html(page: String, code: Boolean = false, error: Boolean = false): HttpResponse {
        val text = resource(page)?.first?.decodeToString() ?: return HttpResponse.text(500, "Page absente")
        return HttpResponse.html(text.replace("{{CODE}}", if (code) "1" else "0").replace("{{ERROR}}", if (error) "1" else "0"))
    }

    /** LE-34: who is signed in and what the page may show. */
    fun session(c: Caller?, qbt: Boolean, emule: Boolean, shares: Boolean): HttpResponse = HttpResponse.json(
        buildJsonObject {
            put("write", c?.allows(Right.WRITE) == true)
            put("admin", c?.allows(Right.ADMIN) == true)
            put("qbt", qbt)
            put("emule", emule)
            put("shares", shares)
            put("language", Texts.language)
        }.toString(),
    )

    /** LE-31: every setting of the catalogue, in its section, with its texts in [language] and its value. */
    fun settings(s: BtSettings, language: String): HttpResponse {
        val lang = language.takeIf { it in Texts.LANGUAGES } ?: Texts.BASE
        val base = BtSettings()
        val body = buildJsonArray {
            for (section in SettingItem.Section.entries) {
                val (title, summary) = section.textsIn(lang)
                add(
                    buildJsonObject {
                        put("id", section.name.lowercase())
                        put("title", title)
                        put("summary", summary)
                        putJsonArray("items") { BtSettingsCatalog.items.filter { it.section == section }.forEach { add(item(it, s, base, lang)) } }
                    },
                )
            }
        }
        return HttpResponse.json(body.toString())
    }

    private fun item(it: SettingItem, s: BtSettings, base: BtSettings, lang: String): JsonObject = buildJsonObject {
        val (label, help) = it.textsIn(lang)
        put("key", it.key)
        put("label", label)
        put("help", help)
        put("default", it.isDefault(s, base))
        when (it) {
            is SettingItem.Bool -> {
                put("type", "bool")
                put("value", it.get(s))
            }

            is SettingItem.Number -> {
                put("type", "number")
                put("value", it.get(s) / it.scale)
                put("min", it.min / it.scale)
                put("max", it.max / it.scale)
                put("unit", it.unitIn(lang))
            }

            is SettingItem.Choice -> {
                put("type", "choice")
                put("value", it.get(s))
                putJsonArray("options") { it.optionsIn(lang).forEach { o -> add(o) } }
            }

            is SettingItem.Text -> {
                put("type", "text")
                put("secret", it.secret)
                // a secret never leaves the phone: the form only says whether one is set
                put("value", if (it.secret) "" else it.get(s))
                put("set", it.get(s).isNotEmpty())
            }
        }
    }

    /** LE-31: one setting changed from the page, checked against the catalogue's bounds. */
    fun change(s: BtSettings, key: String, value: String): BtSettings {
        val item = requireNotNull(BtSettingsCatalog.items.firstOrNull { it.key == key }) { "Réglage inconnu : $key" }
        return when (item) {
            is SettingItem.Bool -> item.set(s, webFlag(value))

            is SettingItem.Number -> {
                val v = requireNotNull(value.trim().toIntOrNull()) { "Nombre attendu" }
                // the bounds are in stored units, the form in shown ones (Kio/s for a rate)
                val stored = v.toLong() * item.scale
                require(stored in item.min.toLong()..item.max.toLong()) { "Valeur de ${item.min / item.scale} à ${item.max / item.scale}" }
                item.set(s, stored.toInt())
            }

            is SettingItem.Choice -> item.set(s, requireNotNull(value.toIntOrNull()?.takeIf { it in item.options.indices }) { "Choix inconnu" })

            // the form never holds a secret: left empty, the one on the phone is kept
            is SettingItem.Text -> if (item.secret && value.isEmpty()) s else item.set(s, value)
        }
    }

    /** LE-35: the links, as the page and the app show them (never the file's path on the phone). */
    fun shares(list: List<WebShare>, now: Long): HttpResponse = HttpResponse.json(
        JsonArray(
            list.map { sh ->
                buildJsonObject {
                    put("token", sh.token)
                    put("path", WebShares.PREFIX + sh.token)
                    put("name", sh.name)
                    put("size", sh.size)
                    put("created", sh.createdAt)
                    put("expires", sh.expiresAt)
                    put("max", sh.maxDownloads)
                    put("used", sh.used)
                    put("open", sh.open(now))
                    put("anyNetwork", sh.anyNetwork)
                    put("hash", sh.torrentId)
                    putJsonArray("log") {
                        sh.downloads.forEach { d ->
                            add(
                                buildJsonObject {
                                    put("at", d.at)
                                    put("address", d.address)
                                },
                            )
                        }
                    }
                }
            },
        ).toString(),
    )

    /** LE-35: « 1h », « 24h », « 7d » or a date (milliseconds since 1970) into a duration from [now]. */
    fun duration(raw: String?, now: Long): Long = when (val d = raw?.trim().orEmpty()) {
        "1h" -> HOUR
        "24h" -> 24 * HOUR
        "7d" -> 7 * 24 * HOUR
        else -> d.toLongOrNull()?.let { it - now } ?: throw IllegalArgumentException("Durée : 1h, 24h, 7d ou une date")
    }

    /** A finished file of a torrent on the disk, by its index; refused when not complete. */
    fun finishedFile(engine: TorrentEngine, id: String, index: Int): Pair<File, String> {
        val t = requireNotNull(engine.torrents.value.firstOrNull { it.id == id || it.qbtHash.equals(id, true) }) { "Torrent inconnu" }
        val f = requireNotNull(engine.detail(t.id)?.files?.firstOrNull { it.index == index }) { "Fichier inconnu" }
        require(f.done >= f.size) { "Fichier pas encore complet" }
        val disk = requireNotNull(QbtPaths.fileOf(t.savePath, f.path)?.takeIf { it.isFile }) { "Fichier absent du disque" }
        return disk to f.path.substringAfterLast('/')
    }

    /** The routes only the page needs (LE-28..LE-35). [settings] null: the settings are not served. */
    fun routes(engine: TorrentEngine, auth: WebAuth, shares: WebShares?, settings: ((BtSettings) -> Unit)?, emule: Boolean): List<Route> = listOfNotNull(
        Route(Router.GET, "/ui/", Right.PUBLIC, prefix = true) { r, _ -> file(r, r.path.removePrefix("/ui/")) },
        Route(Router.GET, "/api/ui/session", Right.READ) { _, c -> session(c, settings != null, emule, shares != null) },
        settings?.let { apply ->
            Route(Router.GET_POST, "/api/ui/settings", Right.ADMIN) { r, _ ->
                if (r.method == "POST") apply(change(engine.settings, r.param("key").orEmpty(), r.param("value").orEmpty()))
                settings(engine.settings, r.param("lang") ?: Texts.language)
            }
        },
        // a link is a key to a file: who may only read (guest, read-only key) never sees one
        shares?.let { sh -> Route(Router.GET, "/api/ui/shares", Right.WRITE) { _, _ -> shares(sh.list.value, System.currentTimeMillis()) } },
        shares?.let { sh ->
            Route(Router.POST, "/api/ui/shares/create", Right.WRITE) { r, c ->
                val id = r.param("hash").orEmpty()
                val anyNetwork = webFlag(r.param("anyNetwork"))
                // opening the phone to every network is the administrator's choice (LE-7)
                if (anyNetwork && c?.allows(Right.ADMIN) != true) return@Route HttpResponse.text(403, "Seul l'administrateur ouvre un lien à tous les réseaux")
                val (f, name) = finishedFile(engine, id, requireNotNull(r.param("file")?.toIntOrNull()) { "file attendu" })
                val max = r.param("max")?.let { requireNotNull(it.trim().toIntOrNull()) { "max : un nombre de 0 à ${WebShares.MAX_DOWNLOADS}" } } ?: 0
                val now = System.currentTimeMillis()
                shares(listOf(sh.create(f, name, duration(r.param("duration"), now), max, anyNetwork, id)), now)
            }
        },
        shares?.let { sh ->
            Route(Router.POST, "/api/ui/shares/revoke", Right.WRITE) { r, _ ->
                if (sh.revoke(r.param("token").orEmpty())) HttpResponse.text(200, "ok") else HttpResponse.text(404, "Lien inconnu")
            }
        },
        shares?.let { sh -> Route(Router.GET, WebShares.PREFIX, Right.PUBLIC, prefix = true, outside = true) { r, _ -> sh.serve(r, auth.reachable(r.remote)) } },
    )

    private const val HOUR = 3_600_000L
}

/** « true »/« 1 » or « false »/« 0 » from the page; anything else is refused rather than read as « no ». */
internal fun webFlag(raw: String?): Boolean = when (raw?.trim()) {
    null, "", "false", "0" -> false
    "true", "1" -> true
    else -> throw IllegalArgumentException("true ou false attendu")
}
