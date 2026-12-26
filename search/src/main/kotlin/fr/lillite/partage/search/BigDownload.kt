package fr.lillite.partage.search

import fr.lillite.partage.core.i18n.Texts
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** The answer of a data dump, written to a temporary file which then takes the place of the old copy. */
internal object BigDownload {
    private const val BUFFER = 64 * 1024

    /** Returns the bytes written; [target] is touched only once everything arrived. */
    fun save(answer: Response, part: File, target: File, maxBytes: Long): Long {
        if (!answer.isSuccessful) throw IOException("HTTP ${answer.code}")
        target.parentFile?.mkdirs()
        val written = copy(answer, part, maxBytes)
        replace(part, target)
        return written
    }

    private fun copy(answer: Response, part: File, maxBytes: Long): Long {
        var written = 0L
        answer.body.byteStream().use { input ->
            part.outputStream().buffered().use { out ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    written += read
                    if (written > maxBytes) throw IOException(Texts.get("search.http.fichierTropVolumineux"))
                    out.write(buffer, 0, read)
                }
            }
        }
        return written
    }

    private fun replace(part: File, target: File) {
        // over the old copy in one step: a failure leaves it as it was
        runCatching { Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            .onFailure { throw IOException(Texts.get("search.http.impossibleEnregistrer", target.name), it) }
    }
}
