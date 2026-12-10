package fr.lillite.partage.ed2k

import java.io.File

/**
 * Works around a race in aMule 2.3.3's task scheduler (ThreadScheduler.cpp).
 *
 * The scheduler thread leaves its loop as soon as no task is left. CreateSchedulerThread()
 * starts a new thread only when the old one is no longer alive. A task added between the two
 * finds the old thread still alive, so no thread is started, and the task then waits for the
 * next task to be added.
 *
 * A finished download hits that window every time it completes. The hashing task ends,
 * then the main thread adds the completion task (CPartFile::CompleteFile, then
 * PerformFileComplete). In CI, the file then stays "Completing" for good: the .part never
 * reaches Incoming. The cases seen were aMule logging "Suspending upload of file" and
 * "show dl" saying "Completing" five minutes later.
 *
 * Any new task starts a fresh thread, which runs the waiting one. Incoming is always shared,
 * so a new small file there plus "reload shared" adds a hashing task. This never touches the
 * downloaded data. It is done only after "Completing" has lasted [stuckMs]; hashing and moving
 * a test file takes well under a second.
 */
class AmuleCompletionNudge(
    private val incoming: File,
    private val amulecmd: (String) -> String,
    private val stuckMs: Long = 20_000,
) {
    private var since = 0L
    private var lastLook = 0L

    /** Nudges done, for the test reports. */
    var nudges = 0
        private set

    /** Called often (at most one "show dl" every 5 s); true when it nudged aMule. */
    fun check(now: Long = System.currentTimeMillis()): Boolean {
        if (now - lastLook < 5_000) return false
        lastLook = now
        if (!amulecmd("show dl").contains("Completing")) { since = 0; return false }
        if (since == 0L) { since = now; return false }
        if (now - since < stuckMs || nudges >= MAX_NUDGES) return false
        nudges++
        since = now
        File(incoming, "reveil-ordonnanceur-$nudges.txt").writeText("réveil $nudges de l'ordonnanceur d'aMule\n".repeat(64))
        amulecmd("reload shared")
        println("aMule bloqué sur « Completing » (course de son ordonnanceur de tâches) : réveil $nudges")
        return true
    }

    private companion object {
        const val MAX_NUDGES = 5
    }
}
