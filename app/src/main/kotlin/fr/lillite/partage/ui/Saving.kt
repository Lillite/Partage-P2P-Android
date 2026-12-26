package fr.lillite.partage.ui

import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Journal
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * [work] off the main thread. When it fails (phone full, Android's key store unavailable), the
 * failure goes to the log and to [tell], and the result is null: an exception left in a screen's
 * coroutine would close the whole app.
 */
internal suspend fun <T : Any> attempt(tell: (Throwable) -> Unit, work: () -> T): T? = withContext(Dispatchers.IO) {
    runCatching(work).onFailure {
        if (it is CancellationException) throw it
        Journal.w("Réglages", "Enregistrement impossible", it)
        tell(it)
    }.getOrNull()
}

/** [attempt] whose failure shows in the app's message bar; null then. */
internal suspend fun <T : Any> MainViewModel.saving(work: () -> T): T? =
    attempt({ say(appText(R.string.zf_mvm_echec2) + (it.message ?: appText(R.string.zf_mvm_erreur))) }, work)
