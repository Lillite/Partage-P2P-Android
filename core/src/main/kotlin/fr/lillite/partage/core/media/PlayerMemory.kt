package fr.lillite.partage.core.media

/**
 * LG-10: how much video the player may keep ahead in memory. Media3 keeps it in the app's heap, next
 * to the feeds, the lists and the transfers: a share fixed in advance filled a heap already full and
 * ended the app a few seconds into a film. Here the share follows what is really free.
 */
object PlayerMemory {
    private const val MIB = 1024L * 1024

    /** Always allowed, so a heap short of room plays with little ahead instead of not at all. */
    const val FLOOR = 12 * MIB
    private const val MAX_CAP = 150 * MIB
    private const val MIN_CAP = 32 * MIB
    private const val MIN_RESERVE = 24 * MIB

    /** The most the player ever keeps: a quarter of the heap, between 32 and 150 MiB. */
    fun cap(maxHeap: Long): Long = (maxHeap / 4).coerceIn(MIN_CAP, MAX_CAP)

    /** Left to the rest of the app: an eighth of the heap, at least 24 MiB. */
    fun reserve(maxHeap: Long): Long = maxOf(maxHeap / 8, MIN_RESERVE)

    /**
     * Bytes the player may hold now: what it has already ([held], its unused blocks included) plus
     * the [free] room of the heap, less the [reserve], between [FLOOR] and [cap].
     */
    fun budget(held: Long, free: Long, maxHeap: Long): Long =
        (held + free - reserve(maxHeap)).coerceIn(FLOOR, cap(maxHeap))

    /** The heap has no room for the whole buffer: the pictures that can be read again should go first. */
    fun tight(free: Long, maxHeap: Long): Boolean = free < cap(maxHeap) + reserve(maxHeap)

    /** Room left in the heap of this process, its unused part included. */
    fun free(rt: Runtime = Runtime.getRuntime()): Long = rt.maxMemory() - rt.totalMemory() + rt.freeMemory()
}
