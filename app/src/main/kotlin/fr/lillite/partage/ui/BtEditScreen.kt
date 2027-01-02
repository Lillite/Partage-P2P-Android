package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.CreateRules
import fr.lillite.partage.bittorrent.TorrentCreator
import fr.lillite.partage.core.TorrentEditor
import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.files.openToReplace
import fr.lillite.partage.security.findActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Route of the page (LF-6): BitTorrent › Outils. */
internal const val BT_EDIT_PAGE = "bt-edit"

/** The file open on the page, as long as the page is: too big for the saved state. */
internal class OpenedTorrent : androidx.lifecycle.ViewModel() {
    val bytes = mutableStateOf<ByteArray?>(null)
}

/** LF-6, LF-7 page: a .torrent of the phone, opened then saved under a new name. */
@Composable
fun BtEditScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // kept when the screen turns, also while « save under » is open: its answer finds the file again
    val opened: OpenedTorrent = androidx.lifecycle.viewmodel.compose.viewModel()
    var bytes by opened.bytes
    DisposableEffect(Unit) { onDispose { if (ctx.findActivity()?.isChangingConfigurations != true) opened.bytes.value = null } }
    var error by remember { mutableStateOf<String?>(null) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytesAtMost(TorrentFiles.MAX_SIZE) }.also { TorrentEditor.read(it) } }
            }.onSuccess {
                bytes = it
                error = null
            }.onFailure { error = it.message ?: it.javaClass.simpleName }
        }
    }
    Column(Modifier.fillMaxSize().testTag("bt-edit")) {
        Row(Modifier.padding(16.dp)) {
            Button({ open.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*")) }) { Text(stringResource(R.string.lf_editer_ouvrir)) }
        }
        error?.let { Text(stringResource(R.string.lf_erreur, it), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
        bytes?.let { TorrentEditorForm(vm, it, null) }
    }
}

/** LF-6: the .torrent of a torrent of the list, edited from its detail. */
@Composable
fun TorrentEditDialog(vm: MainViewModel, id: String, onClose: () -> Unit) {
    var bytes by remember(id) { mutableStateOf<ByteArray?>(null) }
    var none by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        val b = withContext(Dispatchers.IO) { vm.bt.exportTorrent(id) }
        bytes = b
        none = b == null
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.lf_retour)) }
                    Text(stringResource(R.string.lf_editer_titre), style = MaterialTheme.typography.titleMedium)
                }
                bytes?.let { TorrentEditorForm(vm, it, id) }
                // a magnet whose file list has not come yet has no .torrent to edit
                if (none) Text(stringResource(R.string.lf_editer_sans_fichier), Modifier.padding(16.dp).testTag("editeur-sans-fichier"))
            }
        }
    }
}

@Composable
private fun TorrentEditorForm(vm: MainViewModel, original: ByteArray, id: String?) {
    val p = rememberParsed(original)
    when {
        p == null -> androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())

        p.isFailure -> Text(
            stringResource(R.string.lf_erreur, p.exceptionOrNull()?.message ?: ""),
            Modifier.padding(16.dp).testTag("editeur-erreur"),
            color = MaterialTheme.colorScheme.error,
        )

        else -> p.getOrThrow().let { (fields, name) ->
            // the answer of « save under » too is for this torrent only
            key(id ?: original.contentHashCode()) { EditorFields(vm, original, id, fields, name) }
        }
    }
}

/** The fields and the name of [original], null until read: once, off the main thread (a .torrent can weigh 10 MB). */
@Composable
internal fun rememberParsed(original: ByteArray): Result<Pair<TorrentEditor.Fields, String>>? =
    // the key: another file starts from nothing, never from the fields of the one before
    key(original.contentHashCode()) {
        androidx.compose.runtime.produceState<Result<Pair<TorrentEditor.Fields, String>>?>(null) {
            value = withContext(Dispatchers.Default) { runCatching { TorrentEditor.read(original) to TorrentFiles.inspect(original).name } }
        }.value
    }

/** What is typed in the form, field by field. */
internal class EditedFields(
    val trackers: MutableState<String>,
    val seeds: MutableState<String>,
    val nodes: MutableState<String>,
    val comment: MutableState<String>,
    val creator: MutableState<String>,
    val keepDate: MutableState<Boolean>,
    val private: MutableState<Boolean>,
    val source: MutableState<String>,
    val addressesLost: MutableState<Boolean>,
)

/**
 * The fields of the torrent [original], filled from [first] and kept when the screen turns. One of the list is known by
 * its [id]: its own file changes once trackers are applied.
 */
@Composable
internal fun rememberEditedFields(original: ByteArray, first: TorrentEditor.Fields, id: String? = null): EditedFields =
    // the key, not an input of rememberSaveable: an input is not looked at when a saved value comes back
    key(id ?: original.contentHashCode()) {
        // the app ended by the system meanwhile: nothing is saved before the addresses are checked
        val lost = rememberSaveable { mutableStateOf(false) }
        EditedFields(
            trackers = rememberTypedAddress(first.tiers.joinToString("\n\n") { it.joinToString("\n") }) { lost.value = true },
            seeds = rememberTypedAddress(first.webSeeds.joinToString("\n")) { lost.value = true },
            nodes = rememberSaveable { mutableStateOf(first.nodes.joinToString("\n")) },
            comment = rememberSaveable { mutableStateOf(first.comment) },
            creator = rememberSaveable { mutableStateOf(first.createdBy) },
            keepDate = rememberSaveable { mutableStateOf(first.creationDate != null) },
            private = rememberSaveable { mutableStateOf(first.isPrivate) },
            source = rememberSaveable { mutableStateOf(first.source) },
            addressesLost = lost,
        )
    }

@Composable
private fun EditorFields(vm: MainViewModel, original: ByteArray, id: String?, first: TorrentEditor.Fields, name: String) {
    val ctx = LocalContext.current
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    val edited = rememberEditedFields(original, first, id)
    var trackers by edited.trackers
    var seeds by edited.seeds
    var nodes by edited.nodes
    var comment by edited.comment
    var creator by edited.creator
    var keepDate by edited.keepDate
    var private by edited.private
    var source by edited.source
    var addressesLost by edited.addressesLost
    var done by remember { mutableStateOf<String?>(null) }
    val tiers = TorrentCreator.tiers(trackers)
    val fields = TorrentEditor.Fields(
        tiers = tiers, webSeeds = seeds.lines().map { it.trim() }.filter { it.isNotEmpty() }, nodes = nodes.lines().filter { it.isNotBlank() },
        comment = comment, createdBy = creator, creationDate = first.creationDate.takeIf { keepDate },
        isPrivate = private, source = source,
    )
    val changesIdentity = private != first.isPrivate || source.trim() != first.source
    val refused = CreateRules.invalidTrackers(trackers) + CreateRules.invalidWebSeeds(seeds) + CreateRules.invalidNodes(nodes)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-bittorrent")) { uri ->
        // the addresses typed were lost while the system window was open: asked for again once they are checked
        if (uri == null || addressesLost) return@rememberLauncherForActivityResult
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openToReplace(uri)!!.use { it.write(TorrentEditor.apply(original, fields).bytes) } }
            }.onSuccess { done = res.getString(R.string.lf_editer_enregistre) }.onFailure { done = res.getString(R.string.lf_erreur, it.message ?: "") }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("editeur-torrent"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(name, style = MaterialTheme.typography.titleSmall)
        if (addressesLost) AddressesToCheck { addressesLost = false }
        OutlinedTextField(trackers, { trackers = it }, Modifier.fillMaxWidth().testTag("editeur-trackers"), label = { Text(stringResource(R.string.lf_editer_trackers)) }, minLines = 3)
        OutlinedTextField(seeds, { seeds = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.lf_editer_graines)) }, minLines = 2)
        if (!private) OutlinedTextField(nodes, { nodes = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.lf_editer_noeuds)) }, minLines = 2)
        OutlinedTextField(comment, { comment = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.lf_editer_commentaire)) })
        OutlinedTextField(creator, { creator = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.lf_editer_createur)) })
        SwitchLine(stringResource(R.string.lf_editer_date), keepDate) { keepDate = it }
        SwitchLine(stringResource(R.string.lf_editer_prive), private, Modifier.testTag("editeur-prive")) { private = it }
        OutlinedTextField(source, { source = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.lf_editer_source)) })
        if (refused.isNotEmpty()) Text(stringResource(R.string.lf_editer_invalides, refused.joinToString(", ")), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Text(
            stringResource(if (changesIdentity) R.string.lf_editer_identite else R.string.lf_editer_meme),
            Modifier.testTag("editeur-identite"),
            color = if (changesIdentity) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ save.launch(TorrentFiles.fileNameFor(name)) }, enabled = !addressesLost) { Text(stringResource(R.string.lf_editer_enregistrer)) }
            if (id != null && !changesIdentity) {
                OutlinedButton({
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { vm.bt.replaceTrackers(id, tiers) }
                        done = res.getString(if (ok) R.string.lf_editer_applique else R.string.lf_editer_absent)
                    }
                }, enabled = !addressesLost) { Text(stringResource(R.string.lf_editer_appliquer)) }
            }
        }
        done?.let { Text(it) }
    }
}

@Composable
private fun SwitchLine(text: String, checked: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    // the whole line switches, as TalkBack reads it: one control
    Row(
        modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f))
        Switch(checked, null)
    }
}

/** At most [max] bytes (InputStream.readNBytes needs Android 13). */
internal fun java.io.InputStream.readBytesAtMost(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (true) {
        val n = read(buf)
        if (n < 0) break
        if (out.size() + n > max) throw IllegalArgumentException(fr.lillite.partage.core.i18n.Texts.get("bt.import.fileTooBig", max / (1024 * 1024)))
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
