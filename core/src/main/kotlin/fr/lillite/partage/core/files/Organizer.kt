package fr.lillite.partage.core.files

import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.ContentKind
import fr.lillite.partage.core.ReleaseInfo

/**
 * Automatic tidying of finished files (CF-50), from the classifier already used by the search:
 * films in « Films/Titre (Année) », series in « Séries/Nom/Saison 2 », music by artist and album.
 * These are the layouts Kodi, Plex and Jellyfin read without any setting.
 */
object Organizer {
    /** Music tags read from the file (Android's media reader), when there are some. */
    data class Tags(val artist: String? = null, val album: String? = null, val year: Int? = null)

    /** Top folders, by kind; the user can rename them. */
    data class Folders(
        val movies: String = "Films",
        val series: String = "Séries",
        val music: String = "Musique",
        val audiobooks: String = "Livres audio",
        val books: String = "Livres",
        val comics: String = "BD",
        val software: String = "Logiciels",
        val games: String = "Jeux",
        val adult: String = "Adulte",
    )

    /**
     * The folder (relative, with « / ») where [name] belongs, or null when its kind is unknown:
     * then it stays where it is. [files]: the release's files, for a torrent with several.
     */
    fun folderFor(name: String, files: List<Classifier.File>? = null, tags: Tags? = null, folders: Folders = Folders()): String? {
        val r = Classifier.classify(name, files)
        if (r.banned) return null
        return folderFor(r, name, tags, folders)
    }

    fun folderFor(r: ReleaseInfo, name: String, tags: Tags?, folders: Folders): String? {
        val title = r.baseTitle?.let(::titleCase)?.let(::safe)?.takeIf { it.isNotBlank() }
        return when (r.kind) {
            ContentKind.MOVIE -> folders.movies + "/" + (title?.let { t -> r.year?.let { "$t ($it)" } ?: t } ?: return folders.movies)
            ContentKind.TV_SHOW -> {
                val show = title ?: return folders.series
                val seasons = r.episodes.keys
                if (seasons.size == 1) "${folders.series}/$show/Saison ${seasons.first()}" else "${folders.series}/$show"
            }
            ContentKind.MUSIC -> {
                val (artist, album) = musicOf(name, tags)
                listOfNotNull(folders.music, artist?.let(::safe), album?.let(::safe)).filter { it.isNotBlank() }.joinToString("/")
            }
            ContentKind.AUDIOBOOK -> folders.audiobooks + (title?.let { "/$it" } ?: "")
            ContentKind.EBOOK -> folders.books
            ContentKind.COMIC -> folders.comics
            ContentKind.SOFTWARE -> folders.software
            ContentKind.GAME -> folders.games
            ContentKind.XXX -> folders.adult
            ContentKind.UNKNOWN -> null
        }
    }

    /** Artist and album: the tags first, else « Artiste - Album - 01 Titre ». */
    private fun musicOf(name: String, tags: Tags?): Pair<String?, String?> {
        val artist = tags?.artist?.trim()?.takeIf { it.isNotEmpty() }
        val album = tags?.album?.trim()?.takeIf { it.isNotEmpty() }?.let { a -> tags.year?.let { "$a ($it)" } ?: a }
        if (artist != null) return artist to album
        val parts = name.substringBeforeLast('.').replace('_', ' ').split(Regex("\\s+-\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        return when {
            parts.size >= 3 -> parts[0] to parts[1].takeUnless { it.matches(Regex("\\d{1,3}")) }
            parts.size == 2 -> parts[0] to album
            else -> null to album
        }
    }

    /** « the big lebowski » → « The Big Lebowski »; a title already in mixed case stays. */
    private fun titleCase(s: String): String =
        if (s != s.lowercase() && s != s.uppercase()) s
        else s.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase() } }

    /** A folder name valid everywhere (Android, Windows over USB, SMB). */
    fun safe(s: String): String = s.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), " ").replace(Regex("\\s+"), " ").trim().trimEnd('.').take(120)
}
