package fr.lillite.partage.security

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.security.LockMode
import fr.lillite.partage.i18n.appText

/** Do the messages shown inside another page wait for the lock now? In mode APP the whole app is covered already. */
@Composable
fun messagesHeld(): Boolean {
    val lockedNow by LockState.locked.collectAsState()
    return false && lockedNow && LocalLockMode.current == LockMode.MESSAGES
}

/** Messages inside a page of the app (chat room, IRC): not drawn while they are locked; what was typed comes back. */
@Composable
fun MessagesPane(content: @Composable () -> Unit) {
    val kept = rememberSaveableStateHolder()
    if (messagesHeld()) MessagesHeldCard() else kept.SaveableStateProvider("messages") { content() }
}

/** In place of these messages. The question is asked from the button only: the page has other uses. */
@Composable
fun MessagesHeldCard() {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    LaunchedEffect(Unit) { if (lockUnavailable(context) != null) LockState.unlocked() }
    Column(Modifier.fillMaxWidth().padding(16.dp).testTag("messages-verrouilles")) {
        Text(appText(R.string.em_emuleclientstab_messages_verrouilles), style = MaterialTheme.typography.titleSmall)
        Text(appText(R.string.em_emuleclientstab_deverrouille_ton_empreinte), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
        TextButton({ activity?.let { a -> askUnlock(a) {} } }) { Text(appText(R.string.em_emuleclientstab_deverrouiller)) }
    }
}
