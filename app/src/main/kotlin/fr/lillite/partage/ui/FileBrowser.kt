package fr.lillite.partage.ui

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.edit
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.automation.Backups
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.files.RemovablePath
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A place shown on the browser's home: phone storage, memory cards, Download. */
data class StoragePlace(val label: String, val dir: File, val removable: Boolean = false)

/** Folders of shared storage, as real paths: libtorrent and eMule read and write files by path. */
object Folders {
    /** The phone's public Download folder (the default destination). */
    fun downloads(): File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    fun places(context: Context): List<StoragePlace> = buildList {
        add(StoragePlace(appText(R.string.ui_filebrowser_telechargements_download), downloads()))
        add(StoragePlace(appText(R.string.ui_filebrowser_memoire_telephone), Environment.getExternalStorageDirectory()))
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                context.getSystemService(StorageManager::class.java).storageVolumes
                    .filter { !it.isPrimary && it.state == Environment.MEDIA_MOUNTED }
                    .forEach { v -> v.directory?.let { add(StoragePlace(v.getDescription(context), it, removable = true)) } }
            }
        }
        // LC-21: the app's own folder on each memory card or USB key, writable on every Android version
        runCatching {
            context.getExternalFilesDirs(null).drop(1).filterNotNull()
                .filter { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }
                .forEachIndexed { i, dir -> add(StoragePlace(appText(R.string.ui_filebrowser_carte_memoire_cle, i + 1), dir, removable = true)) }
        }
        add(StoragePlace(appText(R.string.ui_filebrowser_videos), Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)))
        add(StoragePlace(appText(R.string.ui_filebrowser_musique), Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)))
        add(StoragePlace(appText(R.string.ui_filebrowser_documents), Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)))
    }.distinctBy { it.dir.absolutePath }.also { l ->
        val seen = names + l.filter { it.removable }.associate { it.dir.absolutePath to it.label }
        if (seen != names) names = seen
    }

    /** The cards and keys seen, by path: how Android names them, also once taken out. */
    private var names by mutableStateOf(emptyMap<String, String>())

    /** BU-78: « Carte SD › Films » rather than « /storage/1A2B-3C4D/Films »; null for a folder of the phone. */
    fun onCard(path: String): String? {
        val p = RemovablePath.of(path) ?: return null
        val name = names[p.root] ?: appText(R.string.carte_ou_cle, p.volume)
        return (listOf(name) + p.inside.split('/').filter { it.isNotEmpty() }).joinToString(" › ")
    }

    /** The storage root [f] belongs to (where "parent folder" stops). */
    fun rootOf(places: List<StoragePlace>, f: File): File? {
        val p = f.absolutePath
        return places.map { it.dir }.filter { p == it.absolutePath || p.startsWith(it.absolutePath + "/") }
            .minByOrNull { it.absolutePath.length }
            ?.let { r -> if (r == downloads() || r.parentFile == Environment.getExternalStorageDirectory()) Environment.getExternalStorageDirectory() else r }
    }

    /** Whether files can really be created in [dir] (Android may list a folder it does not let us write to). */
    fun writable(dir: File): Boolean = runCatching {
        dir.mkdirs()
        val probe = File(dir, ".partage-p2p-${System.nanoTime()}")
        probe.createNewFile().also { probe.delete() }
    }.getOrDefault(false)

    /** A folder name Android accepts. */
    fun validName(name: String): Boolean {
        val n = name.trim()
        return n.isNotEmpty() && n != "." && n != ".." && n.length <= 255 && n.none { it in "/\\:*?\"<>|" || it.code < 32 }
    }
}

/** BU-78: the USB keys Android keeps for the apps with access to all files. */
internal object UsbKeys {
    private const val RESTARTED = "cle-redemarre"
    private fun memory(context: Context) = context.getSharedPreferences("dossiers", Context.MODE_PRIVATE)

    /** A USB key that Android does not let this app read. */
    fun closed(place: StoragePlace): Boolean = place.removable && Build.VERSION.SDK_INT >= 30 && hasAllFilesAccess() && !place.dir.canRead()

    /** Of a key [closed]: Android opens it from the next start of the app, when the permission came after this one. Asked once: no help, no second time. */
    fun restartHelps(context: Context, place: StoragePlace): Boolean {
        if (!place.dir.path.startsWith("/mnt/media_rw/")) return false
        return !readsKeys() && !memory(context).getBoolean(RESTARTED, false)
    }

    private fun readsKeys() = RemovablePath.readable(runCatching { File("/proc/self/status").readLines() }.getOrDefault(emptyList()))

    /** At each start: once the keys are open to the app, a later restart may be proposed again. */
    fun noteKeys(context: Context) {
        if (readsKeys()) memory(context).edit { remove(RESTARTED) }
    }

    fun restarting(context: Context) = memory(context).edit { putBoolean(RESTARTED, true) }
}

/**
 * Field that shows a folder and opens the browser to change it; [path] empty means [emptyLabel]
 * (the default folder) when given. Typing a path stays possible inside the browser.
 */
@Composable
fun FolderField(
    vm: MainViewModel,
    label: String,
    path: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    emptyLabel: String? = null,
    defaultPath: String? = null,
) {
    var open by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    // the name of a card is known once Android listed it
    LaunchedEffect(path) { if (RemovablePath.of(path) != null) withContext(Dispatchers.IO) { Folders.places(ctx) } }
    OutlinedCard(modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { open = true }) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium)
                Text(
                    if (path.isBlank()) emptyLabel ?: appText(R.string.ui_filebrowser_aucun_dossier_choisi) else displayPath(path),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (path.isNotBlank() && emptyLabel != null) TextButton({ onChange("") }) { Text(appText(R.string.ui_filebrowser_defaut)) }
            TextButton({ open = true }) { Text(appText(R.string.ui_filebrowser_changer)) }
        }
    }
    if (open) {
        FolderBrowserDialog(
            vm = vm,
            title = label,
            start = path.ifBlank { defaultPath.orEmpty() },
            close = { open = false },
            pick = { onChange(it.absolutePath); open = false },
        )
    }
}

/**
 * Field for a sub-folder of [root] (eMule categories, for example), kept as a relative path;
 * empty means [emptyLabel].
 */
@Composable
fun SubFolderField(vm: MainViewModel, label: String, folder: String, onChange: (String) -> Unit, root: File, emptyLabel: String) {
    var open by remember { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { open = true }) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium)
                Text(
                    if (folder.isBlank()) emptyLabel else root.name + " › " + folder.trim('/').replace("/", " › "),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (folder.isNotBlank()) TextButton({ onChange("") }) { Text(appText(R.string.ui_searchextras_retirer)) }
            TextButton({ open = true }) { Text(appText(R.string.ui_filebrowser_changer)) }
        }
    }
    if (open) {
        SubFolderDialog(vm, label, folder, root, close = { open = false }) { onChange(it); open = false }
    }
}

/** Browser confined to [root]; gives back the chosen folder relative to it ("" for [root] itself). */
@Composable
fun SubFolderDialog(vm: MainViewModel, title: String, folder: String, root: File, close: () -> Unit, pick: (String) -> Unit) {
    FolderBrowserDialog(vm, title, File(root, folder).absolutePath, close = close, within = root) { f ->
        pick(f.absolutePath.removePrefix(root.absolutePath).trim('/'))
    }
}

internal fun inside(f: File, root: File): Boolean =
    f.absolutePath == root.absolutePath || f.absolutePath.startsWith(root.absolutePath + "/")

/** "/storage/emulated/0/Download/Films" → "Téléphone › Download › Films". */
fun displayPath(path: String): String {
    val primary = Environment.getExternalStorageDirectory().absolutePath
    return when {
        path == primary -> appText(R.string.ui_filebrowser_telephone)
        path.startsWith("$primary/") -> appText(R.string.ui_filebrowser_telephone2) + path.removePrefix("$primary/").replace("/", " › ")
        else -> Folders.onCard(path) ?: path
    }
}

/**
 * Full-screen file browser: storage places, favourites and recent folders, path bar, new folder,
 * typed path as a last resort. [pickFiles]: files are listed and a tap on one picks it (folders
 * can still be chosen with the button). [needWrite]: the chosen folder must accept new files.
 */
@Composable
fun FolderBrowserDialog(
    vm: MainViewModel,
    title: String,
    start: String?,
    close: () -> Unit,
    pickFiles: Boolean = false,
    needWrite: Boolean = !pickFiles,
    /** Browsing stays inside this folder (sub-folders of the eMule folder, for example). */
    within: File? = null,
    pick: (File) -> Unit,
) {
    val ctx = LocalContext.current
    val prefs by vm.settings.collectAsState()
    var places by remember { mutableStateOf(Folders.places(ctx)) }
    var closed by remember { mutableStateOf(emptyList<StoragePlace>()) }
    var restartHelps by remember { mutableStateOf(false) }
    // the folder chosen before is on a card that is out
    val away = remember { within == null && start != null && RemovablePath.of(start)?.let { !File(it.root).exists() } == true && Folders.rootOf(places, File(start)) == null }
    var dir by remember {
        mutableStateOf(
            start?.takeIf { it.isNotBlank() && !away }?.let { s ->
                // never above the card itself: what is there is not a folder to choose
                val card = RemovablePath.of(s)?.root
                generateSequence(File(s)) { f -> f.parentFile?.takeIf { card == null || it.path.startsWith(card) } }.firstOrNull { it.isDirectory }
            }
                ?.takeIf { within == null || inside(it, within) }
                ?: within?.also { runCatching { it.mkdirs() } },
        )
    }
    fun rootOf(f: File): File? = within ?: Folders.rootOf(places, f)
    var refresh by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf<List<File>?>(null) }
    var newFolder by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(if (away) appText(R.string.carte_retiree) else null) }

    // BU-78: a card or a key put in or taken out while this window is open
    WhileVisible(Unit) {
        while (within == null) {
            val now = withContext(Dispatchers.IO) { Folders.places(ctx) }
            val shut = withContext(Dispatchers.IO) { now.filter(UsbKeys::closed) }
            restartHelps = withContext(Dispatchers.IO) { shut.any { UsbKeys.restartHelps(ctx, it) } }
            val d = dir
            if (d != null && Folders.rootOf(places, d) != null && Folders.rootOf(now, d) == null) {
                dir = null
                error = appText(R.string.carte_retiree)
            } else if (now.any { it !in places } && error == appText(R.string.carte_retiree)) {
                error = null
            }
            if (d != null && shut.any { inside(d, it.dir) }) dir = null
            places = now
            closed = shut
            delay(PLACES_EVERY_MS)
        }
    }

    LaunchedEffect(dir, refresh, pickFiles) {
        val d = dir
        entries = null
        entries = if (d == null) emptyList() else withContext(Dispatchers.IO) {
            d.listFiles()?.filter { !it.name.startsWith(".") && (pickFiles || it.isDirectory) }
                ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
        }
    }

    fun choose(f: File) {
        if (within != null && !inside(f, within)) {
            error = appText(R.string.ui_filebrowser_choisis_dossier_interieur, within.name)
            return
        }
        if (needWrite && !f.isFile && !Folders.writable(f)) {
            if (RemovablePath.of(f.path) != null && !f.exists()) {
                error = appText(R.string.carte_retiree)
                return
            }
            error = appText(R.string.ui_filebrowser_android_laisse_application) +
                if (hasAllFilesAccess()) appText(R.string.ui_filebrowser_choisis_autre) else appText(R.string.ui_filebrowser_autorise_acces_tous)
            return
        }
        vm.updateUiOnly { s -> s.copy(recentFolders = (listOf(f.absolutePath) + s.recentFolders.filter { it != f.absolutePath }).take(8)) }
        pick(f)
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Icon(Icons.Default.Close, appText(R.string.ui_searchextras_annuler)) }
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    dir?.let { d -> Button({ choose(d) }, Modifier.padding(end = 8.dp)) { Text(appText(R.string.ui_filebrowser_choisir_dossier)) } }
                }
                // path bar: each part opens that folder
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (within == null) TextButton({ dir = null }) { Text(appText(R.string.ui_filebrowser_emplacements)) }
                    dir?.let { d ->
                        val root = rootOf(d)
                        val chain = generateSequence(d) { f -> f.parentFile?.takeIf { root != null && f.absolutePath != root.absolutePath } }.toList().reversed()
                        chain.forEachIndexed { i, f ->
                            if (within == null || i > 0) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp))
                            TextButton({ dir = f }) {
                                Text(if (f.absolutePath == Environment.getExternalStorageDirectory().absolutePath) appText(R.string.ui_filebrowser_telephone) else if (f == root) displayPath(f.path) else f.name.ifEmpty { f.absolutePath })
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    val d = dir
                    if (d != null) {
                        val root = rootOf(d)
                        val atTop = root == null || d.absolutePath == root.absolutePath
                        if (!(atTop && within != null)) TextButton({
                            dir = if (atTop) null else d.parentFile
                        }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null); Spacer(Modifier.width(4.dp)); Text(appText(R.string.ui_filebrowser_parent)) }
                        TextButton({ newFolder = true }) { Icon(Icons.Default.CreateNewFolder, null); Spacer(Modifier.width(4.dp)); Text(appText(R.string.ui_filebrowser_nouveau_dossier)) }
                        val fav = d.absolutePath in prefs.favoriteFolders
                        IconButton({
                            vm.updateUiOnly { s -> s.copy(favoriteFolders = if (fav) s.favoriteFolders - d.absolutePath else s.favoriteFolders + d.absolutePath) }
                        }) { Icon(if (fav) Icons.Default.Star else Icons.Default.StarBorder, if (fav) appText(R.string.ui_filebrowser_retirer_favoris) else appText(R.string.ui_filebrowser_ajouter_favoris)) }
                    }
                    Spacer(Modifier.weight(1f))
                    if (within == null) TextButton({ typing = true }) { Icon(Icons.Default.Edit, null); Spacer(Modifier.width(4.dp)); Text(appText(R.string.ui_filebrowser_saisir)) }
                }
                if (!hasAllFilesAccess()) {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        Text(
                            appText(R.string.ui_filebrowser_acces_limite_android),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        AllFilesAccessButton()
                    }
                }
                if (dir == null) CardNotes(places, closed, restartHelps)
                error?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                HorizontalDivider()
                LazyColumn(Modifier.fillMaxSize()) {
                    if (dir == null) {
                        items(places, key = { "p" + it.dir.absolutePath }) { p ->
                            val icon = if (p.removable) Icons.Default.SdCard else if (p.dir == Folders.downloads()) Icons.Default.Download else Icons.Default.PhoneAndroid
                            PlaceRow(icon, p.label, if (p.removable) p.dir.path else displayPath(p.dir.absolutePath)) {
                                if (p !in closed) { error = null; dir = p.dir }
                            }
                        }
                        val favs = prefs.favoriteFolders.filter { File(it).isDirectory }
                        if (favs.isNotEmpty()) {
                            item { Section(appText(R.string.ui_filebrowser_favoris)) }
                            items(favs, key = { "f$it" }) { f -> PlaceRow(Icons.Default.Star, File(f).name, displayPath(f)) { error = null; dir = File(f) } }
                        }
                        val recents = prefs.recentFolders.filter { File(it).isDirectory && it !in favs }
                        if (recents.isNotEmpty()) {
                            item { Section(appText(R.string.ui_filebrowser_recents)) }
                            items(recents, key = { "r$it" }) { f -> PlaceRow(Icons.Default.History, File(f).name, displayPath(f)) { error = null; dir = File(f) } }
                        }
                    } else {
                        val list = entries
                        when {
                            list == null -> item { Text(appText(R.string.ui_filebrowser_lecture_dossier), Modifier.padding(16.dp)) }
                            list.isEmpty() -> item {
                                Text(
                                    if (pickFiles) appText(R.string.ui_filebrowser_dossier_vide) else appText(R.string.ui_filebrowser_aucun_sous_dossier),
                                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            else -> items(list, key = { it.absolutePath }) { f ->
                                Row(
                                    Modifier.fillMaxWidth().clickable { error = null; if (f.isDirectory) dir = f else choose(f) }.padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        if (f.isDirectory) Icons.Default.Folder else Icons.Default.Description, null,
                                        tint = if (f.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(f.name, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (!f.isDirectory) Text(Format.size(f.length()), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (newFolder) {
        var name by remember { mutableStateOf("") }
        var fail by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { newFolder = false },
            title = { Text(appText(R.string.ui_filebrowser_nouveau_dossier)) },
            text = {
                Column {
                    OutlinedTextField(name, { name = it; fail = null }, label = { Text(appText(R.string.ui_filebrowser_nom_dossier)) }, singleLine = true, isError = fail != null)
                    fail?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton({
                    val d = dir ?: return@TextButton
                    val f = File(d, name.trim())
                    when {
                        f.isDirectory -> { dir = f; newFolder = false }
                        f.exists() -> fail = appText(R.string.ui_filebrowser_fichier_porte_deja)
                        f.mkdirs() -> { dir = f; newFolder = false }
                        else -> fail = appText(R.string.ui_filebrowser_android_refuse_creer) + if (hasAllFilesAccess()) "" else appText(R.string.ui_filebrowser_autorise_acces_tous2)
                    }
                    refresh++
                }, enabled = Folders.validName(name)) { Text(appText(R.string.ui_filebrowser_creer_ouvrir)) }
            },
            dismissButton = { TextButton({ newFolder = false }) { Text(appText(R.string.ui_searchextras_annuler)) } },
        )
    }

    if (typing) {
        var text by remember { mutableStateOf(dir?.absolutePath ?: Folders.downloads().absolutePath) }
        AlertDialog(
            onDismissRequest = { typing = false },
            title = { Text(appText(R.string.ui_filebrowser_saisir_chemin)) },
            text = { OutlinedTextField(text, { text = it }, label = { Text(appText(R.string.ui_filebrowser_chemin_complet)) }, textStyle = TextStyle(fontFamily = FontFamily.Monospace)) },
            confirmButton = {
                TextButton({
                    val f = File(text.trim())
                    typing = false
                    when {
                        f.isDirectory -> { error = null; dir = f }
                        pickFiles && f.isFile -> choose(f)
                        f.mkdirs() -> { error = null; dir = f }
                        else -> error = appText(R.string.ui_filebrowser_dossier_existe_peut)
                    }
                }, enabled = text.trim().startsWith("/")) { Text(appText(R.string.ui_messaging_ouvrir)) }
            },
            dismissButton = { TextButton({ typing = false }) { Text(appText(R.string.ui_searchextras_annuler)) } },
        )
    }
}

private const val PLACES_EVERY_MS = 2_000L

/** BU-78: why a card or a key shown here cannot be used as it is, and what to do. */
@Composable
internal fun CardNotes(places: List<StoragePlace>, closed: List<StoragePlace>, restartHelps: Boolean, sdk: Int = Build.VERSION.SDK_INT) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(Modifier.padding(horizontal = 16.dp)) {
        if (sdk < 30 && places.any { it.removable }) Text(appText(R.string.carte_ancien_android), style = MaterialTheme.typography.bodySmall)
        if (closed.isEmpty()) return@Column
        val which = closed.joinToString { it.label }
        Text(appText(if (restartHelps) R.string.carte_redemarrer else R.string.carte_fermee, which), style = MaterialTheme.typography.bodySmall)
        if (restartHelps) {
            TextButton({
                UsbKeys.restarting(ctx)
                scope.launch(Dispatchers.IO) { Backups.restart(ctx.applicationContext) }
            }) { Text(appText(R.string.carte_redemarrer_bouton)) }
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(text, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun PlaceRow(icon: ImageVector, label: String, detail: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
