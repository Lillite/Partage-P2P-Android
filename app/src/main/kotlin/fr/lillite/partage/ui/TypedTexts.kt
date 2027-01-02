package fr.lillite.partage.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import fr.lillite.partage.R
import java.util.UUID

/** Addresses being typed: in memory only, unlike rememberSaveable, whose state the system writes outside the app. */
internal class TypedTexts : ViewModel() {
    /** One typed back as it was counts as typed: what it starts from may change meanwhile (trackers applied). */
    private class Typed(private val text: MutableState<String>) : MutableState<String> {
        var touched = false
            private set
        override var value: String
            get() = text.value
            set(v) {
                if (v != text.value) touched = true
                text.value = v
            }

        override fun component1(): String = value

        override fun component2(): (String) -> Unit = { value = it }
    }

    private val texts = HashMap<String, Typed>()

    fun of(token: String, initial: String): MutableState<String> = texts.getOrPut(token) { Typed(mutableStateOf(initial)) }

    /** What goes in the saved state: the token, and whether something was typed there. */
    fun saved(token: String): String = (if (texts[token]?.touched == true) TYPED else "") + token

    /** True when something was typed for this saved state and is no longer here: the app itself was ended meanwhile. */
    fun lost(saved: String): Boolean = saved.startsWith(TYPED) && saved.removePrefix(TYPED) !in texts

    companion object {
        const val TYPED = "+"
    }
}

/**
 * An address being typed: kept as long as rememberSaveable would, the screen turned
 * or the list scrolled, but only a token without meaning is in the saved state. The app ended meanwhile, it is
 * [initial] again and [onLost] is told: a page where another address would be used in silence says so.
 */
@Composable
internal fun rememberTypedAddress(initial: String = "", onLost: () -> Unit = {}): MutableState<String> {
    val kept: TypedTexts = androidx.lifecycle.viewmodel.compose.viewModel()
    val saved = rememberSaveable(saver = Saver({ kept.saved(it.removePrefix(TypedTexts.TYPED)) }, { it })) { UUID.randomUUID().toString() }
    return remember(saved) {
        if (kept.lost(saved)) onLost()
        kept.of(saved.removePrefix(TypedTexts.TYPED), initial)
    }
}

/** Asks to check the addresses typed on a page before the app was ended by the system; nothing is written until then. */
@Composable
internal fun AddressesToCheck(onChecked: () -> Unit) {
    Text(stringResource(R.string.sv_adresses_a_verifier), color = MaterialTheme.colorScheme.error)
    TextButton(onChecked) { Text(stringResource(R.string.sv_adresses_verifiees)) }
}
