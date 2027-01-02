package fr.lillite.partage.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.ViewModel
import java.util.UUID

/** Texts being typed that may hold a key: in memory only, unlike rememberSaveable, whose state the system writes outside the app. */
internal class TypedTexts : ViewModel() {
    private val texts = HashMap<String, MutableState<String>>()

    fun of(token: String, initial: String): MutableState<String> = texts.getOrPut(token) { mutableStateOf(initial) }

    /** True for a token of the saved state with nothing here: the app itself was ended meanwhile, what was typed is lost. */
    fun lost(token: String, restored: Boolean): Boolean = restored && token !in texts
}

/**
 * An address being typed (a tracker's may hold a passkey): kept as long as rememberSaveable would, the screen turned
 * or the list scrolled, but only a token without meaning is in the saved state. The app ended meanwhile, it is
 * [initial] again and [onLost] is told: a page where another address would be used in silence says so.
 */
@Composable
internal fun rememberTypedAddress(initial: String = "", vararg inputs: Any?, onLost: () -> Unit = {}): MutableState<String> {
    val kept: TypedTexts = androidx.lifecycle.viewmodel.compose.viewModel()
    val made = remember { HashSet<String>() }
    val token = rememberSaveable(*inputs) { UUID.randomUUID().toString().also(made::add) }
    return remember(token) {
        if (kept.lost(token, token !in made)) onLost()
        kept.of(token, initial)
    }
}
