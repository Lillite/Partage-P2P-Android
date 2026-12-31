package fr.lillite.partage.core.files

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/**
 * Erases this file or folder and everything it holds, WITHOUT EVER FOLLOWING A SYMBOLIC LINK:
 * a link met on the way is removed itself, never what it points to, so nothing outside this
 * folder can be touched. The root of the system, a folder just under it (`/tmp`, `/home`…) and
 * the home folder are never erased ([tooHighToErase]): a path built from an empty value
 * (`File("", "tmp")` is `/tmp`) gives false instead.
 *
 * Use it in place of [File.deleteRecursively], which follows links to folders: in a test, the
 * Wine folder of the eMule bench holds `dosdevices/z:` pointing to "/", and erasing it with
 * deleteRecursively wiped the whole machine. In the app, a downloaded torrent may hold links
 * too. The `verifier-suppressions.py` check refuses any other recursive delete.
 *
 * Like [File.deleteRecursively], it goes on after a file it cannot remove and tells, at the end,
 * whether nothing is left (true also when there was nothing).
 */
@OptIn(ExperimentalPathApi::class)
fun File.deleteTree(): Boolean {
    val path = runCatching { toPath() }.getOrElse { return false }
    if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return true
    if (tooHighToErase(path)) return false
    try {
        // kotlin.io.path never follows a link (SecureDirectoryStream where the system has one).
        path.deleteRecursively()
    } catch (_: IOException) {
        // What could not go stays; the answer below says so.
    }
    return !Files.exists(path, LinkOption.NOFOLLOW_LINKS)
}

/** The root, a folder right under it, or [home]: never erased whole. */
internal fun tooHighToErase(path: Path, home: String? = System.getProperty("user.home")): Boolean {
    val full = runCatching { path.toAbsolutePath().normalize() }.getOrElse { return true }
    if (full.nameCount < 2) return true
    val h = home?.takeIf { it.isNotBlank() } ?: return false
    return runCatching { full == Paths.get(h).toAbsolutePath().normalize() }.getOrDefault(true)
}
