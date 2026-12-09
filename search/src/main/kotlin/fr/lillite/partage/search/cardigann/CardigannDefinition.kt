package fr.lillite.partage.search.cardigann

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/**
 * A site definition in the Cardigann format (Prowlarr, Jackett): how to search the site and read its
 * result rows. Only what the search needs is read; the definition stays a tree of maps and lists.
 */
class CardigannDefinition(val raw: Map<String, Any?>) {
    val id: String = str(raw["id"]) ?: error("Définition sans id")
    val name: String = str(raw["name"]) ?: id
    val description: String = str(raw["description"]).orEmpty()
    val language: String = str(raw["language"]).orEmpty()
    /** public, semi-private or private. */
    val type: String = str(raw["type"]) ?: "public"
    val encoding: String = str(raw["encoding"]) ?: "UTF-8"
    val links: List<String> = list(raw["links"]).mapNotNull { str(it) }.map { if (it.endsWith("/")) it else "$it/" }
    val requestDelay: Double = str(raw["requestDelay"])?.toDoubleOrNull() ?: 0.0
    val settings: List<Map<String, Any?>> = list(raw["settings"]).mapNotNull { map(it) }
    val login: Map<String, Any?>? = map(raw["login"])
    val search: Map<String, Any?> = map(raw["search"]) ?: error("Définition sans bloc search")
    val download: Map<String, Any?>? = map(raw["download"])
    val caps: Map<String, Any?> = map(raw["caps"]) ?: emptyMap()

    /** Site categories → Newznab category names ("Movies/HD", "TV/Anime", "Audio"…). */
    val categoryMap: List<Pair<String, String>> = list(caps["categorymappings"]).mapNotNull { m ->
        val o = map(m) ?: return@mapNotNull null
        val id = str(o["id"]) ?: return@mapNotNull null
        id to (str(o["cat"]) ?: "Other")
    }

    /** Settings' defaults: the values a definition expects in .Config.* when nobody set them. */
    fun defaultConfig(): Map<String, Any?> = settings.associate { s ->
        val name = str(s["name"]) ?: ""
        val type = str(s["type"]).orEmpty().lowercase()
        name to when (type) {
            "checkbox" -> if (str(s["default"])?.equals("true", true) == true) "True" else null
            "multi-select" -> list(s["defaults"]).mapNotNull { str(it) }
            else -> str(s["default"])
        }
    }

    val needsAccount: Boolean get() = type != "public" || login != null

    companion object {
        fun parse(yaml: String): CardigannDefinition {
            val loader = Yaml(SafeConstructor(LoaderOptions().apply { codePointLimit = 4 * 1024 * 1024 }))
            @Suppress("UNCHECKED_CAST")
            val root = loader.load<Any?>(yaml) as? Map<String, Any?> ?: error("Définition illisible")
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
