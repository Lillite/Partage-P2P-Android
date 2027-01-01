package fr.lillite.partage.core.automation

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The settings as the log and the reports may say them (JD-49): the choices of the app, never what the user typed. */
object PublicSettings {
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
        v is JsonPrimitive && isPublic(path, default, v) -> v
        v == default -> JsonPrimitive("d'origine")
        else -> JsonPrimitive("modifié")
    }

    private fun isPublic(path: String, default: JsonElement?, v: JsonPrimitive): Boolean = when {
        path in PERSONAL_NUMBERS || SettingsDiff.isSecret(path) -> false
        !v.isString || v == default || v.content.isEmpty() -> true
        else -> CHOICE.matches(v.content) && default is JsonPrimitive && CHOICE.matches(default.content)
    }

    /** The whole document as [publicValue] gives each setting. */
    fun publicDocument(defaults: JsonElement, current: JsonElement): JsonObject {
        val d = SettingsDiff.flatten(defaults)
        return SettingsDiff.flatten(current).entries.fold(JsonObject(emptyMap())) { doc, (p, v) -> SettingsDiff.set(doc, p, publicValue(p, d[p], v)) }
    }

    private fun isText(v: JsonElement) = v is JsonPrimitive && v.isString && v.content.isNotEmpty()

    /** [e] with every secret inside replaced, at any depth. */
    fun withoutSecrets(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.mapValues { (k, v) -> if (SettingsDiff.isSecret(k) && isText(v)) JsonPrimitive("***") else withoutSecrets(v) })
        is JsonArray -> JsonArray(e.map(::withoutSecrets))
        else -> e
    }
}
