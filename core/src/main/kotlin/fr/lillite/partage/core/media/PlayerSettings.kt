package fr.lillite.partage.core.media

import kotlinx.serialization.Serializable

/**
 * LG-10: settings of the built-in player (Réglages › Lecteur), shared by BitTorrent, eMule and
 * « Mes fichiers ». Defaults at their most complete: everything on, the built-in player first.
 */
@Serializable
data class PlayerSettings(
    /** LG-7: which player opens a media file: [DefaultPlayer.BUILT_IN], [DefaultPlayer.VLC] or [DefaultPlayer.ASK]. */
    val defaultPlayer: DefaultPlayer = DefaultPlayer.BUILT_IN,
    /** Decoding: hardware decoders first, software ones as a fallback ([Decoding.AUTO]), or one kind only. */
    val decoding: Decoding = Decoding.AUTO,
    /** Seconds of media buffered ahead (15 to 300); more is smoother on a slow torrent. */
    val bufferSeconds: Int = 120,
    /** LG-3: preferred audio languages, BCP 47 tags by order; empty = the app's language then English. */
    val audioLanguages: List<String> = emptyList(),
    /** LG-3: preferred subtitle languages; empty = the app's language then English. */
    val subtitleLanguages: List<String> = emptyList(),
    /** LG-3: subtitles shown by default when a track in a preferred language exists. */
    val subtitlesOn: Boolean = true,
    /** LG-4: subtitle files next to the film (same name, Subs folder) loaded by themselves. */
    val subtitlesNearby: Boolean = true,
    /** LG-4: size of the subtitles in percent of the system's caption size (50 to 300). */
    val subtitleScale: Int = 100,
    /** LG-4: colour of the subtitle text, ARGB. */
    val subtitleColor: Long = 0xFFFFFFFF,
    /** LG-4: a dark box behind the subtitle text. */
    val subtitleBackground: Boolean = false,
    /** LG-4: height of the subtitles above the bottom, in percent of the picture (0 to 40). */
    val subtitleBottom: Int = 8,
    /** LG-11: the system's caption settings (size, colours) are followed instead of the ones above. */
    val subtitleSystemStyle: Boolean = false,
    /** LG-5: the position is kept per file and offered at the next opening. */
    val resume: Boolean = true,
    /** LG-5: resume without asking (otherwise a « Reprendre à … » button is shown). */
    val resumeWithoutAsking: Boolean = true,
    /** LG-5: the next file of the same torrent or folder starts at the end. */
    val playNext: Boolean = true,
    /** LG-1: seconds of the back and forward buttons and of a double tap (5 to 60). */
    val seekSeconds: Int = 10,
    /** LG-6: swipe gestures (seek, volume, brightness), double tap and pinch to zoom. */
    val gestures: Boolean = true,
    /** LG-6: picture format at opening. */
    val aspect: Aspect = Aspect.FIT,
    /** LG-6: rotation of the screen while a video plays. */
    val rotation: Rotation = Rotation.FOLLOW_VIDEO,
    /** LG-1: picture in picture when leaving the app during a video. */
    val pictureInPicture: Boolean = true,
    /** LG-1: audio keeps playing screen off or app left, with its notification. */
    val backgroundAudio: Boolean = true,
    /** LG-1: speed of a new playback in percent (25 to 400). */
    val speedPercent: Int = 100,
    /** LG-1: the screen stays on while a video plays. */
    val keepScreenOn: Boolean = true,
    /** LG-30: the picture follows the finger during a swipe or on the progress bar. */
    val scrubPicture: Boolean = true,
    /** LG-34: the start of the next file is made ready before the current one ends (with [playNext]). */
    val prepareNext: Boolean = true,
    /** LG-35: voices raised above music and noise. */
    val voiceBoost: VoiceBoost = VoiceBoost.OFF,
    /** LG-36: silences longer than half a second are shortened. */
    val skipSilence: Boolean = false,
) {
    /** Every value brought back inside its range (a file written by hand or by an older version). */
    fun clamped(): PlayerSettings = copy(
        bufferSeconds = bufferSeconds.coerceIn(MIN_BUFFER, MAX_BUFFER),
        subtitleScale = subtitleScale.coerceIn(MIN_SCALE, MAX_SCALE),
        subtitleBottom = subtitleBottom.coerceIn(0, MAX_BOTTOM),
        seekSeconds = seekSeconds.coerceIn(MIN_SEEK, MAX_SEEK),
        speedPercent = speedPercent.coerceIn(MIN_SPEED, MAX_SPEED),
        audioLanguages = audioLanguages.mapNotNull { Languages.tag(it) }.distinct(),
        subtitleLanguages = subtitleLanguages.mapNotNull { Languages.tag(it) }.distinct(),
    )

    /** LG-3: the audio languages tried in order: the chosen ones, else [appLanguage] then English. */
    fun audioOrder(appLanguage: String): List<String> = audioLanguages.ifEmpty { Languages.fallback(appLanguage) }

    /** LG-3: the subtitle languages tried in order, like [audioOrder]. */
    fun subtitleOrder(appLanguage: String): List<String> = subtitleLanguages.ifEmpty { Languages.fallback(appLanguage) }

    companion object {
        const val MIN_BUFFER = 15
        const val MAX_BUFFER = 300
        const val MIN_SCALE = 50
        const val MAX_SCALE = 300
        const val MAX_BOTTOM = 40
        const val MIN_SEEK = 5
        const val MAX_SEEK = 60
        const val MIN_SPEED = 25
        const val MAX_SPEED = 400

        /** LG-1: the speeds offered, in percent (0,25× to 4×). */
        val SPEEDS = listOf(25, 50, 75, 100, 125, 150, 175, 200, 250, 300, 400)
    }
}

@Serializable
enum class DefaultPlayer { BUILT_IN, VLC, ASK }

@Serializable
enum class Decoding { AUTO, HARDWARE_ONLY, SOFTWARE_FIRST }

@Serializable
enum class Aspect { FIT, FILL, ZOOM, RATIO_16_9, RATIO_4_3, STRETCH }

@Serializable
enum class Rotation { FOLLOW_VIDEO, FOLLOW_PHONE, LANDSCAPE, PORTRAIT }

/** Language tags of the player settings. */
object Languages {
    private val TAG = Regex("^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*$")

    /** A clean BCP 47 tag (« fr », « pt-BR »), or null when [raw] is not one. */
    fun tag(raw: String): String? {
        val t = raw.trim()
        if (!TAG.matches(t)) return null
        val parts = t.split('-')
        return (listOf(parts[0].lowercase()) + parts.drop(1).map { if (it.length == 2) it.uppercase() else it }).joinToString("-")
    }

    /** The app's language then English, without a duplicate. */
    fun fallback(appLanguage: String): List<String> =
        listOfNotNull(tag(appLanguage)?.substringBefore('-'), "en").distinct()
}
