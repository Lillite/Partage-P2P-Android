package fr.lillite.partage.ui

import android.content.res.Resources
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.annotation.VisibleForTesting
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import fr.lillite.partage.diag.DisplayCaches
import fr.lillite.partage.diag.trimmable
import kotlin.math.ceil

/**
 * The posters of the works, fetched once and kept while memory allows. PF-E3: bounded in bytes
 * (DisplayCaches.budget), and decoded at the size they are shown, never smaller: a large poster
 * no longer takes several megabytes for a picture of 92 × 136 dp. PF-F1: read again from the disk
 * cache of public pictures when the site allows it (PublicImages).
 */
internal object PosterCache {
    @VisibleForTesting
    internal val cache = object : LruCache<String, ImageBitmap>(DisplayCaches.budget()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * BYTES_PER_PIXEL
    }

    init {
        DisplayCaches.register("affiches", cache.trimmable())
    }

    fun get(url: String?) = url?.let { cache.get(it) }

    fun load(url: String): ImageBitmap? = runCatching {
        if (!url.startsWith("https://")) return null
        val req = okhttp3.Request.Builder().url(url).header("User-Agent", "PartageP2P").build()
        fr.lillite.partage.search.I2pSites.newCall(fr.lillite.partage.search.PublicImages.client, req).execute().use { r ->
            if (!r.isSuccessful) return null
            val bytes = r.body.bytes().takeIf { it.size < MAX_DOWNLOAD } ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val d = Resources.getSystem().displayMetrics.density
            val plan = PosterSize.plan(bounds.outWidth, bounds.outHeight, ceil(PosterSize.MAX_W_DP * d).toInt(), ceil(PosterSize.MAX_H_DP * d).toInt())
            val opts = BitmapFactory.Options().apply {
                inSampleSize = plan.sample
                if (plan.targetWidth > 0) {
                    inScaled = true
                    inDensity = plan.sampledWidth
                    inTargetDensity = plan.targetWidth
                }
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()?.also { cache.put(url, it) }
        }
    }.getOrNull()

    private const val BYTES_PER_PIXEL = 4
    private const val MAX_DOWNLOAD = 4 * 1024 * 1024
}

/** How a poster is decoded: sampled by a power of two, then scaled to cover the largest place it is shown in. */
internal object PosterSize {
    /** The largest poster on screen (SearchExtras, WorksScreen). */
    const val MAX_W_DP = 92
    const val MAX_H_DP = 136

    /** [targetWidth] 0 = kept as sampled (the picture is already no larger than needed). */
    data class Plan(val sample: Int, val sampledWidth: Int, val targetWidth: Int)

    fun plan(width: Int, height: Int, shownWidth: Int, shownHeight: Int): Plan {
        if (minOf(width, height, shownWidth, shownHeight) <= 0) return Plan(1, width, 0)
        // ContentScale.Crop fills the box: the picture must cover both sides, never be enlarged.
        val scale = maxOf(shownWidth.toDouble() / width, shownHeight.toDouble() / height)
        if (scale >= 1.0) return Plan(1, width, 0)
        var sample = 1
        while (sample * 2 * scale <= 1.0) sample *= 2
        val sampled = width / sample
        // the decoder rounds the height from the sampled one: the width is chosen so that both sides cover
        val target = maxOf(ceil(width * scale).toInt(), ceil(shownHeight.toDouble() * sampled / (height / sample)).toInt())
        return if (sampled > target) Plan(sample, sampled, target) else Plan(sample, sampled, 0)
    }
}
