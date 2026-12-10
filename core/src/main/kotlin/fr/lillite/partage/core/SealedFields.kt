package fr.lillite.partage.core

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
 */
object SealedFields {
    /** Names of the JSON fields that hold a secret, wherever they are in the document. */
    val KEYS = setOf("apiKey", "proxyPassword", "webUiPassword", "webUiGuestPassword")
    const val PREFIX = "scelle:v1:"

    /** [json] with every non-empty secret sealed; a value that cannot be sealed stays as it was. */
    fun seal(json: String, seal: (ByteArray) -> ByteArray): String = map(json) { v ->
        if (v.isEmpty() || v.startsWith(PREFIX)) v
        else runCatching { PREFIX + java.util.Base64.getEncoder().encodeToString(seal(v.toByteArray())) }.getOrDefault(v)
    }

    /**
     * [json] with every sealed secret opened. One that no longer opens (key gone with a reset of
     * the phone's keystore) becomes empty, reported to [lost] with its field name, never kept as
     * a password that would be sent as is.
     */
    fun open(json: String, open: (ByteArray) -> ByteArray, lost: (String) -> Unit = {}): String = map(json, onField = { key, v ->
        if (!v.startsWith(PREFIX)) v
        else runCatching { String(open(java.util.Base64.getDecoder().decode(v.removePrefix(PREFIX)))) }.getOrElse { lost(key); "" }
    })

    /** True when [json] still holds a secret in clear (written before DG-13): to seal now. */
    fun hasPlain(json: String): Boolean {
        var found = false
        map(json) { v -> if (v.isNotEmpty() && !v.startsWith(PREFIX)) found = true; v }
        return found
    }

    /**
     * [next] where every secret left empty takes back its sealed value from [previous] (same
     * place in the document): a secret that could not be opened is never overwritten by « ».
     */
    fun keepSealed(next: String, previous: String): String {
        val n = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(next) }.getOrNull() ?: return next
        val p = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(previous) }.getOrNull() ?: return next
        fun walk(a: JsonElement, b: JsonElement?): JsonElement = when {
            a is JsonObject && b is JsonObject -> JsonObject(a.mapValues { (k, v) ->
                val old = (b[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                val now = (v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                if (k in KEYS && now == "" && old != null && old.startsWith(PREFIX)) JsonPrimitive(old) else walk(v, b[k])
            })
            a is JsonArray && b is JsonArray -> JsonArray(a.mapIndexed { i, v -> walk(v, b.getOrNull(i)) })
            else -> a
        }
        return walk(n, p).toString()
    }

    private fun map(json: String, change: (String) -> String): String = map(json, onField = { _, v -> change(v) })

    private fun map(json: String, onField: (String, String) -> String): String {
        val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) }.getOrNull() ?: return json
        fun walk(e: JsonElement): JsonElement = when (e) {
            is JsonObject -> JsonObject(e.mapValues { (k, v) ->
                val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                if (k in KEYS && s != null) JsonPrimitive(onField(k, s)) else walk(v)
            })
            is JsonArray -> JsonArray(e.map(::walk))
            else -> e
        }
        return walk(root).toString()
    }
}
