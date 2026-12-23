package fr.lillite.partage.search.seedbox.remote

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

// Lenient readers of the remote clients' JSON: a missing or mistyped value is null, never a crash.

internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.long(k: String): Long? = (this[k] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }

internal fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull

internal fun JsonObject.double(k: String): Double? = (this[k] as? JsonPrimitive)?.doubleOrNull

internal fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.array(k: String): JsonArray = this[k] as? JsonArray ?: JsonArray(emptyList())

internal fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject

/** The number at [k], or 0 when missing. */
internal fun JsonObject.long0(k: String): Long = long(k) ?: 0

internal fun JsonObject.int0(k: String): Int = int(k) ?: 0

internal fun JsonObject.double0(k: String): Double = double(k) ?: 0.0

/** An optional part of an answer: its failure gives null, but a cancelled call stays cancelled. */
internal inline fun <T> optional(block: () -> T?): T? = runCatching(block).onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
