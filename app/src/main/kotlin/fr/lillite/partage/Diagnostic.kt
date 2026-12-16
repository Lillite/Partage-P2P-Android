package fr.lillite.partage

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * Sharing of diagnostic files and crash reports through the system share sheet. The file
 * itself, with everything needed to find a bug, is written by [fr.lillite.partage.diag.DiagnosticExport]
 * (preset « Tout » = the whole diagnostic of before).
 */
object Diagnostic {
    fun share(ctx: Context, file: File, title: String) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fichiers", file)
        val i = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(i, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Shares a short text (one crash report) as a file too: big texts break the share sheet. */
    fun shareText(ctx: Context, text: String, name: String, title: String) {
        val dir = File(ctx.cacheDir, "partage").apply { mkdirs() }
        val f = File(dir, name).apply { writeText(text) }
        share(ctx, f, title)
    }
}
