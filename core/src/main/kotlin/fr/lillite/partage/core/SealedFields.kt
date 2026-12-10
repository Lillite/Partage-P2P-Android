package fr.lillite.partage.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * DG-13: the secrets kept inside the settings document (Torznab API keys, proxy passwords, web
 * interface passwords) are sealed like every other key of the app (Android Keystore on the phone),
 * field by field, in the stored JSON only: the settings in memory keep their plain values, so
 * nothing else changes. A plain value found on reading (settings saved before) is accepted as is
 * and sealed at the next write: the move is transparent and loses nothing.
 *
 * Every secret has a path in the document. An item of a list is named by what identifies it (its
 * address, else its name), never by its position, so that a value kept for one indexer can never
 * land on another one after a deletion or a reordering.
 */
object SealedFields {
    /** Names of the JSON fields that hold a secret, wherever they are in the document. */
    val KEYS = setOf("apiKey", "proxyPassword", "webUiPassword", "webUiGuestPassword")
    const val PREFIX = "scelle:v1:"

    /** Fields that identify an item of a list, in order of preference. */
    private val IDENTITY = listOf("url", "name", "id")

    /**
     * [json] with every non-empty secret sealed. A value that cannot be sealed stays as it was and
     * is reported to [failed] with its field name (never its value). [known] gives back the sealed
     * form already on disk for a plain value, so an unchanged secret is not sealed again; [done]
     * receives each plain value with the sealed form written for it.
     */
    fun seal(
        json: String,
        seal: (ByteArray) -> ByteArray,
        failed: (String) -> Unit = {},
        known: (String) -> String? = { null },
        done: (plain: String, sealed: String) -> Unit = { _, _ -> },
    ): String = map(json) { key, _, v ->
        when {
            v.isEmpty() || v.startsWith(PREFIX) -> v
            else -> (known(v) ?: runCatching { PREFIX + java.util.Base64.getEncoder().encodeToString(seal(v.toByteArray(Charsets.UTF_8))) }
                .getOrElse { failed(key); null })
                ?.also { done(v, it) } ?: v
        }
    }

    /**
     * [json] with every sealed secret opened. One that no longer opens (key gone with a reset of
     * the phone's keystore) becomes empty, reported to [lost] with its field name and its path,
     * never kept as a password that would be sent as is. [opened] receives each plain value with
     * its sealed form (for [seal]'s `known`).
     */
    fun open(
        json: String,
        open: (ByteArray) -> ByteArray,
        opened: (plain: String, sealed: String) -> Unit = { _, _ -> },
        lost: (field: String, path: String) -> Unit = { _, _ -> },
    ): String = map(json) { key, path, v ->
        if (!v.startsWith(PREFIX)) v
        else runCatching { String(open(java.util.Base64.getDecoder().decode(v.removePrefix(PREFIX))), Charsets.UTF_8) }
            .onSuccess { opened(it, v) }
            .getOrElse { lost(key, path); "" }
    }

    /** True when [json] still holds a secret in clear (written before DG-13): to seal now. */
    fun hasPlain(json: String): Boolean {
        var found = false
        map(json) { _, _, v -> if (v.isNotEmpty() && !v.startsWith(PREFIX)) found = true; v }
        return found
    }

    /**
     * [next] where each secret that could not be opened ([lostPaths], as given by [open]'s `lost`)
     * and is still empty takes back its sealed value from [previous], at the same path only: a
     * Keystore hiccup never erases a secret, and a secret never moves to another item.
     */
    fun keepSealed(next: String, previous: String, lostPaths: Set<String>): String {
        if (lostPaths.isEmpty()) return next
        val before = HashMap<String, String>()
        map(previous) { _, path, v -> if (v.startsWith(PREFIX)) before[path] = v; v }
        return map(next) { _, path, v -> if (v.isEmpty() && path in lostPaths) before[path] ?: v else v }
    }

    private fun map(json: String, onField: (key: String, path: String, value: String) -> String): String {
        val root = runCatching { Json.parseToJsonElement(json) }.getOrNull() ?: return json
        fun walk(e: JsonElement, path: String): JsonElement = when (e) {
            is JsonObject -> JsonObject(e.mapValues { (k, v) ->
                val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                if (k in KEYS && s != null) JsonPrimitive(onField(k, "$path/$k", s)) else walk(v, "$path/$k")
            })
            is JsonArray -> {
                val seen = HashMap<String, Int>()
                JsonArray(e.mapIndexed { i, v ->
                    val id = identity(v)?.let { val n = seen.merge(it, 1, Int::plus)!!; if (n == 1) it else "$it#$n" } ?: "#$i"
                    walk(v, "$path[$id]")
                })
            }
            else -> e
        }
        return walk(root, "").toString()
    }

    private fun identity(e: JsonElement): String? {
        val o = e as? JsonObject ?: return null
        for (f in IDENTITY) {
            val s = (o[f] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            if (!s.isNullOrEmpty()) return "$f=$s"
        }
        return null
    }
}
