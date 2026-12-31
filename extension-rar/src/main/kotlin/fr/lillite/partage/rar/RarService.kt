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
package fr.lillite.partage.rar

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
import android.system.Os
import android.util.Log
import fr.lillite.partage.rar.contrat.RarContract
import java.io.File
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.deleteRecursively

/**
 * The extension's only door: Partage P2P binds it and sends archives (see [RarContract]).
 *
 * It answers only an app signed by the same key (checked on every message, on top of the signature
 * permission). It never opens a path from the archive: the app gives it, entry by entry, a file it
 * created itself. The password stays in memory and is wiped once the archive is done; nothing here
 * logs it.
 */
class RarService : Service() {
    private val busy = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val answers = LinkedBlockingQueue<Bundle>()

    private val incoming = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val reply = msg.replyTo
            if (!trusted(msg.sendingUid)) {
                Log.w(TAG, "Appel refusé : appli signée par une autre clé")
                reply?.let { send(it, RarContract.MSG_DONE) { putInt(RarContract.KEY_RESULT, RarContract.RESULT_REFUSED) } }
                return
            }
            when (msg.what) {
                RarContract.MSG_HELLO -> reply?.let {
                    send(it, RarContract.MSG_HELLO) {
                        putInt(RarContract.KEY_PROTOCOL, RarContract.PROTOCOL)
                        putString(RarContract.KEY_UNRAR_VERSION, runCatching { UnrarNative.version() }.getOrDefault("?"))
                    }
                }
                RarContract.MSG_EXTRACT -> {
                    val data = Bundle(msg.data)
                    if (reply == null) return
                    if (!busy.compareAndSet(false, true)) {
                        closeVolumes(data)
                        wipePassword(data)
                        send(reply, RarContract.MSG_DONE) { putInt(RarContract.KEY_RESULT, RarContract.RESULT_OTHER) }
                        return
                    }
                    cancelled.set(false)
                    answers.clear()
                    Thread({ extract(data, reply) }, "extraction-rar").start()
                }
                RarContract.MSG_TARGET -> answers.offer(Bundle(msg.data))
                RarContract.MSG_CANCEL -> {
                    cancelled.set(true)
                    answers.offer(Bundle().apply { putBoolean(RarContract.KEY_ABORT, true) })
                }
            }
        }
    })

    override fun onBind(intent: Intent?): IBinder = incoming.binder

    override fun onUnbind(intent: Intent?): Boolean {
        // The app went away mid-way: stop rather than keep writing for nobody.
        cancelled.set(true)
        answers.offer(Bundle().apply { putBoolean(RarContract.KEY_ABORT, true) })
        return false
    }

    private fun trusted(uid: Int): Boolean =
        uid == Process.myUid() || (uid >= 0 && packageManager.checkSignatures(uid, Process.myUid()) == PackageManager.SIGNATURE_MATCH)

    @Suppress("DEPRECATION")
    private fun volumes(data: Bundle): List<ParcelFileDescriptor> {
        data.classLoader = ParcelFileDescriptor::class.java.classLoader
        return data.getParcelableArrayList<ParcelFileDescriptor>(RarContract.KEY_VOLUMES).orEmpty()
    }

    private fun closeVolumes(data: Bundle) = volumes(data).forEach { runCatching { it.close() } }

    private fun wipePassword(data: Bundle) {
        data.getCharArray(RarContract.KEY_PASSWORD)?.fill('\u0000')
        data.remove(RarContract.KEY_PASSWORD)
    }

    private fun extract(data: Bundle, reply: Messenger) {
        val volumes = volumes(data)
        val names = data.getStringArrayList(RarContract.KEY_NAMES).orEmpty()
        val password = data.getCharArray(RarContract.KEY_PASSWORD)
        data.remove(RarContract.KEY_PASSWORD)
        val maxDictionary = data.getLong(RarContract.KEY_MAX_DICT, 0L)
        // The volumes are reached under their own names, so that UnRAR finds « .part2.rar », « .r00 »…
        // by itself: links in a private folder towards the descriptors the app gave.
        val session = File(cacheDir, "volumes/" + UUID.randomUUID())
        var result = longArrayOf(RarContract.RESULT_OTHER.toLong(), 0, 0)
        try {
            check(volumes.isNotEmpty() && volumes.size == names.size) { "volumes" }
            check(session.mkdirs()) { "dossier de travail" }
            val links = volumes.mapIndexed { i, pfd ->
                val name = names[i].substringAfterLast('/').replace(Regex("[\\u0000-\\u001f]"), "_").ifEmpty { "volume$i.rar" }
                File(session, name).also { Os.symlink("/proc/self/fd/" + pfd.fd, it.path) }
            }
            result = UnrarNative.extract(links.first().path, password, Bridge(reply, maxDictionary))
        } catch (e: Exception) {
            Log.w(TAG, "Extraction impossible : ${e.javaClass.simpleName}")
        } finally {
            password?.fill('\u0000')
            volumes.forEach { runCatching { it.close() } }
            // Links to the volumes (/proc/self/fd): removed as links, never followed.
            deleteTree(session)
            busy.set(false)
        }
        Log.i(TAG, "Extraction terminée : résultat ${result[0]}, ${result[1]} fichier(s)")
        send(reply, RarContract.MSG_DONE) {
            putInt(RarContract.KEY_RESULT, result[0].toInt())
            putLong(RarContract.KEY_FILES, result[1])
            putLong(RarContract.KEY_BYTES, result[2])
        }
    }

    /** One archive's conversation with the app, on the extracting thread. */
    private inner class Bridge(private val reply: Messenger, private val maxDictionary: Long) : UnrarNative.Sink {
        private var target: ParcelFileDescriptor? = null
        private var budget = 0L
        private var lastReport = 0L

        override fun begin(name: String, size: Long, flags: Int): Int {
            if (cancelled.get()) return ABORT
            if (!send(reply, RarContract.MSG_ENTRY) {
                    putString(RarContract.KEY_NAME, name)
                    putLong(RarContract.KEY_SIZE, size)
                    putInt(RarContract.KEY_FLAGS, flags)
                }
            ) return ABORT
            val answer = answers.poll(ANSWER_TIMEOUT_S, TimeUnit.SECONDS) ?: return ABORT
            if (answer.getBoolean(RarContract.KEY_ABORT, false) || cancelled.get()) return ABORT
            answer.classLoader = ParcelFileDescriptor::class.java.classLoader
            @Suppress("DEPRECATION")
            val pfd = answer.getParcelable<ParcelFileDescriptor>(RarContract.KEY_TARGET) ?: return SKIP
            target = pfd
            budget = answer.getLong(RarContract.KEY_BUDGET, 0L)
            return pfd.fd
        }

        override fun budget(): Long = budget

        override fun progress(total: Long): Boolean {
            val now = System.nanoTime()
            if (now - lastReport > 250_000_000L) {
                lastReport = now
                send(reply, RarContract.MSG_PROGRESS) { putLong(RarContract.KEY_BYTES, total) }
            }
            return !cancelled.get()
        }

        override fun finished(code: Int) {
            target?.let { runCatching { it.close() } }
            target = null
            budget = 0
        }

        override fun allowDictionary(bytes: Long): Boolean = bytes in 1..maxDictionary
    }

    private fun send(to: Messenger, what: Int, fill: Bundle.() -> Unit): Boolean = runCatching {
        to.send(Message.obtain(null, what).apply { data = Bundle().apply(fill) })
    }.isSuccess

    private companion object {
        const val TAG = "ExtensionRAR"
        const val SKIP = -1
        const val ABORT = -2
        const val ANSWER_TIMEOUT_S = 120L
    }
}

/**
 * Erases [dir] without following any symbolic link (same rule as deleteTree in core, which this
 * separate APK does not carry; checked by .github/scripts/verifier-suppressions.py).
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
private fun deleteTree(dir: File) {
    try {
        dir.toPath().deleteRecursively()
    } catch (_: java.io.IOException) {
        // Left in the private cache; the next extraction uses another folder.
    }
}
