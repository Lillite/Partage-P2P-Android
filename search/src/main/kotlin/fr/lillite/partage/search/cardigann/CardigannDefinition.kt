package fr.lillite.partage.search.cardigann

import fr.lillite.partage.core.i18n.Texts
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/**
 * A site definition in the Cardigann format (Prowlarr, Jackett): how to search the site and read its
 * result rows. Only what the search needs is read; the definition stays a tree of maps and lists.
 */
class CardigannDefinition(val raw: Map<String, Any?>) : fr.lillite.partage.search.SiteInfo {
    override val id: String = str(raw["id"]) ?: error(Texts.get("search.cardigann.noId"))
    override val name: String = str(raw["name"]) ?: id
    override val description: String = str(raw["description"]).orEmpty()
    override val language: String = str(raw["language"]).orEmpty()
    /** public, semi-private or private. */
    override val type: String = str(raw["type"]) ?: "public"
    val encoding: String = str(raw["encoding"]) ?: "UTF-8"
    override val links: List<String> = list(raw["links"]).mapNotNull { str(it) }.map { if (it.endsWith("/")) it else "$it/" }
    val requestDelay: Double = str(raw["requestDelay"])?.toDoubleOrNull() ?: 0.0
    val settings: List<Map<String, Any?>> = list(raw["settings"]).mapNotNull { map(it) }
    val login: Map<String, Any?>? = map(raw["login"])
    val search: Map<String, Any?> = map(raw["search"]) ?: error(Texts.get("search.cardigann.noSearch"))
    val download: Map<String, Any?>? = map(raw["download"])
    val caps: Map<String, Any?> = map(raw["caps"]) ?: emptyMap()

    /** Site categories → Newznab category names ("Movies/HD", "TV/Anime", "Audio"…). */
    val categoryMap: List<Pair<String, String>> = list(caps["categorymappings"]).mapNotNull { m ->
        val o = map(m) ?: return@mapNotNull null
        val id = str(o["id"]) ?: return@mapNotNull null
        id to (str(o["cat"]) ?: "Other")
    }

    /** Settings' defaults: the values a definition expects in .Config.* when nobody set them. */
    override fun defaultConfig(): Map<String, Any?> = settings.associate { s ->
        val name = str(s["name"]) ?: ""
        val type = str(s["type"]).orEmpty().lowercase()
        name to when (type) {
            "checkbox" -> if (str(s["default"])?.equals("true", true) == true) "True" else null
            "multi-select" -> list(s["defaults"]).mapNotNull { str(it) }
            else -> str(s["default"])
        }
    }

    val needsAccount: Boolean get() = type != "public" || login != null

    /**
     * What only the user can give: the settings the searches or downloads use (API key, passkey,
     * RSS key…). Login fields are not asked: the user signs in on the site itself, in the app's page.
     */
    override val requiredFields: List<String> by lazy {
        // A public site works without anything typed: its text settings are filters (uploader, languages,
        // an optional key). Elsewhere, a field the site calls optional, or a search filter, is not asked either.
        if (type == "public") return@lazy emptyList()
        val used = (search.toString() + download.toString() + login.toString())
        settings.filter { s ->
            val label = str(s["label"]).orEmpty()
            if (OPTIONAL.containsMatchIn(label) || str(s["name"]).orEmpty().lowercase().let { n -> n.contains("uploader") || n.endsWith("_lang") }) return@filter false
            val n = str(s["name"]) ?: return@filter false
            str(s["type"]).orEmpty().lowercase() in setOf("text", "password") && n.lowercase() !in LOGIN_FIELDS &&
                str(s["default"]).isNullOrBlank() && Regex("\\.Config\\.${Regex.escape(n)}\\b").containsMatchIn(used)
        }.mapNotNull { str(it["name"]) }
    }

    /** A signed-in session on the site is needed (login form, cookie), not just keys. */
    override val needsSession: Boolean get() {
        val l = login ?: return type != "public" && requiredFields.isEmpty()
        val method = str(l["method"]).orEmpty().lowercase()
        val text = l.toString()
        return method in setOf("form", "cookie", "oneurl") || LOGIN_FIELDS.any { text.contains(".Config.$it") } ||
            requiredFields.isEmpty()
    }

    /** The settings shown to the user: everything but login fields and Prowlarr-only notes. */
    override val userSettings: List<Map<String, Any?>> get() = settings.filter { s ->
        val n = str(s["name"]).orEmpty().lowercase()
        val t = str(s["type"]).orEmpty().lowercase()
        n !in LOGIN_FIELDS && !t.startsWith("info_") && !(t == "info" && n in setOf("flaresolverr", "useragent", "cookie"))
    }

    companion object {
        /** Filled by signing in on the site, never typed in the app. */
        val LOGIN_FIELDS = setOf("username", "password", "cookie", "2facode", "2fa_code", "alt2fatoken", "useragent", "email", "pin")
        private val OPTIONAL = Regex("(?i)optional|facultati|filter by|search by")
        private val SLASH = Regex("""(?<!\\)((?:\\\\)*)\\/""")

        /**
         * YAML 1.2 plain scalars, as Prowlarr's reader (YamlDotNet) sees them. SnakeYAML speaks YAML 1.1,
         * where `0_0` is the number 0 (underscores are digit separators), `1_2` is 12 and `yes`/`on`
         * are booleans: Nyaa's category `0_0` became `0` and the site answered 400. Here only true
         * numbers, true/false and null are typed; everything else stays text (« 08 » too: SnakeYAML would
         * read a leading 0 as octal, and Prowlarr keeps such values as written).
         */
        private class Yaml12Resolver : org.yaml.snakeyaml.resolver.Resolver() {
            override fun addImplicitResolvers() {
                addImplicitResolver(org.yaml.snakeyaml.nodes.Tag.BOOL, Regex("^(?:true|True|TRUE|false|False|FALSE)$").toPattern(), "tTfF")
                addImplicitResolver(org.yaml.snakeyaml.nodes.Tag.INT, Regex("^(?:[-+]?(?:0|[1-9][0-9]*)|0x[0-9a-fA-F]+)$").toPattern(), "-+0123456789")
                addImplicitResolver(org.yaml.snakeyaml.nodes.Tag.FLOAT,
                    Regex("^(?:[-+]?(?:\\.[0-9]+|[0-9]+(?:\\.[0-9]*)?)(?:[eE][-+]?[0-9]+)?|[-+]?\\.(?:inf|Inf|INF)|\\.(?:nan|NaN|NAN))$").toPattern(), "-+0123456789.")
                addImplicitResolver(org.yaml.snakeyaml.nodes.Tag.NULL, Regex("^(?:~|null|Null|NULL|)$").toPattern(), "~nN\u0000")
                addImplicitResolver(org.yaml.snakeyaml.nodes.Tag.NULL, Regex("^$").toPattern(), null)
                addImplicitResolver(org.yaml.snakeyaml.nodes.Tag.MERGE, Regex("^(?:<<)$").toPattern(), "<")
            }
        }

        private fun loader() = Yaml(SafeConstructor(LoaderOptions().apply { codePointLimit = 4 * 1024 * 1024 }),
            org.yaml.snakeyaml.representer.Representer(org.yaml.snakeyaml.DumperOptions()), org.yaml.snakeyaml.DumperOptions(),
            LoaderOptions().apply { codePointLimit = 4 * 1024 * 1024 }, Yaml12Resolver())

        fun parse(yaml: String): CardigannDefinition {
            val loader = loader()
            @Suppress("UNCHECKED_CAST")
            // "\/" is a valid escape in YAML 1.2 (Prowlarr's YamlDotNet) but not in YAML 1.1.
            val text = runCatching { loader.load<Any?>(yaml) }.getOrElse {
                loader().load<Any?>(SLASH.replace(yaml, "$1/"))
            }
            val root = text as? Map<String, Any?> ?: error(Texts.get("search.cardigann.unreadableDef"))
            return CardigannDefinition(root)
        }

        fun str(v: Any?): String? = when (v) {
            null -> null
            is String -> v
            is Boolean -> if (v) "True" else ""
            is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
            else -> v.toString()
        }

        fun list(v: Any?): List<Any?> = when (v) {
            null -> emptyList()
            is List<*> -> v
            else -> listOf(v)
        }

        @Suppress("UNCHECKED_CAST")
        fun map(v: Any?): Map<String, Any?>? = (v as? Map<*, *>)?.entries?.associate { (k, x) -> k.toString() to x }
    }
}
