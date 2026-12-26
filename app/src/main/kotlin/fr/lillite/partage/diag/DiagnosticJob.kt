package fr.lillite.partage.diag

import fr.lillite.partage.PartageApp
import fr.lillite.partage.core.DiagnosticFile.Part
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The diagnostic file being made, kept by the app and not by the page (JD-33): leaving the page,
 * turning the phone or opening another screen no longer drops a journal of several days half
 * cleaned. The page shows where it is and picks up the file when it comes back. A new request
 * replaces the one under way.
 */
object DiagnosticJob {
    /**
     * Where the file is: [part] being written, [done] / [total] bytes of the journal read. [ready]
     * and [error] wait for the page to take them ([taken]), once.
     */
    data class State(
        val choice: DiagnosticExport.Choice? = null,
        val running: Boolean = false,
        val part: Part? = null,
        val done: Long = 0,
        val total: Long = 0,
        val ready: DiagnosticExport.Ready? = null,
        val error: Throwable? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null

    /** The progress shown at most this often: the page is not drawn again for every batch of lines. */
    private const val PROGRESS_MS = 200L

    /**
     * Makes the file of [c] off the main thread, in the app's own scope. A file under way is
     * stopped first, and this one starts only once that one has stopped.
     */
    @Synchronized fun start(app: PartageApp, c: DiagnosticExport.Choice) {
        val previous = job
        previous?.cancel()
        val mine = State(choice = c, running = true)
        _state.value = mine
        job = app.io.launch {
            previous?.join()
            val ctx = coroutineContext
            fun ours(s: State) = s.choice === c
            var shown = 0L
            val r = runCatching {
                DiagnosticExport(app).prepare(
                    c,
                    part = { p -> _state.update { if (ours(it)) it.copy(part = p) else it } },
                    progress = { done, total ->
                        val now = System.nanoTime()
                        if (done >= total || now - shown >= PROGRESS_MS * 1_000_000) {
                            shown = now
                            _state.update { if (ours(it)) it.copy(done = minOf(done, total), total = total) else it }
                        }
                    },
                    stop = { !ctx.isActive },
                )
            }
            if (ctx.isActive) _state.update { if (ours(it)) it.copy(running = false, ready = r.getOrNull(), error = r.exceptionOrNull()) else it }
        }
    }

    /** The page took the file or the error of [c]: it is not offered again on a later visit. */
    fun taken(c: DiagnosticExport.Choice?) {
        _state.update { if (it.choice === c && !it.running) State() else it }
    }
}
