package fr.lillite.partage.ui

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import fr.lillite.partage.LaunchPermissions
import fr.lillite.partage.LocalNetwork
import fr.lillite.partage.MainViewModel

/** AL-3: asks Android for one permission at a time, and knows the ones it will not ask for again. */
internal class PermissionAsker(val blocked: List<String>, val request: (String) -> Unit)

@Composable
internal fun rememberAsker(vm: MainViewModel): PermissionAsker {
    val ctx = LocalContext.current
    var blocked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var silent by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var asked by rememberSaveable { mutableStateOf("") }
    var before by rememberSaveable { mutableStateOf(false) }
    fun rationale(p: String) = (ctx as? Activity)?.shouldShowRequestPermissionRationale(p) == true
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val after = rationale(asked)
        if (ok) {
            if (asked == LocalNetwork.PERMISSION) vm.onLocalNetworkGranted()
            vm.refreshFolders()
        } else if (LaunchPermissions.blocked(before, after, asked in silent)) {
            blocked = (blocked + asked).distinct()
        } else if (!after) {
            silent = silent + asked
        }
        // a real answer is not asked again when the assistant closes; a window closed without one may be
        if (ok || after || asked in blocked) vm.permissionsAnswered += asked
    }
    return PermissionAsker(blocked) { p ->
        if (p in blocked) runCatching { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, ("package:" + ctx.packageName).toUri())) }
        else {
            asked = p
            before = rationale(p)
            ask.launch(p)
        }
    }
}
