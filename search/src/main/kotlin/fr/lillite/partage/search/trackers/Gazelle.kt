package fr.lillite.partage.search.trackers

import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.json.JsonObject

/**
 * Gazelle trackers (ajax.php?action=browse), after Prowlarr's GazelleBase, Redacted and Orpheus.
 * Signed in with the user's session, or with the API key the site gives ([apiKey]: how it goes in
 * the Authorization header). Freeleech tokens are spent only if the user says so.
 */
open class Gazelle(
    override val id: String,
    override val name: String,
    override val description: String,
    link: String,
    override val language: String = "en-US",
    /** Sites whose API takes a key: Authorization header built from it. */
    private val apiKey: ((String) -> String)? = null,
    /** "music": Artist - Album (Year) [Format Encoding] [Media]; "movie": release name. */
    private val style: String = "music",
    override val delayMs: Long = 2_000,
) : NativeTracker() {
    override val links = listOf(link)
    override val needsSession = apiKey == null
    override val settings = (if (apiKey != null) listOf(key("apikey", Texts.get("search.tracker.label.cl_api"), Texts.get("search.tracker.label.gazelleKeyWhere"))) else emptyList()) +
        listOf(TOKENS, check("freeleech", Texts.get("search.tracker.label.seulement_les_torrents_freeleech")))

    private fun headers(ctx: Ctx) = apiKey?.let { mapOf("Authorization" to it(ctx.cfg("apikey"))) } ?: emptyMap()

    override fun downloadHeaders(ctx: Ctx, url: String) = headers(ctx)

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val url = ctx.site + "ajax.php?action=browse&order_by=time&order_way=desc&searchstr=" + enc(query.plainText.replace('.', ' ')) +
            (if (ctx.flag("freeleech")) "&freetorrent=1" else "") + "&page=${page + 1}"
        val root = json.parseToJsonElement(ctx.get(url, headers(ctx) + ("Accept" to "application/json")))
        if (root.str("status") != "success") throw java.io.IOException("$name : ${root.str("error") ?: "réponse refusée"}")
        val resp = root.obj("response")
        val out = ArrayList<SearchHit>()
        for (g in resp.arr("results").orEmpty()) {
            val torrents = g.arr("torrents")
            if (torrents == null) {
                out += hitOf(ctx, g as JsonObject, null)
            } else for (t in torrents) out += hitOf(ctx, g as JsonObject, t as JsonObject)
        }
        val pages = resp.int("pages")
        return if (pages in 1..page) emptyList() else out
    }

    private fun hitOf(ctx: Ctx, g: JsonObject, t: JsonObject?): SearchHit {
        val src = t ?: g
        val id = src.str("torrentId") ?: ""
        val free = src.bool("isFreeLeech") || src.bool("isNeutralLeech") || src.bool("isPersonalFreeLeech")
        val token = ctx.cfg("usetoken") != "0" && src.bool("canUseToken") && !free
        val download = ctx.site + (if (apiKey != null) "ajax.php" else "torrents.php") + "?action=download&id=$id" + if (token) "&usetoken=1" else ""
        val details = ctx.site + "torrents.php?id=${g.str("groupId")}&torrentid=$id"
        return ctx.hit(title(g, t), src.long("size"), download, details, src.int("seeders"), src.int("leechers"))
    }

    protected open fun title(g: JsonObject, t: JsonObject?): String {
        val group = html(g.str("groupName"))
        if (t == null) return group
        if (style == "movie") {
            val release = html(t.str("releaseName") ?: t.str("fileName"))
            if (release.isNotEmpty()) return release
            return listOf(group, g.str("groupYear")?.let { "($it)" }, t.str("resolution"), t.str("source"), t.str("codec"), t.str("media"))
                .filter { !it.isNullOrBlank() }.joinToString(" ")
        }
        val artist = html(g.str("artist"))
        var title = (if (artist.isNotEmpty()) "$artist - " else "") + group + (g.str("groupYear")?.takeIf { it.isNotBlank() && it != "0" }?.let { " ($it)" } ?: "")
        g.str("releaseType")?.takeIf { it.isNotBlank() && it != "Unknown" }?.let { title += " [$it]" }
        t.str("remasterTitle")?.takeIf { it.isNotBlank() }?.let { title += " [${"$it ${t.str("remasterYear").orEmpty()}".trim()}]" }
        val flags = mutableListOf("${t.str("format").orEmpty()} ${t.str("encoding").orEmpty()}".trim(), t.str("media").orEmpty())
        if (t.bool("hasLog")) flags += "Log (${t.int("logScore")}%)"
        if (t.bool("hasCue")) flags += "Cue"
        return "$title [${flags.filter { it.isNotBlank() }.joinToString(" / ")}]"
    }

    companion object {
        val ALL = listOf(
            Gazelle("redacted", "Redacted", "REDacted : musique (ex-PassTheHeadphones)", "https://redacted.sh/", apiKey = { it }),
            Gazelle("orpheus", "Orpheus", "Orpheus : musique", "https://orpheus.network/", apiKey = { "token $it" }),
            Gazelle("alpharatio", "AlphaRatio", "AlphaRatio : 0-day, général", "https://alpharatio.cc/", style = "movie", delayMs = 3_000),
            Gazelle("dicmusic", "DICMusic", "DICMusic : musique (chinois)", "https://dicmusic.com/", language = "zh-CN"),
            Gazelle("desigaane", "DesiGaane", Texts.get("search.tracker.desc.desigaane"), "https://desigaane.rocks/"),
            Gazelle("brokenstones", "BrokenStones", Texts.get("search.tracker.desc.brokenstones"), "https://brokenstones.is/", style = "movie"),
            Gazelle("greatposterwall", "GreatPosterWall", "GreatPosterWall : films (chinois)", "https://greatposterwall.com/", language = "zh-CN", style = "movie"),
            Gazelle("secret-cinema", "Secret Cinema", Texts.get("search.tracker.desc.secretcinema"), "https://secret-cinema.pw/", style = "movie"),
        )
    }
}
