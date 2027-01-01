package fr.lillite.partage

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import fr.lillite.partage.automation.Backups
import fr.lillite.partage.core.DiagnosticFile
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.StartMode
import fr.lillite.partage.core.security.LockMode
import fr.lillite.partage.diag.DiagnosticExport
import fr.lillite.partage.diag.crashText
import fr.lillite.partage.i18n.AppLanguage
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.security.LocalLockMode
import fr.lillite.partage.security.LockGate
import fr.lillite.partage.security.LockState
import fr.lillite.partage.ui.RescueScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * PN-21: shown instead of the app after three crashes in a row. Nothing of the app runs behind it: no
 * network, no engine, no list. It uses the least it can, so that what crashes the app does not crash it.
 */
class RescueActivity : FragmentActivity() { // the app lock asks its question only from one
    private val app get() = application as PartageApp
    private val message = MutableStateFlow<String?>(null)
    private val busy = MutableStateFlow(false)

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!app.rescue) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        enableEdgeToEdge()
        Rescue.told(this)
        val settings = app.prefs.settings.value
        fr.lillite.partage.security.applySecureScreen(this, settings.secureScreen)
        setContent {
            val said by message.collectAsState()
            val working by busy.collectAsState()
            Theme(settings.theme, settings.dynamicColor, settings.display) {
                androidx.compose.runtime.CompositionLocalProvider(LocalLockMode provides LockMode.of(settings.appLock)) {
                    LockGate(messages = false) {
                        RescueScreen(
                            message = said, busy = working,
                            crash = { withContext(Dispatchers.IO) { app.crashes.lastStop()?.let { f -> runCatching { DiagnosticExport(app).crashText(f) }.getOrNull() } } },
                            saveLog = ::saveLog, saveBackup = ::saveBackup, restart = ::restart, openVersions = ::openVersions,
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        app.prefs.settings.value.let { LockState.onStart(LockMode.of(it.appLock), it.appLockDelayS) }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) LockState.onStop()
    }

    /** Where a corrected version is: the app's own update does not run here. */
    private fun openVersions() {
        val page = Uri.parse("https://github.com/${BuildConfig.DEPOT}/releases")
        runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, page)) }.onFailure { message.value = page.toString() } // no browser: the address, to type elsewhere
    }

    /** The log and the crash reports, without what names people or files. */
    private fun saveLog(uri: Uri) = work {
        val parts = setOf(DiagnosticFile.Part.APP, DiagnosticFile.Part.CRASHES, DiagnosticFile.Part.JOURNAL, DiagnosticFile.Part.ACTIONS)
        val export = DiagnosticExport(app)
        export.saveTo(export.prepare(DiagnosticExport.Choice(parts, clean = true, gzip = false)), uri)
        appText(R.string.prot_secours_journal_ecrit)
    }

    private fun saveBackup(uri: Uri, password: CharArray) = work {
        val engines = runCatching { app.engines }.onFailure { Journal.w("Appli", "Page de secours : moteurs laissés fermés", it) }.getOrNull()
        val missing = try {
            Backups.exportTo(app, engines, app.prefs, uri, password)
        } finally {
            password.fill(' ')
            // a crash on the way leaves the mark: the next backup goes without the engines
            if (engines != null) Rescue.enginesDone(app)
        }
        if (missing.isEmpty()) appText(R.string.prot_secours_sauvegarde_ecrite) else appText(R.string.prot_secours_sauvegarde_partielle, Backups.lacks(missing))
    }

    /** [block] off the main thread; it gives the sentence to show. */
    private fun work(block: () -> String) {
        busy.value = true
        lifecycleScope.launch {
            message.value = withContext(Dispatchers.IO) { runCatching(block) }.fold(
                { it },
                {
                    Journal.e("Appli", "Page de secours", it)
                    appText(R.string.prot_secours_echec, it.message ?: it.javaClass.simpleName)
                },
            )
            busy.value = false
        }
    }

    private fun restart(mode: StartMode) {
        busy.value = true
        app.crashes.startNext(mode)
        Journal.i("Appli", "Page de secours : redémarrage ${mode.name.lowercase()}")
        app.io.launch(Dispatchers.IO) { Backups.restart(app) }
    }
}

/** PN-21: what the rest of the app needs to know of the rescue start. */
object Rescue {
    private const val CHANNEL = "secours"
    private const val ID = 7406

    /** What the rescue page took from the engines went well: they may be opened there again. */
    fun enginesDone(context: Context) = context.getSharedPreferences("secours", Context.MODE_PRIVATE).edit(commit = true) { remove("moteurs") }

    /** True while the app waits on the rescue page: nothing else may start. */
    fun active(context: Context): Boolean = (context.applicationContext as? PartageApp)?.rescue == true

    /** The app may have been started by Android, with no screen: said by a notification. */
    fun tell(context: Context) = runCatching {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel(CHANNEL, appText(R.string.prot_secours_canal), android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, ID, Intent(context, RescueActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val text = appText(R.string.prot_secours_notification)
        nm.notify(
            ID,
            NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(appText(R.string.prot_secours_titre)).setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build(),
        )
    }

    fun told(context: Context) { context.getSystemService(android.app.NotificationManager::class.java)?.cancel(ID) }
}
