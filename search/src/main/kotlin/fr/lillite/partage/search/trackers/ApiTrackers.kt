package fr.lillite.partage.search.trackers

import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** PassThePopcorn: films, API user + key from the profile (Prowlarr's PassThePopcorn). */
object PassThePopcorn : NativeTracker() {
    override val id = "passthepopcorn"
    override val name = "PassThePopcorn"
    override val description = Texts.get("search.tracker.desc.passthepopcorn_ptp_films")
    override val links = listOf("https://passthepopcorn.me/")
    override val needsSession = false
    override val delayMs = 4_000L
    override val settings = listOf(
        key("apiuser", "API User", "Profil › Sécurité › API"), key("apikey", "API Key"),
        check("freeleech", Texts.get("search.tracker.label.seulement_les_torrents_freeleech")), check("golden", Texts.get("search.tracker.label.seulement_les_golden_popcorn")),
        info(Texts.get("search.tracker.label.rgle_du_site_ratio_1_et_96_h_de_partage")),
    )

    private fun headers(ctx: Ctx) = mapOf("ApiUser" to ctx.cfg("apiuser"), "ApiKey" to ctx.cfg("apikey"))
    override fun downloadHeaders(ctx: Ctx, url: String) = headers(ctx)

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val url = ctx.site + "torrents.php?action=advanced&json=noredirect&grouping=0&order_by=time&order_way=desc&searchstr=" + enc(query.plainText) +
            (if (ctx.flag("freeleech")) "&freetorrent=1" else "") + (if (ctx.flag("golden")) "&scene=2" else "") + "&page=${page + 1}"
        val root = json.parseToJsonElement(ctx.get(url, headers(ctx) + ("Accept" to "application/json")))
        val out = ArrayList<SearchHit>()
        for (m in root.arr("Movies").orEmpty()) for (t in m.arr("Torrents").orEmpty()) {
            val free = t.str("FreeleechType")?.uppercase() in setOf("FREELEECH", "NEUTRAL LEECH")
            if (ctx.flag("freeleech") && !free) continue
            val id = t.str("Id") ?: continue
            out += ctx.hit(t.str("ReleaseName") ?: continue, t.long("Size"), ctx.site + "torrents.php?action=download&id=$id",
                ctx.site + "torrents.php?id=${m.str("GroupId")}&torrentid=$id", t.int("Seeders"), t.int("Leechers"))
        }
        return out
    }
}

/** BroadcasTheNet: séries, JSON-RPC with the API key (Prowlarr's BroadcastheNet). */
object BroadcasTheNet : NativeTracker() {
    override val id = "broadcasthenet"
    override val name = "BroadcasTheNet"
    override val description = Texts.get("search.tracker.desc.broadcasthenet_btn_sries")
    override val links = listOf("https://api.broadcasthe.net/")
    override val needsSession = false
    override val delayMs = 5_000L
    private const val PAGE = 100
    override val settings = listOf(key("apikey", Texts.get("search.tracker.label.cl_api"), Texts.get("search.tracker.label.profil_scurit_api_sur_broadcasthe_net")))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val body = buildJsonObject {
            put("jsonrpc", "2.0"); put("method", "getTorrents"); put("id", (page + 1).toString())
            put("params", buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive(ctx.cfg("apikey")))
                add(buildJsonObject { put("Search", query.plainText.trim().replace(" ", "%")) })
                add(kotlinx.serialization.json.JsonPrimitive(PAGE)); add(kotlinx.serialization.json.JsonPrimitive(page * PAGE))
            })
        }
        val root = json.parseToJsonElement(ctx.postJson(ctx.site, body.toString()))
        root.field("error")?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.let { throw java.io.IOException("$name : ${it.str("message") ?: it}") }
        val torrents = root.obj("result").obj("torrents") ?: return emptyList()
        return torrents.values.mapNotNull { t ->
            val title = t.str("ReleaseName")?.takeIf { it.isNotBlank() } ?: listOf(t.str("Series"), t.str("GroupName")).filterNotNull().joinToString(" ")
            val dl = t.str("DownloadURL") ?: return@mapNotNull null
            ctx.hit(title, t.long("Size"), dl, "https://broadcasthe.net/torrents.php?id=${t.str("GroupID")}&torrentid=${t.str("TorrentID")}", t.int("Seeders"), t.int("Leechers"))
        }
    }
}

/** HDBits: HD, JSON API with the user name and passkey (Prowlarr's HDBits). */
object HDBits : NativeTracker() {
    override val id = "hdbits"
    override val name = "HDBits"
    override val description = Texts.get("search.tracker.desc.hdbits_films_et_sries_hd")
    override val links = listOf("https://hdbits.org/")
    override val needsSession = false
    override val delayMs = 2_000L
    override val settings = listOf(
        need("username", Texts.get("search.tracker.label.nom_d_utilisateur")),
        key("passkey", Texts.get("search.tracker.label.passkey_profil")),
        check("filenames", Texts.get("search.tracker.label.titre_nom_du_fichier"), true),
    )

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val body = buildJsonObject {
            put("username", ctx.cfg("username")); put("passkey", ctx.cfg("passkey"))
            put("search", query.plainText.replace(Regex("[\\W]+"), " ").trim()); put("limit", 100); put("page", page)
        }
        val root = json.parseToJsonElement(ctx.postJson(ctx.site + "api/torrents", body.toString()))
        if (root.int("status") != 0) throw java.io.IOException("$name : ${root.str("message") ?: "erreur ${root.int("status")}"}")
        return (root.field("data") as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { r ->
            val id = r.str("id") ?: return@mapNotNull null
            val file = r.str("filename")?.takeIf { ctx.flag("filenames") && it.isNotBlank() && r.int("type_category") != 7 && r.int("type_medium") != 1 }
            ctx.hit(file?.replace(Regex("\\.torrent$", RegexOption.IGNORE_CASE), "") ?: r.str("name") ?: return@mapNotNull null, r.long("size"),
                ctx.site + "download.php?id=$id&passkey=" + enc(ctx.cfg("passkey")), ctx.site + "details.php?id=$id", r.int("seeders"), r.int("leechers"))
        }
    }
}


/** BeyondHD: API key + RSS key from the profile (Prowlarr's BeyondHD). */
object BeyondHD : NativeTracker() {
    override val id = "beyondhd"
    override val name = "BeyondHD"
    override val description = Texts.get("search.tracker.desc.beyondhd_films_et_sries_hd")
    override val links = listOf("https://beyond-hd.me/")
    override val needsSession = false
    override val settings = listOf(key("apikey", Texts.get("search.tracker.label.cl_api_profil_scurit")), key("rsskey", Texts.get("search.tracker.label.cl_rss_profil")),
        check("freeleech", Texts.get("search.tracker.label.seulement_les_torrents_freeleech")))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val body = buildJsonObject {
            put("action", "search"); put("rsskey", ctx.cfg("rsskey")); put("search", query.plainText.trim()); put("page", page + 1)
            if (ctx.flag("freeleech")) put("freeleech", 1)
        }
        val text = ctx.postJson(ctx.site + "api/torrents/" + enc(ctx.cfg("apikey")), body.toString(), mapOf("Accept" to "application/json"))
        if (text.contains("Invalid API Key", true)) throw java.io.IOException(Texts.get("search.tracker.error.cl_api_refuse", name))
        val root = json.parseToJsonElement(text)
        return root.arr("results").orEmpty().mapNotNull { r ->
            ctx.hit(r.str("name") ?: return@mapNotNull null, r.long("size"), r.str("download_url") ?: return@mapNotNull null, r.str("url"),
                r.int("seeders"), r.int("leechers"))
        }
    }
}

/** M-Team TP: Taiwan, API key (Prowlarr's MTeamTp). Downloads ask the API for a one-time link. */
object MTeamTp : NativeTracker() {
    override val id = "m-team---tp"
    override val name = "M-Team - TP"
    override val description = Texts.get("search.tracker.desc.m_team_tp_films_sries_musique_chinois")
    override val links = listOf("https://kp.m-team.cc/", "https://tp.m-team.cc/", "https://pt.m-team.cc/")
    override val language = "zh-TW"
    override val needsSession = false
    override val settings = listOf(key("apikey", Texts.get("search.tracker.label.cl_d_accs_laboratoire_cl_d_accs_sur_le_s")), check("freeleech", Texts.get("search.tracker.label.seulement_les_torrents_gratuits")))

    private fun api(ctx: Ctx) = "https://api." + host(ctx.site).substringAfter('.') + "/"
    private fun headers(ctx: Ctx) = mapOf("x-api-key" to ctx.cfg("apikey"), "Accept" to "application/json")

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val body = buildJsonObject {
            put("mode", "normal"); put("categories", buildJsonArray {}); put("keyword", query.plainText.trim())
            put("pageNumber", page + 1); put("pageSize", 100)
            if (ctx.flag("freeleech")) put("discount", "FREE")
        }
        val root = json.parseToJsonElement(ctx.postJson(api(ctx) + "api/torrent/search", body.toString(), headers(ctx)))
        if (root.str("message")?.uppercase() != "SUCCESS") throw java.io.IOException("$name : ${root.str("message")}")
        return root.obj("data").arr("data").orEmpty().mapNotNull { t ->
            val id = t.str("id") ?: return@mapNotNull null
            val st = t.obj("status")
            ctx.hit((t.str("name") ?: return@mapNotNull null).replace(Regex("\\s+"), " "), t.long("size"), api(ctx) + "api/torrent/genDlToken?id=$id",
                ctx.site + "detail/$id", st.int("seeders"), st.int("leechers"))
        }
    }

    /** The search gives an API address; the API answers with the real, short-lived .torrent link. */
    override suspend fun resolveDownload(ctx: Ctx, url: String): String {
        val root = json.parseToJsonElement(ctx.post(url, emptyList(), headers(ctx)))
        return root.str("data")?.takeIf { it.startsWith("http") } ?: throw java.io.IOException(Texts.get("search.tracker.error.linkRefused", name, root.str("message")))
    }
}

/** Nebulance: séries, API key (Prowlarr's Nebulance). */
object Nebulance : NativeTracker() {
    override val id = "nebulance"
    override val name = "Nebulance"
    override val description = Texts.get("search.tracker.desc.nebulance_sries")
    override val links = listOf("https://nebulance.io/")
    override val needsSession = false
    override val settings = listOf(key("apikey", Texts.get("search.tracker.label.cl_api_profil_accs_api_droit_list")))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val term = query.plainText.trim()
        if (term.length < 3) return emptyList()
        val url = ctx.site + "api.php?action=search&age=%3E0&release=" + enc(term) + "&api_key=" + enc(ctx.cfg("apikey")) + "&per_page=100" +
            if (page > 0) "&page=$page" else ""
        val root = json.parseToJsonElement(ctx.get(url, mapOf("Accept" to "application/json")))
        root.obj("error")?.let { throw java.io.IOException("$name : ${it.str("message")}") }
        return root.arr("items").orEmpty().mapNotNull { r ->
            val title = r.str("rls_name")?.takeIf { it.isNotBlank() } ?: r.str("group_name") ?: return@mapNotNull null
            ctx.hit(title, r.long("size"), r.str("download") ?: return@mapNotNull null, ctx.site + "torrents.php?id=${r.str("group_id")}",
                r.int("seed"), r.int("leech"))
        }
    }
}

/** GazelleGames: jeux, API key + passkey (Prowlarr's GazelleGames). */
object GazelleGames : NativeTracker() {
    override val id = "gazellegames"
    override val name = "GazelleGames"
    override val description = Texts.get("search.tracker.desc.gazellegames_ggn_jeux")
    override val links = listOf("https://gazellegames.net/")
    override val needsSession = false
    override val pageable = false
    override val settings = listOf(key("apikey", Texts.get("search.tracker.label.cl_api_profil_rglages_accs_droits_items")), key("passkey", Texts.get("search.tracker.label.passkey_profil")),
        check("freeleech", Texts.get("search.tracker.label.seulement_les_torrents_freeleech")), check("groupnames", Texts.get("search.tracker.label.chercher_dans_les_noms_de_jeux_plutt_que")))

    override fun downloadHeaders(ctx: Ctx, url: String) = mapOf("X-API-Key" to ctx.cfg("apikey"))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val url = ctx.site + "api.php?request=search&search_type=torrents&empty_groups=filled&order_by=time&order_way=desc&" +
            (if (ctx.flag("groupnames")) "groupname=" else "searchstr=") + enc(query.plainText.replace('.', ' ')) +
            if (ctx.flag("freeleech")) "&freetorrent=1" else ""
        val root = json.parseToJsonElement(ctx.get(url, mapOf("X-API-Key" to ctx.cfg("apikey"), "Accept" to "application/json")))
        if (root.str("status") != "success") throw java.io.IOException("$name : ${root.str("error") ?: "réponse refusée"}")
        val groups = root.field("response") as? JsonObject ?: return emptyList()
        val out = ArrayList<SearchHit>()
        for ((groupId, g) in groups) {
            val torrents = g.field("Torrents") as? JsonObject ?: continue
            for ((tid, t) in torrents) {
                if (!t.str("TorrentType").equals("Torrent", true)) continue
                val title = html(t.str("ReleaseTitle")).ifEmpty { continue }
                out += ctx.hit(title, t.long("Size"),
                    ctx.site + "torrents.php?action=download&id=$tid&authkey=partagep2p&torrent_pass=" + enc(ctx.cfg("passkey")),
                    ctx.site + "torrents.php?id=$groupId&torrentid=$tid", t.int("Seeders"), t.int("Leechers"))
            }
        }
        return out
    }
}

/** AnimeBytes: anime and Japanese music, user name + passkey (Prowlarr's AnimeBytes, simplified titles). */
object AnimeBytes : NativeTracker() {
    override val id = "animebytes"
    override val name = "AnimeBytes"
    override val description = Texts.get("search.tracker.desc.animebytes_anime_musique_japonaise")
    override val links = listOf("https://animebytes.tv/")
    override val needsSession = false
    override val pageable = false
    override val delayMs = 4_000L
    override val settings = listOf(need("username", Texts.get("search.tracker.label.nom_d_utilisateur")), key("passkey", Texts.get("search.tracker.label.passkey_profil")),
        select("type", Texts.get("search.tracker.label.chercher_dans"), linkedMapOf("anime" to "Anime", "music" to Texts.get("search.tracker.label.musique")), "anime"),
        check("freeleech", Texts.get("search.tracker.label.seulement_les_torrents_freeleech")), check("nohentai", Texts.get("search.tracker.label.exclure_le_hentai"), true),
        info(Texts.get("search.tracker.label.rgle_du_site_72_h_de_partage_au_moins_5")))
    private val groups = listOf("softsubs", "hardsubs", "raw", "translated")

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val type = ctx.cfg("type").ifBlank { "anime" }
        val url = ctx.site + "scrape.php?username=" + enc(ctx.cfg("username")) + "&torrent_pass=" + enc(ctx.cfg("passkey")) +
            "&sort=grouptime&way=desc&type=$type&searchstr=" + enc(query.plainText) + "&limit=50" +
            (if (ctx.flag("freeleech")) "&freeleech=1" else "") + if (ctx.flag("nohentai") && type == "anime") "&hentai=0" else ""
        val root = json.parseToJsonElement(ctx.get(url))
        val out = ArrayList<SearchHit>()
        for (g in root.arr("Groups").orEmpty()) {
            val main = html(g.str("SeriesName")).ifEmpty { html(g.str("FullName")) }
            val year = g.str("Year")?.takeIf { it.isNotBlank() && it != "0" }
            for (t in g.arr("Torrents").orEmpty()) {
                if (ctx.flag("freeleech") && t.str("RawDownMultiplier")?.toDoubleOrNull() != 0.0) continue
                val props = html(t.str("Property")).split(" | ", " / ").map { it.trim() }.filter { it.isNotEmpty() && !it.contains("Freeleech", true) }
                val group = props.lastOrNull { p -> groups.any { p.startsWith(it, true) } && '(' in p && ')' in p }
                    ?.let { "[" + it.substringAfter('(').substringBefore(')') + "] " }.orEmpty()
                val edition = html(t.obj("EditionData").str("EditionTitle"))
                val title = "$group$main ${year.orEmpty()} $edition ${props.joinToString("") { "[$it]" }}".replace(Regex("\\s+"), " ").trim()
                out += ctx.hit(title, t.long("Size"), t.str("Link") ?: continue, ctx.site + "torrent/${t.str("ID")}/group", t.int("Seeders"), t.int("Leechers"))
            }
        }
        return out
    }
}

/** MyAnonamouse: livres et livres audio (Prowlarr's MyAnonamouse). Session from the app's page, or a mam_id. */
object MyAnonamouse : NativeTracker() {
    override val id = "myanonamouse"
    override val name = "MyAnonamouse"
    override val description = Texts.get("search.tracker.desc.myanonamouse_mam_livres_livres_audio")
    override val links = listOf("https://www.myanonamouse.net/")
    override val needsSession = false
    override val settings = listOf(
        mapOf("name" to "mamid", "type" to "password", "label" to Texts.get("search.tracker.label.mam_id_prfrences_scurit_vide_connexion_d")),
        select(
            "searchtype", "Torrents",
            linkedMapOf(
                "all" to Texts.get("search.tracker.label.tous"), "active" to Texts.get("search.tracker.label.actifs"), "fl" to "Freeleech",
                "fl-VIP" to Texts.get("search.tracker.label.freeleech_ou_vip"), "VIP" to "VIP", "nVIP" to Texts.get("search.tracker.label.sauf_vip"),
            ),
            "all",
        ),
        check("wedge", Texts.get("search.tracker.label.utiliser_mes_jetons_freeleech_fl_wedges")),
    )

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val mam = ctx.cfg("mamid").trim()
        if (mam.isEmpty() && fr.lillite.partage.search.SiteAccess.pass(host(ctx.site)) == null)
            throw fr.lillite.partage.core.NeedsVerification(ctx.site + "login.php", Texts.get("search.tracker.error.demande_un_compte_ouvrez_le_site_et_con", name))
        val url = ctx.site + "tor/js/loadSearchJSONbasic.php?tor%5Btext%5D=" + enc(query.plainText) + "&tor%5BsearchType%5D=" + enc(ctx.cfg("searchtype").ifBlank { "all" }) +
            "&tor%5BsrchIn%5D%5Btitle%5D=true&tor%5BsrchIn%5D%5Bauthor%5D=true&tor%5BsrchIn%5D%5Bnarrator%5D=true&tor%5BsearchIn%5D=torrents" +
            "&tor%5BsortType%5D=default&tor%5BstartNumber%5D=${page * 100}&perpage=100"
        val root = json.parseToJsonElement(ctx.get(url, if (mam.isNotEmpty()) mapOf("Cookie" to "mam_id=$mam") else emptyMap()))
        root.str("error")?.let { if (it.startsWith("Nothing returned", true)) return emptyList() else throw java.io.IOException("$name : $it") }
        return root.arr("data").orEmpty().mapNotNull { r ->
            val id = r.str("id") ?: return@mapNotNull null
            val free = r.int("free") > 0 || r.int("personal_freeleech") > 0
            val authors = r.str("author_info")?.let { runCatching { (json.parseToJsonElement(it) as? JsonObject)?.values?.mapNotNull { v -> (v as? kotlinx.serialization.json.JsonPrimitive)?.content } }.getOrNull() }
                ?.takeIf { it.isNotEmpty() }?.joinToString(", ")
            val title = html(r.str("title")) + (authors?.let { " by $it" } ?: "") + (r.str("filetype")?.takeIf { it.isNotBlank() }?.let { " [${it.uppercase()}]" } ?: "")
            ctx.hit(title, bytes(r.str("size")), ctx.site + "tor/download.php?tid=$id" + if (ctx.flag("wedge") && !free) "&fl=1" else "", ctx.site + "t/$id",
                r.int("seeders"), r.int("leechers"))
        }
    }

    override fun downloadHeaders(ctx: Ctx, url: String) = ctx.cfg("mamid").trim().takeIf { it.isNotEmpty() }?.let { mapOf("Cookie" to "mam_id=$it") } ?: emptyMap()
}

/** RetroFlix: rétro (SpeedApp), e-mail + password for a token (Prowlarr's SpeedAppBase). */
object RetroFlix : NativeTracker() {
    override val id = "retroflix"
    override val name = "RetroFlix"
    override val description = Texts.get("search.tracker.desc.retroflix_films_sries_et_jeux_anciens")
    override val links = listOf("https://retroflix.club/")
    override val needsSession = false
    override val delayMs = 2_100L
    override val settings = listOf(need("email", Texts.get("search.tracker.label.e_mail_du_compte")), key("password", Texts.get("search.tracker.label.mot_de_passe_gard_chiffr_seule_mthode_de")))
    private val tokens = java.util.concurrent.ConcurrentHashMap<String, String>()

    private suspend fun token(ctx: Ctx, renew: Boolean = false): String {
        if (!renew) tokens[ctx.cfg("email")]?.let { return it }
        val body = buildJsonObject { put("username", ctx.cfg("email")); put("password", ctx.cfg("password")) }
        val t = json.parseToJsonElement(ctx.postJson(ctx.site + "api/login", body.toString())).str("token") ?: throw java.io.IOException(Texts.get("search.tracker.error.identifiants_refuss", name))
        tokens[ctx.cfg("email")] = t
        return t
    }

    override fun downloadHeaders(ctx: Ctx, url: String) = tokens[ctx.cfg("email")]?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val url = ctx.site + "api/torrent?itemsPerPage=100&sort=torrent.createdAt&direction=desc&page=${page + 1}&search=" + enc(query.plainText.trim())
        val text = try {
            ctx.get(url, mapOf("Authorization" to "Bearer ${token(ctx)}", "Accept" to "application/json"))
        } catch (e: java.io.IOException) {
            if (!e.message.orEmpty().startsWith("HTTP 401")) throw e
            ctx.get(url, mapOf("Authorization" to "Bearer ${token(ctx, true)}", "Accept" to "application/json"))
        }
        val rows = json.parseToJsonElement(text) as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        return rows.mapNotNull { r ->
            val id = r.str("id") ?: return@mapNotNull null
            ctx.hit((r.str("name") ?: return@mapNotNull null).replace(Regex("\\s+"), " "), r.long("size"), ctx.site + "api/torrent/$id/download", r.str("url"),
                r.int("seeders"), r.int("leechers"))
        }
    }
}

/**
 * UNIT3D trackers with an API key (Prowlarr's Unit3dBase): api/torrents/filter. Most UNIT3D sites
 * come as definition files; Memphis and Bittorrentfiles are listed by Prowlarr as coded ones.
 */
class Unit3d(override val id: String, override val name: String, override val description: String, link: String, override val language: String) : NativeTracker() {
    override val links = listOf(link)
    override val needsSession = false
    override val settings = listOf(key("apikey", Texts.get("search.tracker.label.cl_api_profil_rglages_api")))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val url = ctx.site + "api/torrents/filter?api_token=" + enc(ctx.cfg("apikey")) + "&name=" + enc(query.plainText) + "&perPage=100&page=${page + 1}"
        return json.parseToJsonElement(ctx.get(url, mapOf("Accept" to "application/json"))).arr("data").orEmpty().mapNotNull { r ->
            val a = r.obj("attributes")
            ctx.hit(a.str("name") ?: return@mapNotNull null, a.long("size"), a.str("download_link") ?: return@mapNotNull null, a.str("details_link"),
                a.int("seeders"), a.int("leechers"))
        }
    }

    companion object {
        val ALL = listOf(
            Unit3d("memphis", "Memphis", "Memphis : films, séries, général (français)", "https://memphis.fit/", "fr-FR"),
            Unit3d("bittorrentfiles", "Bittorrentfiles", "Bittorrentfiles : films, séries, général (allemand)", "https://bittorrentfiles.me/", "de-DE"),
        )
    }
}
