package fr.lillite.partage.files

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import fr.lillite.partage.R
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.Extractor
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.rar.contrat.RarContract
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The RAR extension seen from the app: a separate app (UnRAR, under RARLAB's licence) that reads
 * RAR archives, password-protected ones included. Talks to it through [RarContract] only.
 *
 * The extension never picks a path: for each entry it announces, this side makes the file through
 * [Extractor.ExternalSink] (same checks as zip and 7z: no « .. », no absolute path, no link, the
 * space and zip-bomb limits) and hands it a descriptor of that file only, with its byte budget.
 * The password goes to the extension in memory and is never logged here.
 */
class RarExtension(private val context: Context) : Extractor.External {

    sealed interface State {
        data object Missing : State
        /** Installed, but signed by another key: it would refuse us, and we it. */
        data object OtherKey : State
        data class Ready(val version: String) : State
    }

    @Suppress("DEPRECATION")
    fun state(): State {
        val pm = context.packageManager
        val info = runCatching { pm.getPackageInfo(RarContract.PACKAGE, 0) }.getOrNull() ?: return State.Missing
        if (pm.checkSignatures(context.packageName, RarContract.PACKAGE) != PackageManager.SIGNATURE_MATCH) return State.OtherKey
        return State.Ready(info.versionName ?: "?")
    }

    fun ready(): Boolean = state() is State.Ready

    /** The extension's own page: what it is, and UnRAR's licence. */
    fun aboutIntent(): Intent = Intent().setComponent(ComponentName(RarContract.PACKAGE, "${RarContract.PACKAGE}.AboutActivity"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    override fun extract(
        volumes: List<File>,
        password: CharArray?,
        sink: Extractor.ExternalSink,
        cancelled: () -> Boolean,
        progress: (Long) -> Unit,
    ): Extractor.ExternalOutcome {
        if (!ready()) return Extractor.ExternalOutcome.Failed(Extractor.RAR_MISSING)
        val inbox = LinkedBlockingQueue<Message>()
        val thread = HandlerThread("extension-rar").apply { start() }
        val replies = Messenger(object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) { inbox.offer(Message.obtain(msg)) }
        })
        val connected = CountDownLatch(1)
        var service: Messenger? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) { service = binder?.let { Messenger(it) }; connected.countDown() }
            override fun onServiceDisconnected(name: ComponentName?) { inbox.offer(Message.obtain(null, DISCONNECTED)) }
            override fun onBindingDied(name: ComponentName?) { inbox.offer(Message.obtain(null, DISCONNECTED)) }
            override fun onNullBinding(name: ComponentName?) { connected.countDown() }
        }
        val intent = Intent(RarContract.ACTION).setPackage(RarContract.PACKAGE)
        val opened = ArrayList<ParcelFileDescriptor>()
        try {
            if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) return Extractor.ExternalOutcome.Failed(appText(R.string.nt_rar_ne_repond_pas))
            if (!connected.await(15, TimeUnit.SECONDS) || service == null) return Extractor.ExternalOutcome.Failed(appText(R.string.nt_rar_ne_repond_pas))
            val to = service!!
            volumes.forEach { opened += ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
            val request = Message.obtain(null, RarContract.MSG_EXTRACT).apply {
                replyTo = replies
                data = Bundle().apply {
                    putParcelableArrayList(RarContract.KEY_VOLUMES, ArrayList(opened))
                    putStringArrayList(RarContract.KEY_NAMES, ArrayList(volumes.map { it.name }))
                    password?.takeIf { it.isNotEmpty() }?.let { putCharArray(RarContract.KEY_PASSWORD, it) }
                    putLong(RarContract.KEY_MAX_DICT, dictionaryLimit())
                }
            }
            to.send(request)
            // Our copies of the volumes: the extension got its own through the binder.
            opened.forEach { runCatching { it.close() } }
            opened.clear()

            var cancelSent = false
            while (true) {
                if (cancelled() && !cancelSent) { cancelSent = true; runCatching { to.send(Message.obtain(null, RarContract.MSG_CANCEL)) } }
                val msg = inbox.poll(if (cancelSent) 30 else SILENCE_S, TimeUnit.SECONDS)
                    ?: return Extractor.ExternalOutcome.Failed(if (cancelSent) appText(R.string.nt_rar_annulee) else appText(R.string.nt_rar_ne_repond_plus))
                when (msg.what) {
                    DISCONNECTED -> return Extractor.ExternalOutcome.Failed(appText(R.string.nt_rar_arretee))
                    RarContract.MSG_ENTRY -> answer(to, msg.data, sink, cancelled)
                    RarContract.MSG_PROGRESS -> progress(msg.data.getLong(RarContract.KEY_BYTES))
                    RarContract.MSG_DONE -> return outcome(msg.data.getInt(RarContract.KEY_RESULT, RarContract.RESULT_OTHER), password != null)
                }
            }
        } catch (e: RuntimeException) {
            Journal.w(TAG, "Extension RAR : ${e.javaClass.simpleName}")
            return Extractor.ExternalOutcome.Failed(appText(R.string.nt_rar_erreur))
        } finally {
            opened.forEach { runCatching { it.close() } }
            runCatching { context.unbindService(connection) }
            thread.quitSafely()
        }
    }

    /** Makes the file for one entry (or not) and tells the extension. */
    private fun answer(to: Messenger, entry: Bundle, sink: Extractor.ExternalSink, cancelled: () -> Boolean) {
        val name = entry.getString(RarContract.KEY_NAME).orEmpty()
        val flags = entry.getInt(RarContract.KEY_FLAGS)
        val reply = Message.obtain(null, RarContract.MSG_TARGET)
        var pfd: ParcelFileDescriptor? = null
        try {
            val target = if (cancelled()) null else sink.target(name, flags and RarContract.FLAG_DIR != 0, flags and RarContract.FLAG_LINK != 0)
            reply.data = Bundle().apply {
                if (cancelled()) putBoolean(RarContract.KEY_ABORT, true)
                if (target != null) {
                    pfd = ParcelFileDescriptor.open(target.file, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
                    putParcelable(RarContract.KEY_TARGET, pfd)
                    putLong(RarContract.KEY_BUDGET, target.budget)
                }
            }
            to.send(reply)
        } catch (e: Exception) {
            // Out of space, too many files…: stop the extension, then let the error reach Extractor.
            runCatching { to.send(Message.obtain(null, RarContract.MSG_TARGET).also { it.data = Bundle().apply { putBoolean(RarContract.KEY_ABORT, true) } }) }
            throw e
        } finally {
            pfd?.let { runCatching { it.close() } }
        }
    }

    private fun outcome(code: Int, hadPassword: Boolean): Extractor.ExternalOutcome = when (code) {
        RarContract.RESULT_OK -> Extractor.ExternalOutcome.Ok
        RarContract.RESULT_NEEDS_PASSWORD -> Extractor.ExternalOutcome.NeedsPassword
        RarContract.RESULT_BAD_PASSWORD, RarContract.RESULT_BAD_DATA_OR_PASSWORD ->
            if (hadPassword) Extractor.ExternalOutcome.NeedsPassword else Extractor.ExternalOutcome.Failed(RarContract.describe(code))
        else -> Extractor.ExternalOutcome.Failed(RarContract.describe(code))
    }

    /** Memory the extension may take for a dictionary: half of the phone's RAM. */
    private fun dictionaryLimit(): Long {
        val mi = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(mi)
        return (mi.totalMem / 2).coerceAtLeast(256L shl 20)
    }

    private companion object {
        const val TAG = "Extension RAR"
        const val DISCONNECTED = -1
        /** No news from the extension for this long, even between two big files: it is stuck. */
        const val SILENCE_S = 600L
    }
}
