package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.web.HttpError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File

/** clientdata/load and clientdata/store (Web API 2.13.1), at most 1 MiB, written atomically. */
class QbtClientData(private val file: File) {
    @Synchronized
    fun load(keys: List<String>?): JsonObject {
        val all = read()
        return JsonObject(if (keys == null) all else keys.associateWith { all[it] ?: JsonNull })
    }

    /** A null value removes its key, like qBittorrent. */
    @Synchronized
    fun store(values: JsonObject) {
        val next = (read() + values).filterValues { it != JsonNull }
        val text = JsonObject(next).toString()
        if (text.length > MAX_BYTES) throw HttpError(413, "Données trop grandes")
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    private fun read(): Map<String, JsonElement> =
        if (file.isFile) runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrDefault(JsonObject(emptyMap())) else emptyMap()

    private companion object {
        const val MAX_BYTES = 1 shl 20
    }
}
