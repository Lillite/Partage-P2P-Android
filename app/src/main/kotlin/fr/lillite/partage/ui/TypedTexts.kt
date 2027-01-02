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
}

/**
 * An address being typed (a tracker's may hold a passkey): kept as long as rememberSaveable would, the screen turned
 * or the list scrolled, but only a token without meaning is in the saved state.
 */
@Composable
internal fun rememberTypedAddress(initial: String = ""): MutableState<String> {
    val kept: TypedTexts = androidx.lifecycle.viewmodel.compose.viewModel()
    val token = rememberSaveable { UUID.randomUUID().toString() }
    return remember(token) { kept.of(token, initial) }
}
