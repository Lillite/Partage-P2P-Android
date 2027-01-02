package fr.lillite.partage.ed2k

import kotlin.math.abs

/** A shared file whose content is no longer the one we announced: kept out of the shares (ED-98). */
data class DamagedFile(val path: String, val name: String, val size: Long, val md4Hex: String, val badParts: Int, val parts: Int, val found: Long)

/**
 * ED-98: shared files are read again from time to time, as the torrents of LD-23. A worn memory card
 * or an interrupted copy changes a file without changing its size nor its date: we would go on
 * sending parts that every client refuses, and eMule bans who sends too many of them.
 */
internal object ShareRecheck {
    const val DAY = 86_400L

    /**
     * Noted for a file never checked, below 0 to tell it from a real check: spread over the [days] to come,
     * so that the files already shared are not all read on the first night.
     */
    fun firstDate(k: KnownFile, days: Int, now: Long): Long = -now + Math.floorMod(k.md4.contentHashCode(), days) * DAY

    fun due(k: KnownFile, days: Int, now: Long): Boolean = k.checked != 0L && now - abs(k.checked) >= days * DAY

    /** How many parts of [found] are not those of [known]. */
    fun badParts(known: KnownFile, found: FileHashes): Int = when {
        known.md4.contentEquals(found.md4) -> 0
        known.parts.size != found.parts.size || known.parts.isEmpty() -> 1
        else -> known.parts.indices.count { !known.parts[it].contentEquals(found.parts[it]) }.coerceAtLeast(1)
    }
}
