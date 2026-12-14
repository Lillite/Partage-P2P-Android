package fr.lillite.partage

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * One text file with everything needed to find a bug: app and phone, the state of every
 * network, the settings (secrets masked), the transfers, the crash reports, the whole log
 * and Android's own log for this process (written by [fr.lillite.partage.diag.DiagnosticExport]).
 * Shared through the system share sheet.
 */
object Diagnostic {
    /**
     * The whole diagnostic (every part, not cleaned, secrets and private trackers masked): the
     * preset « Tout » of the single file of « Journal, plantages et rapports » (cahier JD).
     */
    fun build(app: PartageApp): File = fr.lillite.partage.diag.DiagnosticExport(app)
        .prepare(fr.lillite.partage.diag.DiagnosticExport.Choice(fr.lillite.partage.core.DiagnosticFile.Preset.ALL.parts, clean = false, gzip = false))
        .plain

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
