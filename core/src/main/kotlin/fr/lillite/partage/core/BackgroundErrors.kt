package fr.lillite.partage.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * What happens to an error nobody expected in a background task: written to the log as an error, kept
 * as a report, and the app goes on (a failed refresh must not cut the downloads). Only for the scopes
 * of the app and of its engines; a screen's own errors keep the usual handling.
 *
 * The Java machine's own failures (memory exhausted…) are not survivable: they still end the app, with
 * their crash report.
 */
object BackgroundErrors {
    /** Keeps a report: the task, then its error. Set by the app; called once per distinct error and per run. */
    @Volatile var report: ((String, Throwable) -> Unit)? = null

    /** Times each distinct error (its signature) came back since the start. */
    private val seen = ConcurrentHashMap<String, AtomicInteger>()

    /** For the scope of [owner] (« eMule », « Automatisation »…), the tag of its lines in the log. */
    fun handler(owner: String): CoroutineExceptionHandler = CoroutineExceptionHandler { context, e ->
        if (e is VirtualMachineError) {
            val thread = Thread.currentThread()
            thread.uncaughtExceptionHandler?.uncaughtException(thread, e)
        } else {
            note(owner, context[CoroutineName]?.name ?: "tâche de fond", e)
        }
    }

    /**
     * One round of a loop, or one item of a flow: a failure is noted and the next round comes as usual,
     * where it would otherwise end the loop until the next start.
     */
    suspend inline fun guarded(owner: String, task: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            // the loop itself is cancelled: it ends; a cancellation from elsewhere is a failure like another
            currentCoroutineContext().ensureActive()
            note(owner, task, e)
        } catch (e: VirtualMachineError) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) { // the point of this function
            note(owner, task, e)
        }
    }

    /** Every error reaches the log; one that keeps coming back is written in full once, then counted. */
    fun note(owner: String, task: String, e: Throwable) {
        val signature = runCatching { CrashSignature.of(e) }.getOrDefault("?")
        val times = seen.computeIfAbsent(signature) { AtomicInteger() }.incrementAndGet()
        val fields = mapOf("signature" to signature, "fois" to times)
        if (times == 1) {
            Journal.log(Journal.Level.ERROR, owner, "Erreur inattendue, l'appli continue : $task", e, fields)
            runCatching { report?.invoke("$owner : $task", e) }.onFailure { Journal.w(owner, "Rapport d'erreur non écrit", it) }
        } else if (times in COUNTED || times % COUNTED.last() == 0) {
            Journal.log(Journal.Level.ERROR, owner, "Même erreur, $times fois depuis le lancement : $task (${e.javaClass.simpleName})", null, fields)
        }
    }

    private val COUNTED = listOf(2, 10, 100, 1_000)
}
