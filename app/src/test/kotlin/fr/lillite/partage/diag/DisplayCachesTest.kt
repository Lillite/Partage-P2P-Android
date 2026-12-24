package fr.lillite.partage.diag

import android.content.ComponentCallbacks2
import fr.lillite.partage.ui.PosterSize
import org.junit.Assert.assertEquals
import org.junit.Test

/** PF-E2 / PF-E3: what is given back for each memory request, cache budgets, poster decoding size. */
class DisplayCachesTest {
    @Test
    fun eachMemoryRequestKeepsTheRightShare() {
        assertEquals(1f, DisplayCaches.shareKept(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertEquals(0.5f, DisplayCaches.shareKept(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertEquals(0f, DisplayCaches.shareKept(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertEquals(0.5f, DisplayCaches.shareKept(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertEquals(0f, DisplayCaches.shareKept(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertEquals(0f, DisplayCaches.shareKept(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }

    @Test
    fun registeredCachesAreTrimmedAndNamesReplaced() {
        val seen = mutableListOf<String>()
        DisplayCaches.register("essai-a", DisplayCaches.Trimmable { seen += "ancien $it" })
        DisplayCaches.register("essai-a", DisplayCaches.Trimmable { seen += "a $it" })
        DisplayCaches.register("essai-b", DisplayCaches.Trimmable { seen += "b $it" })
        DisplayCaches.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
        assertEquals(emptyList<String>(), seen)
        DisplayCaches.trim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(listOf("a 0.5", "b 0.5"), seen)
    }

    @Test
    fun budgetFollowsTheHeap() {
        val mib = DisplayCaches.MIB.toLong()
        assertEquals(16 * mib, DisplayCaches.budget(64 * mib).toLong())
        assertEquals(24 * mib, DisplayCaches.budget(192 * mib).toLong())
        assertEquals(64 * mib, DisplayCaches.budget(512 * mib).toLong())
        assertEquals(96 * mib, DisplayCaches.budget(4096 * mib).toLong())
    }

    @Test
    fun postersAreDecodedAtTheirShownSizeNeverSmaller() {
        // 92 × 136 dp at density 3.5 = 322 × 476 px.
        assertEquals(PosterSize.Plan(1, 500, 322), PosterSize.plan(500, 750, 322, 476))
        assertEquals(PosterSize.Plan(4, 500, 322), PosterSize.plan(2000, 3000, 322, 476))
        // Smaller than the place it is shown in: never enlarged, never sampled.
        assertEquals(PosterSize.Plan(1, 200, 0), PosterSize.plan(200, 300, 322, 476))
        // Wide picture, cropped: the height decides.
        val wide = PosterSize.plan(1920, 1080, 322, 476)
        assertEquals(2, wide.sample)
        assertEquals(847, wide.targetWidth)
        assertEquals(PosterSize.Plan(1, 0, 0), PosterSize.plan(0, 0, 322, 476))
    }
}
