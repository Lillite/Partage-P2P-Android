package fr.lillite.partage.files

import android.content.ContentResolver
import android.net.Uri
import java.io.OutputStream

/**
 * Opens a file the user chose to be written from its start, the old content gone. Since Android 10 the
 * default mode (« w ») keeps what follows when the new content is shorter: a backup saved over a bigger one
 * could not be read back. « wt » empties the file first; the few providers that refuse it get « w ».
 */
fun ContentResolver.openToReplace(uri: Uri): OutputStream? =
    runCatching { openOutputStream(uri, "wt") }.getOrNull() ?: openOutputStream(uri, "w")
