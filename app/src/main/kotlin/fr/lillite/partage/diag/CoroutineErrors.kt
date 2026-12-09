package fr.lillite.partage.diag

import fr.lillite.partage.core.CrashSignature
import fr.lillite.partage.core.Journal
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Global handler of the coroutines library (found by ServiceLoader, JR-29): any exception no
 * coroutine caught is written to the log with the coroutine's name and its signature, before
 * the usual handling (the crash report). It changes nothing to what happens next.
 */
class CoroutineErrors : AbstractCoroutineContextElement(CoroutineExceptionHandler), CoroutineExceptionHandler {
    override fun handleException(context: CoroutineContext, exception: Throwable) {
        runCatching {
            Journal.log(Journal.Level.ERROR, "Appli", "Erreur non rattrapée dans une tâche de fond « ${context[CoroutineName]?.name ?: "sans nom"} »",
                exception, mapOf("signature" to CrashSignature.of(exception)))
        }
    }
}
