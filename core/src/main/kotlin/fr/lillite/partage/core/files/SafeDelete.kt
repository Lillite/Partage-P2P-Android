package fr.lillite.partage.core.files

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/**
 * Erases this file or folder and everything it holds, WITHOUT EVER FOLLOWING A SYMBOLIC LINK:
 * a link met on the way is removed itself, never what it points to, so nothing outside this
 * folder can be touched.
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
    val path = toPath()
    if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return true
    // kotlin.io.path never follows a link (SecureDirectoryStream where the system has one).
    runCatching { path.deleteRecursively() }
    return !Files.exists(path, LinkOption.NOFOLLOW_LINKS)
}
