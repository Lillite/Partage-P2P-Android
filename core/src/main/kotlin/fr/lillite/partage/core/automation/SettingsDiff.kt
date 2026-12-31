package fr.lillite.partage.core.automation

import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * « Ce que j'ai changé » (CF-67) and the settings history (CF-68), on the settings as a JSON
 * document: a setting is a leaf at a dotted path (« emule.maxConnections »); a list is one leaf.
 */
object SettingsDiff {
    data class Change(val path: String, val before: JsonElement?, val after: JsonElement?)

    /** Names that hold a secret: never shown nor kept in the history, only « modifié ». */
    private val SECRET = Regex("(?i)(password|passkey|secret|token|apikey|api_key|cookie|pass$|key$)")

    fun isSecret(path: String): Boolean = SECRET.containsMatchIn(path.substringAfterLast('.'))

    /**
     * A value that holds a secret somewhere inside (a list of sites with their API keys): it is
     * neither kept nor shown, like a secret leaf.
     */
    fun holdsSecret(v: JsonElement?): Boolean = when (v) {
        is JsonObject -> v.any { (k, x) -> (SECRET.containsMatchIn(k) && x is JsonPrimitive && x.content.isNotEmpty() && x !is JsonNull) || holdsSecret(x) }
        is kotlinx.serialization.json.JsonArray -> v.any { holdsSecret(it) }
        else -> false
    }

    /** The path or one of its two values holds a secret. */
    fun isSecretChange(path: String, before: JsonElement?, after: JsonElement?) = isSecret(path) || holdsSecret(before) || holdsSecret(after)

    /** Numbers that say who the user is. */
    private val PERSONAL_NUMBERS = setOf("telegramChat")

    /** A value of an app's own list (« PREFERRED »), told from a name by the default of the setting. */
    private val CHOICE = Regex("[A-Z][A-Z0-9_]+")

    /**
     * [v] as it may be written in the log or in a report: what is on or off, the numbers, the choices
     * among the app's own; any other text or list of the user's (names, addresses, folders) is only « modifié ».
     */
    fun publicValue(path: String, default: JsonElement?, v: JsonElement?): JsonPrimitive = when {
        v == null || v is JsonNull -> JsonNull
        path in PERSONAL_NUMBERS || isSecret(path) -> if (v == default) JsonPrimitive("d'origine") else JsonPrimitive("modifié")
        v is JsonPrimitive && !v.isString -> v
        v == default -> v as? JsonPrimitive ?: JsonPrimitive("d'origine")
        v is JsonPrimitive && v.content.isEmpty() -> v
        v is JsonPrimitive && default is JsonPrimitive && CHOICE.matches(v.content) && CHOICE.matches(default.content) -> v
        else -> JsonPrimitive("modifié")
    }

    /** The whole document as [publicValue] gives each setting. */
    fun publicDocument(defaults: JsonElement, current: JsonElement): JsonObject {
        val d = flatten(defaults)
        return flatten(current).entries.fold(JsonObject(emptyMap())) { doc, (p, v) -> set(doc, p, publicValue(p, d[p], v)) }
    }

    /** [e] with every secret inside replaced, at any depth. */
    fun withoutSecrets(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.mapValues { (k, v) -> if (SECRET.containsMatchIn(k) && v is JsonPrimitive && v.isString && v.content.isNotEmpty()) JsonPrimitive("***") else withoutSecrets(v) })
        is kotlinx.serialization.json.JsonArray -> kotlinx.serialization.json.JsonArray(e.map(::withoutSecrets))
        else -> e
    }

    fun flatten(e: JsonElement, prefix: String = "", out: MutableMap<String, JsonElement> = LinkedHashMap()): Map<String, JsonElement> {
        if (e is JsonObject && (e.isNotEmpty() || prefix.isEmpty())) e.forEach { (k, v) -> flatten(v, if (prefix.isEmpty()) k else "$prefix.$k", out) }
        else out[prefix] = e
        return out
    }

    /**
     * The leaves of [current] that differ from [defaults]. [ignored]: paths (or prefixes ending
     * with « . ») that are state rather than choices (dates, counters, migration marks).
     */
    fun diff(defaults: JsonElement, current: JsonElement, ignored: Set<String> = emptySet()): List<Change> {
        val d = flatten(defaults); val c = flatten(current)
        return (d.keys + c.keys).distinct()
            .filter { p -> ignored.none { i -> p == i || (i.endsWith(".") && p.startsWith(i)) } }
            .filter { d[it] != c[it] }
            .map { Change(it, d[it], c[it]) }
    }

    /** [doc] with the leaf at [path] set to [value] (null removes it: the default comes back on reading). */
    fun set(doc: JsonObject, path: String, value: JsonElement?): JsonObject {
        val head = path.substringBefore('.')
        if (!path.contains('.')) {
            val out = LinkedHashMap(doc)
            if (value == null) out.remove(head) else out[head] = value
            return JsonObject(out)
        }
        val child = doc[head] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(LinkedHashMap(doc).apply { put(head, set(child, path.substringAfter('.'), value)) })
    }

    /** [doc] with every leaf of [overlay] written over it (a profile applied, CF-66 / CF-86). */
    fun overlay(doc: JsonObject, overlay: JsonObject): JsonObject {
        var out = doc
        flatten(overlay).forEach { (p, v) -> out = set(out, p, v) }
        return out
    }

    /** A short text for a value, for the screens (secrets hidden). */
    fun show(path: String, v: JsonElement?): String = when {
        v == null || v is JsonNull -> "—"
        isSecret(path) -> "••••"
        holdsSecret(v) -> Texts.get("settings.secretMasked")
        v is JsonPrimitive && v.isString -> v.content.ifEmpty { "(vide)" }.take(120)
        v is JsonPrimitive -> when (v.content) { "true" -> "oui"; "false" -> "non"; else -> v.content }
        else -> v.toString().take(120)
    }
}

/** One change of a setting, kept in the history (CF-68). Secrets keep no value. */
data class SettingEvent(val at: Long, val path: String, val before: String?, val after: String?, val secret: Boolean = false) {
    fun line(): String = listOf(at.toString(), path, enc(before), enc(after), if (secret) "1" else "0").joinToString("\t")

    companion object {
        private fun enc(s: String?) = s?.replace("\\", "\\\\")?.replace("\t", "\\t")?.replace("\n", "\\n") ?: "\u0000"
        private fun dec(s: String): String? = if (s == "\u0000") null else buildString {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) { append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; else -> s[i + 1] }); i += 2 } else { append(c); i++ }
            }
        }

        fun parse(l: String): SettingEvent? {
            val p = l.split('\t')
            if (p.size < 5) return null
            return SettingEvent(p[0].toLongOrNull() ?: return null, p[1], dec(p[2]), dec(p[3]), p[4] == "1")
        }
    }
}

/** The history of setting changes (CF-68): newest first, at most [max] kept. */
class SettingsHistory(private val max: Int = 1_000) {
    private val events = ArrayDeque<SettingEvent>()

    /** Records what changed between two versions of the settings (JSON). Returns the new events. */
    @Synchronized fun record(before: JsonElement, after: JsonElement, at: Long, ignored: Set<String> = emptySet(), skip: (String) -> Boolean = { false }): List<SettingEvent> {
        val added = SettingsDiff.diff(before, after, ignored).filterNot { skip(it.path) }.map { c ->
            val secret = SettingsDiff.isSecretChange(c.path, c.before, c.after)
            SettingEvent(at, c.path, if (secret) null else c.before?.toString(), if (secret) null else c.after?.toString(), secret)
        }
        added.forEach { events.addFirst(it) }
        while (events.size > max) events.removeLast()
        return added
    }

    @Synchronized fun all(): List<SettingEvent> = events.toList()

    @Synchronized fun load(lines: List<String>) {
        events.clear(); lines.mapNotNull(SettingEvent::parse).sortedByDescending { it.at }.take(max).forEach { events.addLast(it) }
    }

    @Synchronized fun lines(): List<String> = events.map { it.line() }

    @Synchronized fun clear() = events.clear()
}
