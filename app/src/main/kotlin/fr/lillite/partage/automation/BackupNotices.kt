package fr.lillite.partage.automation

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import fr.lillite.partage.MainActivity
import fr.lillite.partage.R
import fr.lillite.partage.core.backup.BackupState
import fr.lillite.partage.core.backup.BackupStateFile
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** What the user must know of the backups (PN-3, PN-4): kept on disk, told once, shown by the Centre de santé. */
object BackupNotices {
    const val FILE = "sauvegarde-etat.json"

    /** Opens « Sauvegarde complète ». */
    const val EXTRA_BACKUP = "sauvegarde"
    private const val CHANNEL = "sauvegarde"
    private const val ID_FAILED = 7402
    private const val ID_MISSING = 7403
    private const val ID_PARTIAL = 7407

    @Volatile private var one: BackupStateFile? = null

    internal fun file(context: Context): BackupStateFile =
        one ?: synchronized(this) { one ?: BackupStateFile(File(context.applicationContext.filesDir, FILE)).also { one = it } }

    fun state(context: Context): StateFlow<BackupState> = file(context).state

    /** A scheduled backup failed; [asked]: by hand, the page shows it at once. */
    internal fun failed(context: Context, reason: String, asked: Boolean) {
        val tell = file(context).failed(reason, System.currentTimeMillis(), asked)
        if (tell) notify(context, ID_FAILED, appText(R.string.panne_sauvegarde_auto), appText(R.string.panne_sauvegarde_auto_texte, reason))
    }

    /** [missing]: what this backup could not take, told once as long as it stays the same. */
    internal fun succeeded(context: Context, missing: List<String> = emptyList()) {
        file(context).succeeded()
        val nm = context.getSystemService(NotificationManager::class.java)
        nm?.cancel(ID_FAILED)
        val told = context.getSharedPreferences("sauvegarde-manque", Context.MODE_PRIVATE)
        val now = Backups.lacks(missing)
        if (now == told.getString("manque", "")) return
        told.edit { putString("manque", now) }
        if (missing.isEmpty()) nm?.cancel(ID_PARTIAL) else notify(context, ID_PARTIAL, appText(R.string.prot_sauvegarde_incomplete), appText(R.string.prot_secours_sauvegarde_partielle, now))
    }

    /** PN-24: the user puts the proposal of scheduled backups off, or wants no more of it. */
    fun proposalAnswered(context: Context, never: Boolean) = file(context).run { if (never) proposeNever() else proposeLater(System.currentTimeMillis()) }

    /** The restore goes on at the next start: what is changed until then may be replaced. */
    internal fun restoreWaits(context: Context) {
        file(context).restoreWaits()
        notify(context, ID_MISSING, appText(R.string.panne_restauration_partielle), appText(R.string.panne_restauration_attend))
    }

    internal fun restored(context: Context, missing: List<String>) {
        file(context).restored(missing)
        if (missing.isEmpty()) context.getSystemService(NotificationManager::class.java)?.cancel(ID_MISSING)
        if (missing.isNotEmpty()) notify(context, ID_MISSING, appText(R.string.panne_restauration_partielle), missingText(missing))
    }

    /** The user has read what the restore could not put back. */
    fun missingSeen(context: Context) {
        file(context).restored(emptyList())
        context.getSystemService(NotificationManager::class.java)?.cancel(ID_MISSING)
    }

    fun missingText(missing: List<String>): String {
        val shown = missing.take(SHOWN).joinToString { it.substringAfter('/') } + if (missing.size > SHOWN) "…" else ""
        return appText(R.string.panne_restauration_partielle_texte, missing.size, shown)
    }

    private const val SHOWN = 6

    /** The channel of a notification, and the extra that says to MainActivity which page it opens. */
    internal class Kind(val channel: String, @androidx.annotation.StringRes val name: Int, val extra: String)

    private val BACKUP = Kind(CHANNEL, R.string.panne_sauvegarde_canal, EXTRA_BACKUP)

    internal fun notify(context: Context, id: Int, title: String, text: String, kind: Kind = BACKUP) = runCatching {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return@runCatching
        nm.createNotificationChannel(NotificationChannel(kind.channel, appText(kind.name), NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(kind.extra, true)
        val pi = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(
            id,
            NotificationCompat.Builder(context, kind.channel).setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi).setAutoCancel(true).build(),
        )
    }
}
