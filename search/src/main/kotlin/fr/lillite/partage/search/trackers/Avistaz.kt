package fr.lillite.partage.search.trackers

import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.i18n.Texts
import java.util.concurrent.ConcurrentHashMap

/**
 * The AvistaZ network (AvistaZ, CinemaZ, PrivateHD, ExoticaZ, AnimeZ), after Prowlarr's AvistazBase. Their
 * only search API wants the user name, password and PID (passkey) for a token: these sites are the
 * exception where the app keeps the password, sealed by the phone's Keystore like every key.
 * The network allows one request every 6 s; it asks for 72 h of seeding at least (more for big files).
 */
class Avistaz(override val id: String, override val name: String, override val description: String, link: String) : NativeTracker() {
    override val links = listOf(link)
    override val needsSession = false
    override val pageable = true
    override val delayMs = 6_100L
    override val settings = listOf(
        need("username", Texts.get("search.tracker.label.nom_d_utilisateur")),
        key("password", Texts.get("search.tracker.label.mot_de_passe_gard_chiffr_sur_le_tlphone")),
        key("pid", Texts.get("search.tracker.label.pid_passkey_dans_ton_profil_sur_le_site")),
        check("freeleech", Texts.get("search.tracker.label.seulement_les_torrents_freeleech")),
        info(Texts.get("search.tracker.rule.avistaz")),
    )

    private suspend fun token(ctx: Ctx, renew: Boolean = false): String {
        val k = id + ctx.cfg("username")
        if (!renew) tokens[k]?.let { return it }
        val body = ctx.post(ctx.site + "api/v1/jackett/auth", listOf("username" to ctx.cfg("username"), "password" to ctx.cfg("password"), "pid" to ctx.cfg("pid").trim()),
            mapOf("Accept" to "application/json"))
        val t = json.parseToJsonElement(body).str("token") ?: throw java.io.IOException(Texts.get("search.tracker.error.identifiants_refuss", name))
        tokens[k] = t
        return t
    }

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val url = ctx.site + "api/v1/jackett/torrents?in=1&type=0&limit=50&page=${page + 1}&search=" + enc(query.plainText.trim()) +
            if (ctx.flag("freeleech")) "&discount%5B%5D=1" else ""
        val body = try {
            ctx.get(url, mapOf("Authorization" to "Bearer ${token(ctx)}", "Accept" to "application/json"))
        } catch (e: java.io.IOException) {
            if (e.message.orEmpty().startsWith("HTTP 404")) return emptyList()
            if (!e.message.orEmpty().startsWith("HTTP 401") && !e.message.orEmpty().startsWith("HTTP 412")) throw e
            ctx.get(url, mapOf("Authorization" to "Bearer ${token(ctx, renew = true)}", "Accept" to "application/json"))
        }
        return json.parseToJsonElement(body).arr("data").orEmpty().mapNotNull { r ->
            val download = r.str("download") ?: return@mapNotNull null
            ctx.hit(r.str("file_name") ?: r.str("release_title") ?: return@mapNotNull null, r.long("file_size"), download, r.str("url"), r.int("seed"), r.int("leech"))
        }
    }

    companion object {
        private val tokens = ConcurrentHashMap<String, String>()
        val ALL = listOf(
            Avistaz("avistaz", "AvistaZ", Texts.get("search.tracker.desc.avistaz"), "https://avistaz.to/"),
            Avistaz("cinemaz", "CinemaZ", Texts.get("search.tracker.desc.cinemaz"), "https://cinemaz.to/"),
            Avistaz("privatehd", "PrivateHD", Texts.get("search.tracker.desc.privatehd"), "https://privatehd.to/"),
            Avistaz("exoticaz", "ExoticaZ", "ExoticaZ : adulte", "https://exoticaz.to/"),
            Avistaz("animez", "AnimeZ", "AnimeZ (ex-AnimeTorrents) : anime, manga", "https://animez.to/"),
        )
    }
}
