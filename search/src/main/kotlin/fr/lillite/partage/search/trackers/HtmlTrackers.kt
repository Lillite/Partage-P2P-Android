package fr.lillite.partage.search.trackers

import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.i18n.Texts

/*
 * Private trackers read from their pages with the user's session, ported from Prowlarr's own code
 * (GPL-3.0). The user signs in on the site in the app's page; the app never sees the password.
 */

/** IPTorrents (Prowlarr's IPTorrents). */
object IPTorrents : NativeTracker() {
    override val id = "iptorrents"
    override val name = "IPTorrents"
    override val description = Texts.get("search.tracker.desc.iptorrents_gnral")
    override val links = listOf("https://iptorrents.com/", "https://iptorrents.me/", "https://nemo.iptorrents.com/", "https://ipt.getcrazy.me/",
        "https://ipt.findnemo.net/", "https://ipt.beelyrics.net/", "https://ipt.venom.global/", "https://ipt.workisboring.net/", "https://ipt.lol/",
        "https://ipt.cool/", "https://ipt.world/", "https://ipt.octopus.town/")
    override val settings = listOf(check("freeleech", Texts.get("search.tracker.label.seulement_les_torrents_freeleech")))

    private val bad = Regex("[\\u0000-\\u0008\\u000A-\\u001F\\u0100-\\uFFFF]")
    private val req = Regex("[(\\[{]REQ(UEST(ED)?)?[)\\]}]", RegexOption.IGNORE_CASE)

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val url = ctx.site + "t?q=" + enc("+(" + query.plainText + ")") + (if (ctx.flag("freeleech")) "&free=on" else "") + "&p=${page + 1}"
        val doc = ctx.doc(url)
        val heads = doc.select("table#torrents > thead > tr > th").map { it.text().trim() }
        fun col(name: String, def: Int) = heads.indexOfFirst { it.contains(name, true) }.takeIf { it >= 0 } ?: def
        return doc.select("table#torrents > tbody > tr").mapNotNull { row ->
            val a = row.selectFirst("a.hv") ?: return@mapNotNull null
            val dl = row.selectFirst("a[href^=\"/download.php/\"]") ?: return@mapNotNull null
            var c = if (row.children().size == 10) 7 else 6
            col("snatches", c++); val s = col("seeders", c++); val l = col("leechers", c)
            val title = req.replace(bad.replace(a.text(), ""), "").trim(' ', '-', ':')
            ctx.hit(title, bytes(row.cell(col("size", 5))), ctx.abs(dl.attr("href")), ctx.abs(a.attr("href")), num(row.cell(s)), num(row.cell(l)))
        }
    }
}

/** TorrentDay (Prowlarr's TorrentDay): t.json with the session. */
object TorrentDay : NativeTracker() {
    override val id = "torrentday"
    override val name = "TorrentDay"
    override val description = Texts.get("search.tracker.desc.torrentday_gnral")
    override val links = listOf("https://tday.love/", "https://torrentday.cool/", "https://secure.torrentday.com/", "https://classic.torrentday.com/",
        "https://www.torrentday.com/", "https://www.torrentday.me/", "https://torrentday.it/", "https://td.findnemo.net/", "https://td.getcrazy.me/",
        "https://td.venom.global/", "https://td.workisboring.net/", "https://tday.findnemo.net/", "https://tday.getcrazy.me/", "https://tday.venom.global/",
        "https://tday.workisboring.net/")
    override val pageable = false
    override val settings = listOf(check("freeleech", Texts.get("search.tracker.label.seulement_les_torrents_freeleech")))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val url = ctx.site + "t.json?" + (if (ctx.flag("freeleech")) ";free" else "") + ";q=" + enc(query.plainText)
        val rows = json.parseToJsonElement(ctx.get(url, mapOf("Accept" to "application/json"))) as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        return rows.mapNotNull { r ->
            val id = r.str("t") ?: return@mapNotNull null
            ctx.hit(r.str("name") ?: return@mapNotNull null, r.long("size"), ctx.site + "download.php/$id/$id.torrent", ctx.site + "details.php?id=$id",
                r.int("seeders"), r.int("leechers"))
        }
    }
}

/** Speed.cd (Prowlarr's SpeedCD). */
object SpeedCD : NativeTracker() {
    override val id = "speedcd"
    override val name = "Speed.cd"
    override val description = Texts.get("search.tracker.desc.speed_cd_gnral")
    override val links = listOf("https://speed.cd/", "https://speed.click/", "https://speeders.me/")
    override val loginPath = "checkpoint/"
    override val settings = listOf(check("freeleech", Texts.get("search.tracker.label.seulement_les_torrents_freeleech")), check("norar", Texts.get("search.tracker.label.sans_archives_rar")))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val parts = buildList {
            if (ctx.flag("freeleech")) add("freeleech")
            if (ctx.flag("norar")) add("norar")
            add("q"); add(enc(query.plainText))
            if (page > 0) { add("p"); add((page + 1).toString()) }
        }
        val doc = ctx.doc(ctx.site + "browse/" + parts.joinToString("/"))
        return doc.select("div.boxContent > table > tbody > tr").mapNotNull { row ->
            val a = row.selectFirst("td:nth-child(2) > div > a[href^=\"/t/\"]") ?: return@mapNotNull null
            val dl = row.selectFirst("td:nth-child(4) a[href^=\"/download/\"]") ?: return@mapNotNull null
            ctx.hit(a.text(), bytes(row.selectFirst("td:nth-child(6)")?.text()), ctx.abs(dl.attr("href")), ctx.abs(a.attr("href")),
                num(row.selectFirst("td:nth-child(8)")?.text()), num(row.selectFirst("td:nth-child(9)")?.text()))
        }
    }
}

/** BakaBT: anime (Prowlarr's BakaBT). One page of results. */
object BakaBT : NativeTracker() {
    override val id = "bakabt"
    override val name = "BakaBT"
    override val description = Texts.get("search.tracker.desc.bakabt_anime")
    override val links = listOf("https://bakabt.me/")
    override val pageable = false
    override val settings = listOf(check("adult", Texts.get("search.tracker.label.inclure_le_contenu_adulte")), check("romaji", Texts.get("search.tracker.label.ajouter_aussi_le_titre_romaji")))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val term = Regex(".*(?=\\s(?:[Ee]\\d+|\\d+)$)").find(query.plainText)?.value ?: query.plainText
        val doc = ctx.doc(ctx.site + "browse.php?only=0" + (if (ctx.flag("adult")) "&hentai=1" else "") +
            "&incomplete=1&lossless=1&hd=1&multiaudio=1&bonus=1&reorder=1&q=" + enc(term))
        return doc.select(".torrents tr.torrent, .torrents tr.torrent_alt").flatMap { row ->
            val a = row.selectFirst("a.title, a.alt_title") ?: return@flatMap emptyList()
            val peers = row.select(".peers a")
            if (peers.size < 2) return@flatMap emptyList()
            val title = a.text().trim()
            val cut = listOf(title.indexOf('('), title.indexOf('[')).filter { it >= 0 }.minOrNull() ?: title.length
            val info = title.substring(cut)
            var names = title.substring(0, cut).split(" | ").filter { it.isNotBlank() }
            if (names.size > 1 && !ctx.flag("romaji")) names = names.drop(1)
            names.map { n ->
                ctx.hit((n + info).trim(), bytes(row.selectFirst(".size")?.text()), ctx.abs(peers[0].attr("href")), ctx.abs(a.attr("href")),
                    num(peers[0].text()), num(peers[1].text()))
            }
        }
    }
}

/** PreToMe (Prowlarr's PreToMe). */
object PreToMe : NativeTracker() {
    override val id = "pretome"
    override val name = "PreToMe"
    override val description = Texts.get("search.tracker.desc.pretome_gnral")
    override val links = listOf("https://pretome.info/")
    override val pageable = false

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val doc = ctx.doc(ctx.site + "browse.php?st=1&tf=all&search=" + enc(query.plainText))
        return doc.select("table > tbody > tr.browse").mapNotNull { row ->
            val d = row.selectFirst("a[href^=\"details.php?id=\"]") ?: return@mapNotNull null
            val dl = row.selectFirst("a[href^=\"download.php\"]") ?: return@mapNotNull null
            ctx.hit(d.attr("title").ifBlank { d.text() }, bytes(row.selectFirst("td:nth-of-type(8)")?.text()), ctx.abs(dl.attr("href")), ctx.abs(d.attr("href")),
                num(row.selectFirst("td:nth-of-type(10)")?.text()), num(row.selectFirst("td:nth-of-type(11)")?.text()))
        }
    }
}

/** XSpeeds (Prowlarr's XSpeeds). */
object XSpeeds : NativeTracker() {
    override val id = "xspeeds"
    override val name = "XSpeeds"
    override val description = Texts.get("search.tracker.desc.xspeeds_gnral_royaume_uni")
    override val links = listOf("https://www.xspeeds.eu/")
    override val pageable = false

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val term = query.plainText.replace(Regex("[ -._]+"), " ").trim()
        val doc = ctx.doc(ctx.site + "browse.php?category=0&include_dead_torrents=yes&sort=added&order=desc&do=search&search_type=t_name&keywords=" + enc(term))
        return doc.select("table#sortabletable > tbody > tr:has(a[href*=\"details.php?id=\"])").mapNotNull { row ->
            val d = row.selectFirst("div > a[href*=\"details.php?id=\"]") ?: return@mapNotNull null
            val dl = row.selectFirst("a[href*=\"download.php\"]") ?: return@mapNotNull null
            ctx.hit(d.text(), bytes(row.selectFirst("td:nth-of-type(5)")?.text()), ctx.abs(dl.attr("href")), ctx.abs(d.attr("href")),
                num(row.selectFirst("td:nth-of-type(7)")?.text()), num(row.selectFirst("td:nth-of-type(8)")?.text()))
        }
    }
}

/** Libble: music, Gazelle pages (Prowlarr's Libble). */
object Libble : NativeTracker() {
    override val id = "libble"
    override val name = "Libble"
    override val description = Texts.get("search.tracker.desc.libble_musique")
    override val links = listOf("https://libble.me/")
    private val year = Regex("\\[(\\d{4})]$")

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val doc = ctx.doc(ctx.site + "torrents.php?action=advanced&order_by=time&order_way=desc&searchstr=" + enc(query.plainText.trim()) + "&page=${page + 1}")
        val out = ArrayList<SearchHit>()
        for (g in doc.select("table#torrent_table > tbody > tr.group:has(strong > a[href*=\"torrents.php?id=\"])")) {
            val album = g.selectFirst("strong > a[href*=\"torrents.php?id=\"]") ?: continue
            val groupId = Regex("[?&]id=(\\d+)").find(album.attr("href"))?.groupValues?.get(1) ?: continue
            val artists = g.select("strong > a[href*=\"artist.php?id=\"]").joinToString(", ") { it.text().trim() }.ifBlank { "Various Artists" }
            val y = year.find(g.selectFirst("td:nth-child(4) > strong")?.text()?.trim().orEmpty())?.value.orEmpty()
            for (row in doc.select("table#torrent_table > tbody > tr.group_torrent.groupid_$groupId:has(a[href*=\"torrents.php?id=\"])")) {
                val d = row.selectFirst("a[href^=\"torrents.php?id=\"]") ?: continue
                val dl = row.selectFirst("a[href^=\"torrents.php?action=download&id=\"]") ?: continue
                val tags = d.textNodes().firstOrNull()?.text()?.trim(' ', '/').orEmpty()
                out += ctx.hit("$artists - ${album.text().trim()} $y $tags".trim(' ', '-'), bytes(row.selectFirst("td:nth-child(4)")?.text()),
                    ctx.abs(dl.attr("href")), ctx.abs(d.attr("href")), num(row.selectFirst("td:nth-child(6)")?.text()), num(row.selectFirst("td:nth-child(7)")?.text()))
            }
        }
        return out
    }
}

/** Torrent-Syndikat: German, API key (Prowlarr's TorrentSyndikat). */
object TorrentSyndikat : NativeTracker() {
    override val id = "torrentsyndikat"
    override val name = "Torrent-Syndikat"
    override val description = Texts.get("search.tracker.desc.torrent_syndikat_gnral_allemand")
    override val links = listOf("https://torrent-syndikat.org/")
    override val language = "de-DE"
    override val needsSession = false
    override val pageable = false
    override val settings = listOf(key("apikey", Texts.get("search.tracker.label.cl_api_profil")), check("ponly", Texts.get("search.tracker.label.seulement_les_produits_pas_de_packs")))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val term = Regex("(^|\\s)(s\\d{2})(\\s|$)", RegexOption.IGNORE_CASE).replace(query.plainText.trim(), "$1$2*$3")
        val url = ctx.site + "api_9djWe8Tb2NE3p6opyqnh/v1/browse.php?apikey=" + enc(ctx.cfg("apikey")) + "&limit=50&ponly=" + ctx.flag("ponly") + "&searchstring=" + enc(term)
        return json.parseToJsonElement(ctx.get(url)).arr("rows").orEmpty().mapNotNull { r ->
            val id = r.str("id") ?: return@mapNotNull null
            ctx.hit(r.str("name") ?: return@mapNotNull null, r.long("size"), ctx.site + "download.php?id=$id&apikey=" + enc(ctx.cfg("apikey")),
                ctx.site + "details.php?id=$id", r.int("seeders"), r.int("leechers"))
        }
    }
}

/** UniOtaku: anime, Brazil (Prowlarr's Uniotaku). The .torrent is on the details page. */
object Uniotaku : NativeTracker() {
    override val id = "uniotaku"
    override val name = "UniOtaku"
    override val description = Texts.get("search.tracker.desc.uniotaku_anime_brsilien")
    override val links = listOf("https://tracker.uniotaku.com/")
    override val language = "pt-BR"
    override val settings = listOf(check("freeleech", Texts.get("search.tracker.label.seulement_les_torrents_freeleech")))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val term = "%" + query.plainText.replace(Regex("[ -._]+"), "%").trim() + "%"
        val url = ctx.site + "torrents_.php?categoria=0&grupo=0&status=" + (if (ctx.flag("freeleech")) "1" else "0") +
            "&ordenar=0&start=${page * 100}&length=100&search%5Bvalue%5D=" + enc(term) + "&search%5Bregex%5D=false"
        return json.parseToJsonElement(ctx.get(url)).arr("data").orEmpty().mapNotNull { item ->
            val cells = item as? kotlinx.serialization.json.JsonArray ?: return@mapNotNull null
            fun cell(i: Int) = (cells.getOrNull(i) as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
            val a = org.jsoup.Jsoup.parse(cell(0)).selectFirst("a[href^=\"torrents-details.php?id=\"]") ?: return@mapNotNull null
            val team = org.jsoup.Jsoup.parse(cell(7)).selectFirst("a[href*=\"teams-view.php?id=\"]")?.text()?.trim()
            val details = ctx.abs(a.attr("href"))
            ctx.hit(a.text().trim() + (team?.takeIf { it.isNotEmpty() }?.let { " [$it]" } ?: ""), bytes(cell(6)), details, details, num(cell(3)), num(cell(4)))
        }
    }

    override suspend fun resolveDownload(ctx: Ctx, url: String): String =
        ctx.doc(url).selectFirst("a[href^=\"download.php?id=\"]")?.attr("href")?.let(ctx::abs) ?: throw java.io.IOException(Texts.get("search.tracker.error.lien_de_tlchargement_introuvable", name))
}

/** NorBits: Norway (Prowlarr's NorBits). */
object NorBits : NativeTracker() {
    override val id = "norbits"
    override val name = "NorBits"
    override val description = Texts.get("search.tracker.desc.norbits_gnral_norvgien")
    override val links = listOf("https://norbits.net/")
    override val language = "nb-NO"
    override val pageable = false
    override val settings = listOf(check("freeleech", Texts.get("search.tracker.label.seulement_les_torrents_freeleech")), check("fullsearch", Texts.get("search.tracker.label.chercher_aussi_dans_les_descriptions")))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val doc = ctx.doc(ctx.site + "browse.php?search=" + enc(query.plainText) + "&incldead=1&fullsearch=" + (if (ctx.flag("fullsearch")) "1" else "0") +
            "&scenerelease=0" + if (ctx.flag("freeleech")) "&FL=1" else "")
        return doc.select("#torrentTable > tbody > tr").drop(1).mapNotNull { row ->
            val d = row.selectFirst("td:nth-of-type(2) > a[href*=\"details.php?id=\"]") ?: return@mapNotNull null
            val dl = row.selectFirst("td:nth-of-type(2) > a[href*=\"download.php?id=\"]") ?: return@mapNotNull null
            ctx.hit(d.attr("title").ifBlank { d.text() }, bytes(row.selectFirst("td:nth-of-type(7)")?.text()), ctx.abs(dl.attr("href")), ctx.abs(d.attr("href")),
                num(row.selectFirst("td:nth-of-type(9)")?.text()), num(row.selectFirst("td:nth-of-type(10)")?.text()))
        }
    }
}

/** ImmortalSeed (Prowlarr's ImmortalSeed), same pages as XSpeeds. */
object ImmortalSeed : NativeTracker() {
    override val id = "immortalseed"
    override val name = "ImmortalSeed"
    override val description = Texts.get("search.tracker.desc.immortalseed_gnral")
    override val links = listOf("https://immortalseed.me/")
    override val pageable = false
    override val delayMs = 5_000L

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val term = query.plainText.replace(Regex("[ -._]+"), " ").trim()
        val doc = ctx.doc(ctx.site + "browse.php?category=0&include_dead_torrents=yes&sort=added&order=desc&do=search&search_type=t_name&keywords=" + enc(term))
        return doc.select("table#sortabletable > tbody > tr:has(a[href*=\"details.php?id=\"])").mapNotNull { row ->
            val d = row.selectFirst("div > a[href*=\"details.php?id=\"]") ?: return@mapNotNull null
            val title = (row.selectFirst(".tooltip-content > div:nth-of-type(1)") ?: d).text().trim()
            val dl = row.selectFirst("a[href*=\"download.php\"]") ?: return@mapNotNull null
            ctx.hit(title, bytes(row.selectFirst("td:nth-of-type(5)")?.text()), ctx.abs(dl.attr("href")), ctx.abs(d.attr("href")),
                num(row.selectFirst("td:nth-of-type(7)")?.text()), num(row.selectFirst("td:nth-of-type(8)")?.text()))
        }
    }
}

/** RevolutionTT (Prowlarr's RevolutionTT). Asks for 48 h of seeding. */
object RevolutionTT : NativeTracker() {
    override val id = "revolutiontt"
    override val name = "RevolutionTT"
    override val description = Texts.get("search.tracker.desc.revolutiontt_gnral")
    override val links = listOf("https://revott.me/")
    override val pageable = false
    override val settings = listOf(info(Texts.get("search.tracker.label.rgle_du_site_48_h_de_partage_au_moins_pa")))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val doc = ctx.doc(ctx.site + "browse.php?incldead=1&titleonly=1&search=" + enc(query.plainText))
        return doc.select("#torrents-table > tbody > tr").drop(1).mapNotNull { row ->
            val d = row.selectFirst(".br_right > a") ?: return@mapNotNull null
            val dl = row.selectFirst("td:nth-child(4) > a") ?: return@mapNotNull null
            val title = (d.selectFirst("b")?.text() ?: d.text()).removePrefix("[REQ] ")
            val size = row.selectFirst("td:nth-child(7)")?.html()?.substringBefore('<')?.trim()
            ctx.hit(title, bytes(size), ctx.abs(dl.attr("href")), ctx.abs(d.attr("href")),
                num(row.selectFirst("td:nth-child(9)")?.text()), num(row.selectFirst("td:nth-child(10)")?.text()))
        }
    }
}

/** TorrentBytes (Prowlarr's TorrentBytes). */
object TorrentBytes : NativeTracker() {
    override val id = "torrentbytes"
    override val name = "TorrentBytes"
    override val description = Texts.get("search.tracker.desc.torrentbytes_gnral")
    override val links = listOf("https://www.torrentbytes.net/")
    override val pageable = false

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val doc = ctx.doc(ctx.site + "browse.php?incldead=1&sc=1&search=" + enc(query.plainText))
        val out = ArrayList<SearchHit>()
        for (row in doc.select("table > tbody:has(tr > td.colhead) > tr:not(:has(td.colhead))")) {
            val d = row.selectFirst("td:nth-of-type(2) a:nth-of-type(2)") ?: continue
            val title = d.attr("title").ifBlank { d.textNodes().firstOrNull()?.text()?.trim().orEmpty() }
            if (title.isBlank()) break
            val dl = row.selectFirst("td:nth-of-type(2) a") ?: continue
            out += ctx.hit(title, bytes(row.selectFirst("td:nth-of-type(7)")?.text()), ctx.abs(dl.attr("href")), ctx.abs(d.attr("href")),
                num(row.selectFirst("td:nth-of-type(9)")?.text()), num(row.selectFirst("td:nth-of-type(10)")?.text()))
        }
        return out
    }
}

/** BIT-HDTV (Prowlarr's BitHDTV). */
object BitHDTV : NativeTracker() {
    override val id = "bithdtv"
    override val name = "BIT-HDTV"
    override val description = Texts.get("search.tracker.desc.bit_hdtv_sries_et_films_hd")
    override val links = listOf("https://www.bit-hdtv.com/")
    override val pageable = false

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val doc = ctx.doc(ctx.site + "torrents.php?cat=0&options=0&search=" + enc(query.plainText))
        doc.select("#needseed").remove()
        val table = doc.selectFirst("table[align=center] + br + table > tbody") ?: return emptyList()
        return table.children().drop(1).mapNotNull { row ->
            val a = row.children().getOrNull(2)?.selectFirst("a") ?: return@mapNotNull null
            val dl = row.selectFirst("a[href^=\"download.php\"]") ?: return@mapNotNull null
            ctx.hit(a.attr("title").ifBlank { a.text() }, bytes(row.cell(6)), ctx.abs(dl.attr("href")), ctx.abs(a.attr("href")), num(row.cell(8)), num(row.cell(9)))
        }
    }
}

/** SceneHD: JSON with the passkey (Prowlarr's SceneHD). */
object SceneHD : NativeTracker() {
    override val id = "scenehd"
    override val name = "SceneHD"
    override val description = Texts.get("search.tracker.desc.scenehd_releases_scne_hd")
    override val links = listOf("https://scenehd.org/")
    override val needsSession = false
    override val pageable = false
    override val settings = listOf(key("passkey", Texts.get("search.tracker.label.passkey_profil")))

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val body = ctx.get(ctx.site + "browse.php?api=&passkey=" + enc(ctx.cfg("passkey")) + "&search=" + enc(query.plainText))
        if (body.contains("User not found or passkey not set")) throw java.io.IOException(Texts.get("search.tracker.error.passkey_refuse", name))
        val rows = json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        return rows.mapNotNull { r ->
            val id = r.str("id") ?: return@mapNotNull null
            ctx.hit(r.str("name") ?: return@mapNotNull null, r.long("size"), ctx.site + "download.php?id=$id&passkey=" + enc(ctx.cfg("passkey")),
                ctx.site + "details.php?id=$id", r.int("seeders"), r.int("leechers"))
        }
    }
}

/** Shazbat: séries (Prowlarr's Shazbat). A search lists shows; their torrent pages are read (2 by default, 5 at most). */
object Shazbat : NativeTracker() {
    override val id = "shazbat"
    override val name = "Shazbat"
    override val description = Texts.get("search.tracker.desc.shazbat_sries")
    override val links = listOf("https://www.shazbat.tube/")
    override val loginPath = "login"
    override val pageable = false
    override val delayMs = 5_100L
    override val settings = listOf(select("shows", Texts.get("search.tracker.label.pages_de_sries_lues_par_recherche"), linkedMapOf("1" to "1", "2" to "2", "3" to "3", "4" to "4", "5" to "5"), "2"))
    private val info = Regex("\\((?<size>\\d+)\\)\\s*:(?<s>\\d+) / :(?<l>\\d+)$")

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        var term = Regex("\\b[S|E]\\d+\\b", RegexOption.IGNORE_CASE).replace(query.plainText, "")
        term = Regex("(.+)\\b\\d{4}(\\.\\d{2}\\.\\d{2})?\\b").replace(term, "$1")
        term = Regex("[.\\s()\\[\\]]+").replace(term, " ").lowercase().trim()
        val xhr = mapOf("X-Requested-With" to "XMLHttpRequest", "Referer" to ctx.site)
        val first = ctx.doc(ctx.site + "search?search=" + enc(term) + "&portlet=true", xhr)
        val out = ArrayList(rows(ctx, first))
        val limit = ctx.cfg("shows").toIntOrNull()?.coerceIn(1, 5) ?: 2
        for (show in first.select("div.show[data-id]").take(limit)) {
            val id = show.attr("data-id")
            val page2 = ctx.doc(ctx.site + "show?id=$id&show_mode=torrents&portlet=true&tab=true", xhr + ("Referer" to ctx.site + "show?id=$id"))
            out += rows(ctx, page2)
        }
        return out
    }

    private fun rows(ctx: Ctx, doc: org.jsoup.nodes.Document) = doc.select("#torrent-table tr.eprow, table tr.eprow").mapNotNull { row ->
        val dl = row.selectFirst("td:nth-of-type(5) a[href^=\"load_torrent?\"]") ?: return@mapNotNull null
        val details = row.selectFirst("td:nth-of-type(5) [href^=\"torrent_info?\"]")?.attr("href")?.let(ctx::abs)
        val title = row.selectFirst("td:nth-of-type(3)")?.textNodes()?.firstOrNull { it.text().isNotBlank() }?.text()?.trim() ?: return@mapNotNull null
        val m = info.find(row.selectFirst("td:nth-of-type(4)")?.text()?.trim().orEmpty())
        ctx.hit(title, m?.groups?.get("size")?.value?.toLongOrNull() ?: 0, ctx.abs(dl.attr("href")), details,
            m?.groups?.get("s")?.value?.toIntOrNull() ?: 0, m?.groups?.get("l")?.value?.toIntOrNull() ?: 0)
    }
}

/** PiXELHD (Prowlarr's PixelHD). */
object PixelHD : NativeTracker() {
    override val id = "pixelhd"
    override val name = "PiXELHD"
    override val description = Texts.get("search.tracker.desc.pixelhd_films_hd")
    override val links = listOf("https://pixelhd.me/")
    override val pageable = false

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val doc = ctx.doc(ctx.site + "torrents.php?order_by=time&order_way=desc&groupname=" + enc(query.plainText))
        val out = ArrayList<SearchHit>()
        for (group in doc.select("div.browsePoster")) {
            val name = group.selectFirst("strong:has(a[title=\"View Torrent\"])")?.text()?.replace(" ]", "]").orEmpty()
            for (row in group.select("tr.group_torrent:has(a[href^=\"torrents.php?id=\"])")) {
                val d = row.selectFirst("a[href^=\"torrents.php?id=\"]") ?: continue
                val dl = row.selectFirst("a[href^=\"torrents.php?action=download\"]") ?: continue
                out += ctx.hit("$name ${d.text().trim()}".trim(), bytes(row.selectFirst("td:nth-child(4)")?.text()), ctx.abs(dl.attr("href")), ctx.abs(d.attr("href")),
                    num(row.selectFirst("td:nth-child(7)")?.text()), num(row.selectFirst("td:nth-child(8)")?.text()))
            }
        }
        return out.distinctBy { it.link }
    }
}

/** AniDUB: anime (russe) (Prowlarr's Anidub). Each result page holds the releases of one title. */
object Anidub : NativeTracker() {
    override val id = "anidub"
    override val name = "AniDUB"
    override val description = Texts.get("search.tracker.desc.anidub_anime_doubls_russe")
    override val links = listOf("https://tr.anidub.com/")
    override val language = "ru-RU"
    override val loginPath = "index.php"
    override val pageable = false
    private const val PAGES = 8

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0) return emptyList()
        val story = Regex("(?:[SsEe]?\\d{1,4}){1,2}$").replace(query.plainText, "").trimEnd()
        val form = listOf("do" to "search", "subaction" to "search", "search_start" to "1", "full_search" to "1", "result_from" to "1", "story" to story,
            "titleonly" to "3", "searchuser" to "", "replyless" to "0", "replylimit" to "0", "searchdate" to "0", "beforeafter" to "after",
            "sortby" to "", "resorder" to "desc", "showposts" to "1")
        val list = org.jsoup.Jsoup.parse(ctx.post(ctx.site + "index.php?do=search", form), ctx.site)
        val out = ArrayList<SearchHit>()
        for (link in list.select(".searchitem > h3 > a[href], #dle-content > .story > .story_h > .lcol > h2 > a[href]").take(PAGES)) {
            val url = link.absUrl("href").ifBlank { continue }
            val doc = ctx.doc(url)
            val base = doc.selectFirst("#news-title")?.text()?.trim() ?: continue
            for (t in doc.select("#tabs .torrent_c > div")) {
                val q = when (t.parent()?.id()?.trim()?.lowercase()) {
                    "tv720" -> "HDTV 720p"; "tv1080" -> "HDTV 1080p"; "bd720" -> "BDRip 720p"; "bd1080" -> "BDRip 1080p"; "hwp" -> "SDTV"
                    null, "" -> null; else -> t.parent()?.id()
                }
                val id = t.id().removePrefix("torrent_").removeSuffix("_info").ifBlank { continue }
                out += ctx.hit(if (q != null) "$base [$q]" else base, bytes(t.selectFirst(".list.down > .red")?.text()), ctx.site + "engine/download.php?id=$id", url,
                    num(t.selectFirst(".list.down > .li_distribute_m")?.text()), num(t.selectFirst(".list.down > .li_swing_m")?.text()))
            }
        }
        return out
    }
}

/** AniDex: public anime index (Prowlarr's Anidex). */
object Anidex : NativeTracker() {
    override val id = "anidex"
    override val name = "AniDex"
    override val description = Texts.get("search.tracker.desc.anidex_anime_public")
    override val links = listOf("https://anidex.info/")
    override val type = "public"
    override val needsSession = false

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val doc = ctx.doc(ctx.site + "?page=search&s=upload_timestamp&o=desc&group_id=0&q=" + enc(query.plainText) + "&offset=${page * 50}")
        return doc.select("div#content table > tbody > tr").mapNotNull { row ->
            val title = row.selectFirst("td:nth-child(3) span")?.attr("title")?.trim()?.ifBlank { null } ?: return@mapNotNull null
            val link = row.selectFirst("a[href^=\"magnet:?\"]")?.attr("href") ?: row.selectFirst("a[href^=\"/dl/\"]")?.attr("href")?.let(ctx::abs) ?: return@mapNotNull null
            val details = row.selectFirst("td:nth-child(3) a")?.attr("href")?.let(ctx::abs)
            val hit = ctx.hit(title, bytes(row.selectFirst("td:nth-child(7)")?.text()), link, details, num(row.selectFirst("td:nth-child(9)")?.text()),
                num(row.selectFirst("td:nth-child(10)")?.text()))
            hit
        }
    }
}
