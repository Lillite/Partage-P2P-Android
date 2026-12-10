package fr.lillite.partage.search

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** How to get a key a site asks for: plain steps, and the pages of the site that give it. */
data class KeyGuide(val steps: List<String>, val links: List<Pair<String, String>>)

/**
 * Builds the help shown next to a key field. Steps depend on the kind of key; links come only from
 * what the site's description itself points to (Prowlarr's notes), plus the site's home page:
 * no address is made up.
 */
object KeyGuides {
    private val HREF = Regex("href=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val ABSOLUTE = Regex("https?://[^\\s\"'<>)]+", RegexOption.IGNORE_CASE)
    private val PATH = Regex("(?<![\\w/.:])/?(?:[\\w-]+/)*[\\w-]+\\.php(?:\\?[\\w=&;-]+)?")

    fun forField(site: SiteInfo, field: String, label: String): KeyGuide {
        val kind = field.lowercase()
        val steps = mutableListOf("Connecte-toi sur ${site.name} dans ton navigateur.")
        when {
            kind.contains("passkey") || kind == "pid" || kind.contains("torrent_pass") || kind.contains("authkey") -> {
                steps += "Ouvre ton profil (« Mon compte », « Paramètres » ou « Profil ») : ${label.lowercase()} y est affiché."
                steps += "Autre moyen : télécharge un .torrent sur le site ; dans l'adresse du tracker, c'est la longue suite de lettres et de chiffres."
            }
            kind.contains("rss") -> steps += "Ouvre ton profil ou la page RSS du site : la clé RSS y est affichée."
            kind.contains("api") || kind.contains("token") || kind == "key" ->
                steps += "Ouvre ton profil, rubrique « Sécurité », « API », « Accès » ou « Intégrations », puis crée ou copie la clé API."
            else -> steps += "Ouvre ton profil sur le site : « $label » y est indiqué."
        }
        steps += "Copie-la et colle-la ici. Elle reste chiffrée sur ton téléphone et ne sert qu'à ce site."
        return KeyGuide(steps, links(site))
    }

    /** The site's own pages named in its description (key, profile, API pages), then its home page. */
    fun links(site: SiteInfo): List<Pair<String, String>> {
        val home = site.links.firstOrNull { it.startsWith("https://") } ?: site.links.firstOrNull() ?: return emptyList()
        val base = home.toHttpUrlOrNull() ?: return emptyList()
        val hosts = site.links.mapNotNull { it.toHttpUrlOrNull()?.host?.removePrefix("www.") }.toSet()
        val text = site.userSettings.joinToString(" ") { s -> listOf(s["default"], s["label"], s["help"]).joinToString(" ") { it?.toString().orEmpty() } }
        val found = LinkedHashSet<String>()
        (HREF.findAll(text).map { it.groupValues[1] } + ABSOLUTE.findAll(text).map { it.value } + PATH.findAll(text).map { it.value })
            .forEach { raw ->
                val u = base.resolve(raw.trim().trimEnd('.', ',', ';')) ?: return@forEach
                if (u.host.removePrefix("www.") !in hosts) return@forEach // never a link elsewhere
                val https = if (u.scheme == "http") u.newBuilder().scheme("https").build() else u
                if (https.encodedPath == "/" && https.query == null) return@forEach
                found += https.toString()
            }
        return found.take(4).map { url -> "Ouvrir " + (url.toHttpUrlOrNull()?.let { it.encodedPath + (it.query?.let { q -> "?$q" } ?: "") } ?: url) to url } +
            ("Ouvrir le site" to base.newBuilder().encodedPath("/").query(null).build().toString())
    }
}
