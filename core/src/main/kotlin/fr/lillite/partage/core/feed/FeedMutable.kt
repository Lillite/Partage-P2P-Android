package fr.lillite.partage.core.feed

import fr.lillite.partage.core.Due
import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.Serializable

/**
 * RS-24: a BEP 46 link read in the Flux only. Its publisher points it at a torrent and later at
 * newer ones; each version becomes an item of the Flux, nothing is downloaded (read-only, the
 * Flux rules never take it by themselves). Links followed in BitTorrent › Outils › Torrents
 * mutables show in the Flux too, without being kept here.
 */
@Serializable
data class FeedMutableLink(
    /** The link as the user gave it (magnet with xs=urn:btpk:). */
    val magnet: String,
    /** Public key and salt, hex (« key:salt »): the link's identity. */
    val key: String,
    val name: String = "",
    val addedAt: Long = 0,
    /** The torrent the item pointed to last (hex, lower case) and its sequence number. */
    val infoHash: String = "",
    val seq: Long = -1,
    /** When that version was first read. */
    val seenAt: Long = 0,
    val checkedAt: Long = 0,
    /** Why the last reading failed, empty when it went well. */
    val problem: String = "",
) {
    /** Never read yet, or [minutes] passed since the last reading. */
    fun due(now: Long, minutes: Int): Boolean = checkedAt <= 0 || Due.passed(checkedAt, minutes * 60_000L, now)

    /**
     * What one reading gave ([infoHash] null: the DHT gave nothing valid in time). Only a higher
     * sequence number pointing at another torrent is a new version (BEP 44): never back to an older one.
     */
    fun read(infoHash: String?, seq: Long, now: Long): FeedMutableLink = when {
        infoHash == null -> copy(checkedAt = now, problem = NOTHING)

        seq > this.seq && !infoHash.equals(this.infoHash, ignoreCase = true) ->
            copy(infoHash = infoHash.lowercase(), seq = seq, seenAt = now, checkedAt = now, problem = "")

        else -> copy(seq = maxOf(this.seq, seq), checkedAt = now, problem = "")
    }

    companion object {
        /** Shown when the DHT gave no valid item (the screen translates it). */
        const val NOTHING = "nothing"
    }
}

/** RS-24: the items and sources of the BEP 46 links in the Flux. */
object FeedMutable {
    private const val PREFIX = "bep46:"

    fun sourceId(key: String): String = PREFIX + key

    fun isSource(id: String): Boolean = id.startsWith(PREFIX)

    /** The name shown for a link: its own (dn), else the start of its key. */
    fun nameOf(name: String, key: String): String = name.ifBlank { Texts.get("mutable.connector", key.take(KEY_SHOWN)) }

    /**
     * The item of one version: the torrent [infoHash] (hex), read at [at], seen on the link
     * [linkMagnet]. Its version number is told in its description, in words (an item keeps what it
     * was given first: nothing here changes once it is stored, a version waiting in BitTorrent included).
     */
    fun item(key: String, name: String, linkMagnet: String, infoHash: String, seq: Long, at: Long): FeedItem {
        val hex = infoHash.lowercase()
        val title = nameOf(name, key)
        val dn = if (name.isBlank()) "" else "&dn=" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        return FeedItem(
            key = FeedItem.keyOf(title, -1, infoHash = hex),
            network = FeedNetwork.TORRENT,
            title = title,
            published = at,
            magnet = "magnet:?xt=urn:btih:$hex$dn",
            infoHash = hex,
            description = if (seq >= 0) Texts.get("mutable.version", seq.toString()) else "",
            seen = listOf(FeedSeen(sourceId(key), title, at, linkMagnet)),
        )
    }

    /**
     * [links] with what one reading gave: only the entry it was read for (same key, same time
     * added). A link removed meanwhile is never put back, one removed and added again keeps its new entry.
     */
    fun withRead(links: List<FeedMutableLink>, next: FeedMutableLink): List<FeedMutableLink> =
        links.map { if (it.key == next.key && it.addedAt == next.addedAt) next else it }

    private const val KEY_SHOWN = 8
}
