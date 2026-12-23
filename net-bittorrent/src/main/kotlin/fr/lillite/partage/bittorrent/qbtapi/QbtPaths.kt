package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.BtRename
import fr.lillite.partage.bittorrent.web.HttpError
import java.io.File

/**
 * Every folder or file name an API caller gives (LE-19, LE-20, LE-21, LE-23): a folder must be an
 * absolute path outside the app's own data, a name inside a torrent never leaves the torrent.
 */
object QbtPaths {
    /**
     * [path] as an absolute folder, a relative one taken from [base] like qBittorrent does with its
     * default save path; 400 when unusable, 403 when inside [privateDirs] but not inside [openDirs]
     * (the app's own download folder, when the phone gives no other).
     */
    fun folder(path: String, privateDirs: List<File>, base: File? = null, openDirs: List<File> = emptyList()): String {
        val p = path.trim()
        if (p.isEmpty() || p.any { it < ' ' }) refuse(400, "Dossier invalide")
        val f = File(p).takeIf { it.isAbsolute } ?: base?.let { File(it, p) } ?: refuse(400, "Dossier invalide : il faut un chemin complet")
        val canon = runCatching { f.canonicalPath }.getOrElse { refuse(400, "Dossier invalide") }
        if (privateDirs.any { within(canon, it) } && openDirs.none { within(canon, it) }) refuse(403, "Dossier réservé à l'appli")
        return f.path
    }

    /** A path inside a torrent (« Dossier/fichier.mkv »): no « .. », no absolute path, no forbidden character. */
    fun inTorrent(path: String): String = BtRename.safePath(path.trim().trim('/')) ?: refuse(400, "Nom invalide : $path")

    /** The file [rel] of a torrent saved in [root], or null when it would land outside [root]. */
    fun fileOf(root: String, rel: String): File? {
        val base = runCatching { File(root).canonicalFile }.getOrNull() ?: return null
        val f = runCatching { File(base, rel).canonicalFile }.getOrNull() ?: return null
        return f.takeIf { within(f.path, base) && f.path != base.path }
    }

    /** transfer/banPeers: « 1.2.3.4:6881 », « [2001:db8::1]:6881 », or a bare address of either kind, to its address. */
    fun peerAddress(p: String): String = when {
        p.startsWith("[") -> p.substringAfter('[').substringBefore(']')
        p.count { it == ':' } > 1 -> p
        else -> p.substringBefore(':')
    }

    private fun refuse(code: Int, why: String): Nothing = throw HttpError(code, why)

    private fun within(canon: String, dir: File): Boolean {
        val d = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath).trimEnd(File.separatorChar)
        return canon == d || canon.startsWith(d + File.separator)
    }
}

/** A folder given to the API, checked against the app's private folders ([QbtHooks.privateDirs]). */
internal fun QbtContext.folder(path: String): String = QbtPaths.folder(path, hooks.privateDirs, engine.downloadDir, hooks.openDirs)
