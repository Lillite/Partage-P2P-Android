package fr.lillite.partage.bittorrent.qbtapi

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One state of sync/maindata: torrents by hash, categories, tags, the server line. */
data class QbtState(
    val torrents: Map<String, JsonObject>,
    val categories: Map<String, JsonObject>,
    val tags: Set<String>,
    val server: JsonObject,
)

/**
 * sync/maindata as qBittorrent answers it (LE-17): the first call (rid 0, or a rid too old)
 * gets everything with full_update; the next ones get only what changed since their rid.
 */
class QbtSyncState(private val keep: Int = 8) {
    private val states = LinkedHashMap<Int, QbtState>()
    private var rid = 0

    @Synchronized
    fun answer(since: Int, now: QbtState): JsonObject {
        rid++
        val old = states[since]
        states[rid] = now
        while (states.size > keep) states.remove(states.keys.first())
        return if (old == null || since == 0) full(rid, now) else diff(rid, old, now)
    }

    private fun full(rid: Int, s: QbtState) = buildJsonObject {
        put("rid", rid)
        put("full_update", true)
        put("torrents", JsonObject(s.torrents))
        put("categories", JsonObject(s.categories))
        put("tags", JsonArray(s.tags.map { JsonPrimitive(it) }))
        put("trackers", JsonObject(emptyMap()))
        put("server_state", s.server)
    }

    private fun diff(rid: Int, a: QbtState, b: QbtState) = buildJsonObject {
        put("rid", rid)
        val torrents = changedObjects(a.torrents, b.torrents)
        if (torrents.isNotEmpty()) put("torrents", JsonObject(torrents))
        val gone = a.torrents.keys - b.torrents.keys
        if (gone.isNotEmpty()) put("torrents_removed", JsonArray(gone.map { JsonPrimitive(it) }))
        val cats = b.categories.filter { (k, v) -> a.categories[k] != v }
        if (cats.isNotEmpty()) put("categories", JsonObject(cats))
        val catsGone = a.categories.keys - b.categories.keys
        if (catsGone.isNotEmpty()) put("categories_removed", JsonArray(catsGone.map { JsonPrimitive(it) }))
        val tags = b.tags - a.tags
        if (tags.isNotEmpty()) put("tags", JsonArray(tags.map { JsonPrimitive(it) }))
        val tagsGone = a.tags - b.tags
        if (tagsGone.isNotEmpty()) put("tags_removed", JsonArray(tagsGone.map { JsonPrimitive(it) }))
        val server = changedFields(a.server, b.server)
        if (server.isNotEmpty()) put("server_state", JsonObject(server))
    }

    companion object {
        /** New objects whole, changed ones with only their changed fields. */
        fun changedObjects(a: Map<String, JsonObject>, b: Map<String, JsonObject>): Map<String, JsonObject> =
            b.mapNotNull { (k, v) ->
                val before = a[k] ?: return@mapNotNull k to v
                changedFields(before, v).takeIf { it.isNotEmpty() }?.let { k to JsonObject(it) }
            }.toMap()

        fun changedFields(a: JsonObject, b: JsonObject): Map<String, JsonElement> = b.filter { (k, v) -> a[k] != v }
    }
}
