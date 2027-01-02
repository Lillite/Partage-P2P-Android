package fr.lillite.partage.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import fr.lillite.partage.security.findActivity

/** Texts being typed that may hold a key: in memory only, unlike rememberSaveable, whose state the system writes outside the app. */
internal class TypedTexts : ViewModel() {
    private val texts = HashMap<String, MutableState<String>>()

    fun of(key: String): MutableState<String> = texts.getOrPut(key) { mutableStateOf("") }

    fun forget() = texts.clear()
}

/** An address being typed (a tracker's may hold a passkey): kept when the screen turns or scrolls. [key]: one per field. Its page calls [ForgetTypedAddresses]. */
@Composable
internal fun rememberTypedAddress(key: String): MutableState<String> {
    val kept: TypedTexts = androidx.lifecycle.viewmodel.compose.viewModel()
    return remember(key) { kept.of(key) }
}

/** At the top of a page with such fields: what was typed goes when the page is left, not when the screen turns. */
@Composable
internal fun ForgetTypedAddresses() {
    val kept: TypedTexts = androidx.lifecycle.viewmodel.compose.viewModel()
    val ctx = LocalContext.current
    DisposableEffect(Unit) { onDispose { if (ctx.findActivity()?.isChangingConfigurations != true) kept.forget() } }
}
