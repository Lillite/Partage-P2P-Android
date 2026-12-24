package fr.lillite.partage.core.media

/**
 * LG-7: what an outside player receives. Each known player gets the extras it documents, the
 * others the plain « Ouvrir avec » of the system. Plain data; the app turns it into an Intent.
 *
 * Sources: VLC for Android, wiki « Android Player Intents » (title, position, subtitles_location,
 * from_start, extra_duration; result extra_position); mpv-android, README « Intent » (title,
 * position, subs, subs.enable; result position); MX Player, « API » page (title, position,
 * subs, subs.enable, return_result; result position).
 */
object ExternalPlayers {
    enum class Kind { VLC, MPV, MX, MX_PRO, OTHER }

    data class Launch(
        val packageName: String?,
        val component: String?,
        val extras: Map<String, Any>,
        /** The extra of the result that gives the position the player was left at. */
        val resultPosition: String?,
    )

    const val VLC = "org.videolan.vlc"
    const val MPV = "is.xyz.mpv"
    const val MX = "com.mxtech.videoplayer.ad"
    const val MX_PRO = "com.mxtech.videoplayer.pro"

    fun kind(packageName: String?): Kind = when (packageName) {
        VLC -> Kind.VLC
        MPV -> Kind.MPV
        MX -> Kind.MX
        MX_PRO -> Kind.MX_PRO
        else -> Kind.OTHER
    }

    /**
     * The launch for [packageName] (null: the system's choice). [subtitles] is an address the
     * player can read (content:// given with a read grant, or the local stream).
     */
    fun launch(packageName: String?, title: String, positionMs: Long, durationMs: Long, subtitles: List<String>): Launch =
        when (kind(packageName)) {
            Kind.VLC -> Launch(
                VLC, "$VLC/org.videolan.vlc.gui.video.VideoPlayerActivity",
                buildMap {
                    put("title", title)
                    if (positionMs > 0) put("position", positionMs) else put("from_start", true)
                    if (durationMs > 0) put("extra_duration", durationMs)
                    subtitles.firstOrNull()?.let { put("subtitles_location", it) }
                },
                "extra_position",
            )

            Kind.MPV -> Launch(
                MPV, null,
                buildMap {
                    put("title", title)
                    if (positionMs > 0) put("position", positionMs.toInt())
                    if (subtitles.isNotEmpty()) put("subs", subtitles)
                },
                "position",
            )

            Kind.MX, Kind.MX_PRO -> Launch(
                packageName, null,
                buildMap {
                    put("title", title)
                    put("return_result", true)
                    if (positionMs > 0) put("position", positionMs.toInt())
                    if (subtitles.isNotEmpty()) {
                        put("subs", subtitles)
                        put("subs.enable", subtitles.take(1))
                    }
                },
                "position",
            )

            Kind.OTHER -> Launch(packageName, null, mapOf("title" to title), null)
        }

    /** The position a player gave back, in ms (VLC gives a Long, mpv and MX an Int), or null. */
    fun position(value: Any?): Long? = when (value) {
        is Long -> value
        is Int -> value.toLong()
        else -> null
    }?.takeIf { it >= 0 }
}
