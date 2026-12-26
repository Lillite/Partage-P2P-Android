package fr.lillite.partage.diag

import android.content.ComponentCallbacks2
import android.util.LruCache
import fr.lillite.partage.core.Journal
import java.util.concurrent.CopyOnWriteArrayList

/**
 * PF-E2, PF-E3: the display caches (posters, thumbnails) are bounded in bytes and give memory back
 * when Android asks for it (onTrimMemory). Only pictures that can be read again are dropped: the
 * engines, the transfers and their buffers are never touched.
 */
object DisplayCaches {
    const val MIB = 1024 * 1024
    private const val MIN_BUDGET = 16L * MIB
    private const val MAX_BUDGET = 96L * MIB

    /** A cache that can shrink to a share of its limit (0 = emptied); a cache already below it keeps everything. */
    fun interface Trimmable {
        fun trimTo(share: Float)
    }

    private val caches = CopyOnWriteArrayList<Pair<String, Trimmable>>()

    /** Registers [cache] under [name]; the same name registered again replaces the older one. */
    fun register(name: String, cache: Trimmable) {
        caches.removeAll { it.first == name }
        caches += name to cache
    }

    /** Bytes for a cache: an eighth of the heap Android gives the app, between 16 and 96 MiB. */
    fun budget(maxHeap: Long = Runtime.getRuntime().maxMemory()): Int =
        (maxHeap / 8).coerceIn(MIN_BUDGET, MAX_BUDGET).toInt()

    /**
     * The share of each cache kept for an onTrimMemory [level]: half when the screens are hidden or
     * memory runs low while in use, nothing when the app is in the background or memory is critical.
     */
    fun shareKept(level: Int): Float = when {
        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> 0f
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> 0f
        level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> HALF
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> HALF
        else -> 1f
    }

    /** Called by PartageApp.onTrimMemory, or by the app itself ([asker]) when it needs room; returns the share kept. */
    fun trim(level: Int, asker: String = "Android"): Float {
        val share = shareKept(level)
        if (share < 1f) {
            caches.forEach { it.second.trimTo(share) }
            Journal.d("Mémoire", "$asker demande de la mémoire (niveau $level) : caches d'affichage ramenés à ${(share * 100).toInt()} %")
        }
        return share
    }

    private const val HALF = 0.5f
}

/** An Android LruCache seen as a [DisplayCaches.Trimmable]: entries dropped, oldest first; its limit stays. */
fun <K : Any, V : Any> LruCache<K, V>.trimmable() = DisplayCaches.Trimmable { share ->
    if (share <= 0f) evictAll() else trimToSize((maxSize() * share).toInt())
}
