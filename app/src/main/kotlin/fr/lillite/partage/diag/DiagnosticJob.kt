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
    /** Where the file is: [part] being written, [done] / [total] bytes of the journal read. */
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

    /** Makes the file of [c] off the main thread, in the app's own scope. */
    @Synchronized fun start(app: PartageApp, c: DiagnosticExport.Choice) {
        job?.cancel()
        _state.value = State(choice = c, running = true)
        job = app.io.launch {
            val ctx = coroutineContext
            fun mine(s: State) = s.choice === c
            val r = runCatching {
                DiagnosticExport(app).prepare(
                    c,
                    part = { p -> _state.update { if (mine(it)) it.copy(part = p) else it } },
                    progress = { done, total -> _state.update { if (mine(it)) it.copy(done = done, total = total) else it } },
                    stop = { !ctx.isActive },
                )
            }
            if (ctx.isActive) _state.update { if (mine(it)) it.copy(running = false, ready = r.getOrNull(), error = r.exceptionOrNull()) else it }
        }
    }
}
