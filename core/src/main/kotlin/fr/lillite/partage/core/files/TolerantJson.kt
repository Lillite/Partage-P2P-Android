package fr.lillite.partage.core.files

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.security.PrivateStore
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.MissingFieldException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * Reads a document saved by the app when one of its values cannot be read any more (a choice
 * renamed between two versions, a value damaged on the disk): only that value is left out and takes
 * its default, everything else is kept. [lost] gets the path of each value left out. Null when
 * nothing can be read at all (not JSON any more).
 */
fun <T> Json.decodeKeepingTheRest(type: DeserializationStrategy<T>, raw: String, lost: (String) -> Unit = {}): T? {
    runCatching { return decodeFromString(type, raw) }
    val root = runCatching { parseToJsonElement(raw) }.getOrNull() ?: return null
    val left = ArrayList<String>()
    val kept = readable(root, "", left) { e -> runCatching { decodeFromJsonElement(type, e) }.exceptionOrNull() }
    val value = kept?.let { runCatching { decodeFromJsonElement(type, it) }.getOrNull() }
    if (value != null) left.forEach(lost)
    return value
}

/** The part of [e] that reads ([failure] gives none), or null when nothing of it does. */
private fun readable(e: JsonElement, path: String, left: MutableList<String>, failure: (JsonElement) -> Throwable?): JsonElement? {
    if (failure(e) == null) return e
    val before = left.size
    val part: JsonElement? = when (e) {
        is JsonObject -> {
            // Each value is tried alone, the others at their defaults: the lack of those that have none is no fault of it.
            val required = missing(failure(JsonObject(emptyMap())))
            JsonObject(
                e.mapNotNull { (k, v) ->
                    readable(v, if (path.isEmpty()) k else "$path.$k", left) { x ->
                        failure(JsonObject(mapOf(k to x))).takeUnless { it != null && missing(it).isNotEmpty() && missing(it) == required - k }
                    }?.let { k to it }
                }.toMap(),
            )
        }

        is JsonArray -> JsonArray(e.mapIndexedNotNull { i, v -> readable(v, "$path[$i]", left) { failure(JsonArray(listOf(it))) } })

        else -> null
    }
    if (part != null && failure(part) == null) return part
    // a required value of this object is the one that is lost: the whole object goes
    while (left.size > before) left.removeAt(left.size - 1)
    left += path.ifEmpty { "(tout)" }
    return null
}

@OptIn(ExperimentalSerializationApi::class)
private fun missing(e: Throwable?): Set<String> = (e as? MissingFieldException)?.missingFields?.toSet().orEmpty()

/** [decodeKeepingTheRest] for a store's own [file]: when anything is lost, a copy of the file is kept beside it first. */
fun <T> Json.decodeStored(type: DeserializationStrategy<T>, raw: String, file: File, lost: (String) -> Unit = {}): T? {
    val left = ArrayList<String>()
    val value = decodeKeepingTheRest(type, raw) { left += it }
    if (value == null || left.isNotEmpty()) {
        PrivateStore.keepCopy(file)
        Journal.w("Données", "${file.name} abîmé, copie gardée à côté : " + if (value == null) "rien de lisible" else "illisible : ${left.take(20).joinToString()}")
    }
    left.forEach(lost)
    return value
}
