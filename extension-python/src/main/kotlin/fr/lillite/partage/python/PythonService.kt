/*
 * Copyright 2026 The Partage P2P authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package fr.lillite.partage.python

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import com.chaquo.python.PyException
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import fr.lillite.partage.python.contrat.PythonContract
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The extension's only door: Partage P2P binds it and asks it to load, search with, or download
 * through qBittorrent plugins (see [PythonContract]).
 *
 * It answers only an app signed by the same key (checked on every message, on top of the signature
 * permission). It has no Internet permission: a plugin reaches a site only through the app. A
 * plugin that runs past its time is stopped, and if Python cannot stop it (a loop that never asks
 * anything), the whole process is: the next request starts a new one.
 */
@Suppress("TooManyFunctions") // one function per message and per way the process ends
open class PythonService : Service() {
    private val workers = Executors.newFixedThreadPool(PARALLEL) { r -> Thread(r, "extension-python").apply { isDaemon = true } }

    /** Hello has its own thread: a full pool of searches never keeps the app from knowing Python is there. */
    private val hellos = Executors.newSingleThreadExecutor { r -> Thread(r, "extension-python-bonjour").apply { isDaemon = true } }

    /** Lives as long as the process: a plugin still looping once the app has left is stopped too. */
    private val watchdog = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "extension-python-delais").apply { isDaemon = true } }
    private val tasks = ConcurrentHashMap<Long, PluginTask>()

    /** A refused plugin ran its top level: the process stops once nothing runs ([PythonContract.MSG_RESET]). */
    @Volatile private var resetWhenIdle = false

    /** #344: the app unbinds itself after a reset; the process then ends with the service, not before. */
    @Volatile private var appUnbinds = false

    /** #344: the process is about to stop (a stuck plugin): notices sent once, the stop scheduled once. */
    private val stopping = java.util.concurrent.atomic.AtomicBoolean()

    private lateinit var incoming: Messenger

    override fun onCreate() {
        super.onCreate()
        incoming = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                // a message this side cannot read never takes the extension down
                runCatching { receive(msg) }.onFailure { Log.w(TAG, "Message illisible", it) }
            }
        })
        watchdog.scheduleWithFixedDelay(::checkTimes, WATCH_S, WATCH_S, TimeUnit.SECONDS)
    }

    override fun onBind(intent: Intent?): IBinder = incoming.binder

    override fun onDestroy() {
        tasks.values.forEach { it.cancel(app = true) }
        hellos.shutdownNow()
        workers.shutdownNow()
        super.onDestroy()
        // The process exists for this service only: it ends with it. Python cannot stop a plugin that
        // never asks anything, nor unload one (a refused plugin, a module a plugin changed): the next
        // request gets a fresh process.
        Process.killProcess(Process.myPid())
    }

    private fun receive(msg: Message) {
        val reply = msg.replyTo
        val data = Bundle(msg.data)
        val id = data.getLong(PythonContract.KEY_ID)
        if (!trusted(msg.sendingUid)) {
            Log.w(TAG, "Appel refusé : appli signée par une autre clé")
            reply?.let {
                send(it, msg.what) {
                    putLong(PythonContract.KEY_ID, id)
                    putString(PythonContract.KEY_ERROR, "appli signée par une autre clé")
                }
            }
            return
        }
        // #344: a process about to stop (a refused plugin's top level ran in it, or a plugin is stuck)
        // takes no new request: it would run in that very Python. The app opens a new process for it.
        if ((resetWhenIdle || stopping.get()) && msg.what in NEW_REQUESTS) return refuseWhileStopping(msg.what, reply, data, id)
        // MSG_HTTP here is the app's answer to a plugin's request
        when (msg.what) {
            PythonContract.MSG_HELLO -> reply?.let { to -> hellos.execute { hello(to, id) } }

            PythonContract.MSG_CHECK, PythonContract.MSG_SEARCH, PythonContract.MSG_DOWNLOAD -> reply?.let { to -> start(msg.what, to, data) }

            PythonContract.MSG_HTTP -> tasks[id]?.answer(data) ?: closePipe(data)

            PythonContract.MSG_CANCEL -> tasks[id]?.cancel(app = true)

            PythonContract.MSG_RESET -> {
                resetWhenIdle = true
                appUnbinds = data.getBoolean(PythonContract.KEY_UNBINDS)
                resetIfIdle()
            }
        }
    }

    /** #344: a new request in a process about to stop: answered at once, never run in that Python. */
    private fun refuseWhileStopping(what: Int, reply: Messenger?, data: Bundle, id: Long) {
        closeCode(data)
        val to = reply ?: return
        send(to, if (what == PythonContract.MSG_SEARCH || what == PythonContract.MSG_DOWNLOAD) PythonContract.MSG_DONE else what) {
            putLong(PythonContract.KEY_ID, id)
            putBoolean(PythonContract.KEY_RESTART, true)
            putString(PythonContract.KEY_ERROR, "extension Python en cours d'arrêt, réessayez")
        }
    }

    /** Folders of its own for the plugins allowed on the local network ([PythonLocalService]). */
    protected open val folderSuffix = ""

    private fun python(): Python {
        synchronized(PythonService::class.java) {
            if (!Python.isStarted()) {
                Python.start(AndroidPlatform(this))
                Python.getInstance().getModule("partage_runner").callAttr(
                    "init",
                    File(filesDir, "extensions$folderSuffix").absolutePath,
                    File(cacheDir, "python-tmp$folderSuffix").absolutePath,
                )
            }
        }
        return Python.getInstance()
    }

    private fun hello(to: Messenger, id: Long) {
        val version = runCatching { python().getModule("platform").callAttr("python_version").toString() }
        send(to, PythonContract.MSG_HELLO) {
            putLong(PythonContract.KEY_ID, id)
            putInt(PythonContract.KEY_PROTOCOL, PythonContract.PROTOCOL)
            putString(PythonContract.KEY_PYTHON, version.getOrNull())
            putBoolean(PythonContract.KEY_READY, version.isSuccess)
            version.exceptionOrNull()?.let { putString(PythonContract.KEY_ERROR, it.message ?: it.javaClass.simpleName) }
        }
    }

    private fun start(what: Int, to: Messenger, data: Bundle) {
        val id = data.getLong(PythonContract.KEY_ID)
        val timeout = data.getLong(PythonContract.KEY_TIMEOUT_MS, DEFAULT_TIMEOUT_MS).coerceIn(1_000L, MAX_TIMEOUT_MS)
        val task = PluginTask(id, to, incoming, timeout)
        if (tasks.putIfAbsent(id, task) != null) {
            closeCode(data)
            return
        }
        workers.execute {
            val outcome = runCatching {
                val code = codeOf(data)
                python()
                task.begin()
                runTask(what, task, data, code)
            }
            tasks.remove(id)
            finish(what, task, outcome)
            resetIfIdle()
        }
    }

    private fun runTask(what: Int, task: PluginTask, data: Bundle, code: String): String? {
        val file = data.getString(PythonContract.KEY_FILE).orEmpty()
        require(PythonContract.validFile(file)) { "nom de fichier refusé" }
        val runner = python().getModule("partage_runner")
        return when (what) {
            PythonContract.MSG_CHECK -> runner.callAttr("check", task, file, code).toString()

            PythonContract.MSG_SEARCH -> {
                val words = data.getString(PythonContract.KEY_QUERY).orEmpty()
                runner.callAttr("search", task, file, code, words, data.getString(PythonContract.KEY_CATEGORY) ?: "all")
                null
            }

            else -> {
                runner.callAttr("download", task, file, code, data.getString(PythonContract.KEY_URL).orEmpty())
                null
            }
        }
    }

    /** The last message of a check, search or download: its error (none when the app cancelled it), its log, what it got. */
    private fun finish(what: Int, task: PluginTask, outcome: Result<String?>) {
        val failure = outcome.exceptionOrNull()
        val error = when {
            task.late -> "délai dépassé"
            failure == null || task.cancelledByApp -> null
            else -> describe(failure)
        }
        val answer = if (what == PythonContract.MSG_SEARCH) PythonContract.MSG_DONE else what
        var sentPipe: ParcelFileDescriptor? = null
        task.send(answer) {
            error?.let { putString(PythonContract.KEY_ERROR, it) }
            val log = (task.logTail + (failure as? PyException)?.message.orEmpty()).takeLast(PythonContract.MAX_LOG)
            if (log.isNotBlank()) putString(PythonContract.KEY_LOG, log)
            if (error == null) sentPipe = gotten(what, task, outcome)
        }
        // our copy of the read end: the app has its own once the message is sent (or none if it failed)
        sentPipe?.let { runCatching { it.close() } }
    }

    /** After a refused plugin: a new process for the next request, as soon as nothing runs. */
    private fun resetIfIdle() {
        if (!resetWhenIdle || tasks.isNotEmpty()) return
        Log.i(TAG, "Extension refusée chargée : nouveau processus à la prochaine demande")
        // #344: an app that unbinds itself ends the service, and the process with it (onDestroy); a
        // process killed while bound would be a crash, and Android would hold the next binding.
        // Stopped anyway if the app has not unbound in time; an older app is stopped for at once.
        if (appUnbinds) stopLater() else stopNow()
    }

    private fun stopNow() {
        stopSelf()
        Process.killProcess(Process.myPid())
    }

    /** #344: the process stops itself only if the app has not unbound by then (onDestroy ends it first). */
    private fun stopLater() {
        if (stopping.compareAndSet(false, true)) watchdog.schedule(::stopNow, PythonContract.UNBIND_WAIT_MS, TimeUnit.MILLISECONDS)
    }

    /**
     * Every few seconds: a task past its time is told to stop (its next request or result raises in
     * Python); one still running [KILL_GRACE_MS] later never asks anything, so only stopping the
     * process stops it. The others running then are told so first, with [PythonContract.KEY_RESTART].
     */
    private fun checkTimes() {
        val now = System.currentTimeMillis()
        tasks.values.filter { now > it.deadline }.forEach { it.cancel(app = false) }
        if (tasks.values.none { now > it.deadline + KILL_GRACE_MS }) return
        // #344: the notices go once; the app unbinds on them, which ends the process cleanly
        if (stopping.get()) return
        Log.w(TAG, "Une extension ne s'arrête pas : arrêt du processus")
        tasks.values.forEach { t ->
            t.send(PythonContract.MSG_DONE) {
                putBoolean(PythonContract.KEY_RESTART, true)
                putString(PythonContract.KEY_ERROR, if (now > t.deadline) "délai dépassé, extension arrêtée" else "extension Python redémarrée")
            }
        }
        stopLater()
    }

    private companion object {
        const val TAG = "ExtensionPython"

        /** Checks, searches and downloads at the same time (mostly waiting on the app's requests). */
        const val PARALLEL = 24

        const val WATCH_S = 5L
        const val KILL_GRACE_MS = 15_000L

        /** The messages that start something in Python (#344: refused by a process about to stop). */
        private val NEW_REQUESTS = setOf(PythonContract.MSG_HELLO, PythonContract.MSG_CHECK, PythonContract.MSG_SEARCH, PythonContract.MSG_DOWNLOAD)
        const val DEFAULT_TIMEOUT_MS = 60_000L
        const val MAX_TIMEOUT_MS = 10 * 60_000L
    }
}

/** What a check or a download got, into its last message; returns the pipe of a .torrent sent. */
private fun Bundle.gotten(what: Int, task: PluginTask, outcome: Result<String?>): ParcelFileDescriptor? {
    if (what == PythonContract.MSG_CHECK) outcome.getOrNull()?.let { checked(JSONObject(it)) }
    if (what != PythonContract.MSG_DOWNLOAD) return null
    // a magnet wins: no pipe left unread
    task.magnet?.let {
        putString(PythonContract.KEY_LINK, it)
        return null
    }
    return task.torrent?.let { pipeOf(it) }?.also { putParcelable(PythonContract.KEY_PIPE, it) }
}

/** What partage_runner.check said of a plugin, in the answer. */
private fun Bundle.checked(j: JSONObject) {
    putString(PythonContract.KEY_NAME, j.optString("name"))
    putString(PythonContract.KEY_SITE, j.optString("url"))
    val cats = j.optJSONArray("categories")
    putStringArray(PythonContract.KEY_CATEGORIES, Array(cats?.length() ?: 0) { cats!!.getString(it) })
    putBoolean(PythonContract.KEY_DOWNLOADS, j.optBoolean("downloads"))
}

/** A plugin's code, from the pipe the app wrote it to (never through the binder). */
@Suppress("DEPRECATION")
private fun codeOf(data: Bundle): String {
    data.classLoader = ParcelFileDescriptor::class.java.classLoader
    val pipe = data.getParcelable<ParcelFileDescriptor>(PythonContract.KEY_CODE_PIPE) ?: throw IllegalArgumentException("code absent")
    val bytes = ParcelFileDescriptor.AutoCloseInputStream(pipe).use { readAtMost(it, PythonContract.MAX_CODE) }
    return bytes.toString(Charsets.UTF_8)
}

@Suppress("DEPRECATION")
private fun closeCode(data: Bundle) {
    runCatching {
        data.classLoader = ParcelFileDescriptor::class.java.classLoader
        data.getParcelable<ParcelFileDescriptor>(PythonContract.KEY_CODE_PIPE)?.close()
    }
}

/** The read end of a pipe [bytes] are written to, on a thread of their own (the app reads while we write). */
internal fun pipeOf(bytes: ByteArray): ParcelFileDescriptor {
    val (read, write) = ParcelFileDescriptor.createPipe()
    Thread({ runCatching { ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(bytes) } } }, "extension-python-tube").apply { isDaemon = true }.start()
    return read
}

/** Only an app signed by the same key (or this one) may ask anything. */
private fun android.content.Context.trusted(uid: Int): Boolean =
    uid == Process.myUid() || (uid >= 0 && packageManager.checkSignatures(uid, Process.myUid()) == PackageManager.SIGNATURE_MATCH)

/** A Python error in one line: its type and message, without the traceback. */
private fun describe(e: Throwable): String {
    val text = (e.message ?: e.javaClass.simpleName).lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
    return text.take(MAX_ERROR)
}

private const val MAX_ERROR = 300

private fun send(to: Messenger, what: Int, fill: Bundle.() -> Unit): Boolean = runCatching {
    to.send(Message.obtain(null, what).apply { data = Bundle().apply(fill) })
}.isSuccess

/** [PythonService] in its own process (« :reseau_local »), for the plugins allowed the local network. */
class PythonLocalService : PythonService() {
    override val folderSuffix = "-local"
}
