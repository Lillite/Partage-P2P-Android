package fr.lillite.partage.search.qbt

import fr.lillite.partage.core.Category
import fr.lillite.partage.python.contrat.PluginHeader
import fr.lillite.partage.python.contrat.PythonContract
import kotlinx.serialization.Serializable
import java.security.MessageDigest

/** Where a plugin came from (LD-39), shown with it and used to look for its updates. */
@Serializable
enum class QbtOrigin { OFFICIAL, UNOFFICIAL, FILE, LINK }

/**
 * One qBittorrent search plugin the user installed (LD-39, BU-158): its code, what it said of
 * itself when the Python extension loaded it, and the user's choices. Kept in the app, never in the
 * extension (which gets the code with each request).
 */
@Serializable
data class QbtPlugin(
    /** File name, « site.py »; also the plugin's identity. */
    val file: String,
    /** The site's name, as the plugin gives it (its « name » attribute). */
    val name: String,
    /** The site's address (its « url » attribute). */
    val site: String,
    val version: String? = null,
    val authors: String? = null,
    /** qBittorrent categories it says it supports ([PythonContract.CATEGORIES]). */
    val categories: List<String> = listOf("all"),
    /** Has its own download_torrent (links that need the site's cookies). */
    val downloads: Boolean = false,
    val sha256: String,
    val size: Int,
    val origin: QbtOrigin,
    /** Where it was downloaded from (updates), null for a file picked on the phone. */
    val sourceUrl: String? = null,
    val enabled: Boolean = true,
    /** May reach this phone and the local network (a Jackett on a PC…); off by default. */
    val localNetwork: Boolean = false,
    /** When it was installed or last updated (epoch ms). */
    val installed: Long = 0,
    /** Last error of a search, shown on its line until a search works again. */
    val lastError: String? = null,
) {
    /** The class to load: the file name without « .py ». */
    val module: String get() = file.removeSuffix(".py")
}

/** qBittorrent's categories against ours (LD-39). */
object QbtCategories {
    /**
     * The category asked of a plugin for one of ours: qBittorrent's closest one when the plugin
     * supports it, otherwise « all » (the app then filters on its own). As in nova2, the extension
     * does not ask a plugin that lists neither, and asks one without categories with the words alone.
     */
    fun of(category: Category, supported: List<String>): String {
        val wanted = when (category) {
            Category.ALL, Category.VIDEO, Category.ARCHIVE -> "all"
            Category.AUDIO -> "music"
            Category.DOCUMENT -> "books"
            Category.PROGRAM -> "software"
            Category.IMAGE -> "pictures"
        }
        return if (wanted in supported) wanted else "all"
    }
}

/**
 * Checks made on a plugin's code before the extension is ever asked to load it (LD-39): a valid
 * file name, a size the extension accepts, text in UTF-8, and a class with the file's name.
 */
object QbtCode {
    sealed interface Verdict {
        data class Ok(val code: String, val header: PluginHeader, val sha256: String) : Verdict
        data class Refused(val reason: Reason) : Verdict
    }

    enum class Reason { NAME, EMPTY, TOO_BIG, NOT_TEXT, NO_CLASS }

    fun check(file: String, bytes: ByteArray): Verdict {
        val code = if (bytes.size in 1..PythonContract.MAX_CODE) decode(bytes) else null
        val reason = when {
            !PythonContract.validFile(file) -> Reason.NAME
            bytes.isEmpty() -> Reason.EMPTY
            bytes.size > PythonContract.MAX_CODE -> Reason.TOO_BIG
            code == null || code.any { it == '\u0000' } -> Reason.NOT_TEXT
            !Regex("""(?m)^class\s+""" + Regex.escape(file.removeSuffix(".py")) + """\s*[(:]""").containsMatchIn(code) -> Reason.NO_CLASS
            else -> null
        }
        return if (reason != null || code == null) Verdict.Refused(reason ?: Reason.NOT_TEXT) else Verdict.Ok(code, PluginHeader.of(code), sha256(bytes))
    }

    /** UTF-8 only (a byte order mark is dropped); null for anything else. */
    private fun decode(bytes: ByteArray): String? = runCatching {
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()?.removePrefix("\uFEFF")

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
