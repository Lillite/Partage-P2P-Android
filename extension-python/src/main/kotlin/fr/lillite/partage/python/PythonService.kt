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
class PythonService : Service() {
    private val workers = Executors.newFixedThreadPool(PARALLEL) { r -> Thread(r, "extension-python").apply { isDaemon = true } }
    private val watchdog = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "extension-python-delais").apply { isDaemon = true } }
    private val tasks = ConcurrentHashMap<Long, PluginTask>()

    private lateinit var incoming: Messenger

    override fun onCreate() {
        super.onCreate()
        incoming = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) = receive(msg)
        })
        watchdog.scheduleWithFixedDelay(::checkTimes, WATCH_S, WATCH_S, TimeUnit.SECONDS)
    }

    override fun onBind(intent: Intent?): IBinder = incoming.binder

    override fun onDestroy() {
        tasks.values.forEach { it.cancel() }
        watchdog.shutdownNow()
        workers.shutdownNow()
        super.onDestroy()
    }

    private fun receive(msg: Message) {
        val reply = msg.replyTo
        if (!trusted(msg.sendingUid)) {
            Log.w(TAG, "Appel refusé : appli signée par une autre clé")
            reply?.let { send(it, msg.what) { putString(PythonContract.KEY_ERROR, "appli signée par une autre clé") } }
            return
        }
        val data = Bundle(msg.data)
        val id = data.getLong(PythonContract.KEY_ID)
        // MSG_HTTP here is the app's answer to a plugin's request
        when (msg.what) {
            PythonContract.MSG_HELLO -> reply?.let { to -> workers.execute { hello(to) } }
            PythonContract.MSG_CHECK -> reply?.let { to -> workers.execute { check(to, data) } }
            PythonContract.MSG_SEARCH, PythonContract.MSG_DOWNLOAD -> reply?.let { to -> start(msg.what, to, data) }
            PythonContract.MSG_HTTP -> tasks[id]?.answer(data)
            PythonContract.MSG_CANCEL -> tasks[id]?.cancel()
        }
    }

    private fun python(): Python {
        synchronized(PythonService::class.java) {
            if (!Python.isStarted()) {
                Python.start(AndroidPlatform(this))
                Python.getInstance().getModule("partage_runner").callAttr(
                    "init",
                    File(filesDir, "extensions").absolutePath,
                    File(cacheDir, "python-tmp").absolutePath,
                )
            }
        }
        return Python.getInstance()
    }

    private fun hello(to: Messenger) {
        val version = runCatching { python().getModule("platform").callAttr("python_version").toString() }
        send(to, PythonContract.MSG_HELLO) {
            putInt(PythonContract.KEY_PROTOCOL, PythonContract.PROTOCOL)
            putString(PythonContract.KEY_PYTHON, version.getOrNull())
            putBoolean(PythonContract.KEY_READY, version.isSuccess)
            version.exceptionOrNull()?.let { putString(PythonContract.KEY_ERROR, "Python ne démarre pas : ${it.message}") }
        }
    }

    private fun check(to: Messenger, data: Bundle) {
        val file = data.getString(PythonContract.KEY_FILE).orEmpty()
        val code = data.getString(PythonContract.KEY_CODE).orEmpty()
        val answer = runCatching {
            require(PythonContract.validFile(file)) { "nom de fichier refusé" }
            require(code.length <= PythonContract.MAX_CODE) { "extension trop grosse" }
            JSONObject(python().getModule("partage_runner").callAttr("check", file, code).toString())
        }
        send(to, PythonContract.MSG_CHECK) {
            putLong(PythonContract.KEY_ID, data.getLong(PythonContract.KEY_ID))
            answer.onSuccess { j ->
                putString(PythonContract.KEY_NAME, j.optString("name"))
                putString(PythonContract.KEY_SITE, j.optString("url"))
                val cats = j.optJSONArray("categories")
                putStringArray(PythonContract.KEY_CATEGORIES, Array(cats?.length() ?: 0) { cats!!.getString(it) })
                putBoolean(PythonContract.KEY_DOWNLOADS, j.optBoolean("downloads"))
            }
            answer.exceptionOrNull()?.let { putString(PythonContract.KEY_ERROR, describe(it)) }
        }
    }

    private fun start(what: Int, to: Messenger, data: Bundle) {
        val id = data.getLong(PythonContract.KEY_ID)
        val timeout = data.getLong(PythonContract.KEY_TIMEOUT_MS, DEFAULT_TIMEOUT_MS).coerceIn(1_000L, MAX_TIMEOUT_MS)
        val task = PluginTask(id, to, incoming, System.currentTimeMillis() + timeout)
        if (tasks.putIfAbsent(id, task) != null) return
        workers.execute {
            val outcome = runCatching { runTask(what, task, data) }
            tasks.remove(id)
            finish(what, task, outcome.exceptionOrNull())
        }
    }

    private fun runTask(what: Int, task: PluginTask, data: Bundle) {
        val file = data.getString(PythonContract.KEY_FILE).orEmpty()
        val code = data.getString(PythonContract.KEY_CODE).orEmpty()
        require(PythonContract.validFile(file)) { "nom de fichier refusé" }
        val runner = python().getModule("partage_runner")
        if (what == PythonContract.MSG_SEARCH) {
            val words = data.getString(PythonContract.KEY_QUERY).orEmpty()
            runner.callAttr("search", task, file, code, words, data.getString(PythonContract.KEY_CATEGORY) ?: "all")
        } else {
            runner.callAttr("download", task, file, code, data.getString(PythonContract.KEY_URL).orEmpty())
        }
    }

    /** The last message of a search or download: its error (none when the app cancelled it), its log, what it got. */
    private fun finish(what: Int, task: PluginTask, failure: Throwable?) {
        val error = when {
            task.late -> "délai dépassé"
            failure == null || task.cancelled() -> null
            else -> describe(failure)
        }
        task.send(if (what == PythonContract.MSG_SEARCH) PythonContract.MSG_DONE else PythonContract.MSG_DOWNLOAD) {
            error?.let { putString(PythonContract.KEY_ERROR, it) }
            val log = (task.logTail + (failure as? PyException)?.message.orEmpty()).takeLast(PythonContract.MAX_LOG)
            if (log.isNotBlank()) putString(PythonContract.KEY_LOG, log)
            if (what == PythonContract.MSG_DOWNLOAD && error == null) {
                task.torrent?.let { putByteArray(PythonContract.KEY_BODY, it) }
                task.magnet?.let { putString(PythonContract.KEY_LINK, it) }
            }
        }
    }

    /**
     * Every few seconds: a task past its time is told to stop (its next request or result raises in
     * Python); one still running [KILL_GRACE_MS] later never asks anything, so only stopping the
     * process stops it. The others running then are told so first.
     */
    private fun checkTimes() {
        val now = System.currentTimeMillis()
        tasks.values.filter { now > it.deadline }.forEach { it.cancel() }
        if (tasks.values.none { now > it.deadline + KILL_GRACE_MS }) return
        Log.w(TAG, "Une extension ne s'arrête pas : arrêt du processus")
        tasks.values.forEach { t ->
            t.send(PythonContract.MSG_DONE) { putString(PythonContract.KEY_ERROR, if (now > t.deadline) "délai dépassé, extension arrêtée" else "extension Python redémarrée") }
        }
        Process.killProcess(Process.myPid())
    }

    private companion object {
        const val TAG = "ExtensionPython"

        /** Searches run at the same time (one per plugin of a search, mostly waiting on the app). */
        const val PARALLEL = 12

        const val WATCH_S = 5L
        const val KILL_GRACE_MS = 15_000L
        const val DEFAULT_TIMEOUT_MS = 60_000L
        const val MAX_TIMEOUT_MS = 10 * 60_000L
    }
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
