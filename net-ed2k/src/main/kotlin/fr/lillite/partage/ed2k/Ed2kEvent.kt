package fr.lillite.partage.ed2k

/** Something the user may want a notification for (ED-72). */
sealed interface Ed2kEvent {
    data object HighIdLost : Ed2kEvent
    data class ServerLost(val name: String) : Ed2kEvent
    data class DiskLow(val freeBytes: Long) : Ed2kEvent

    /** A download just added that the free space cannot hold: it starts, then waits for room. */
    data class NoRoom(val name: String, val size: Long, val freeBytes: Long) : Ed2kEvent

    /** BU-78: a download longer than the storage it goes to can hold ([limit]): a card or a key in FAT32. */
    data class TooLarge(val name: String, val size: Long, val limit: Long) : Ed2kEvent

    /** [warnings]: what the download checker found ([FileCheck]), empty when all looks fine. */
    data class Finished(val name: String, val warnings: List<String> = emptyList()) : Ed2kEvent
}
