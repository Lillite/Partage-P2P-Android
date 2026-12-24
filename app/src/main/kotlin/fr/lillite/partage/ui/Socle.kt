package fr.lillite.partage.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import fr.lillite.partage.AddPreset
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.WhatsNew
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** A link found in the clipboard (CF-31): magnet to the add screen, ed2k straight in, with a preset if wanted (CF-35). */
@Composable
fun ClipboardLinkDialog(vm: MainViewModel, link: String, presets: List<AddPreset>) {
    val parsed = remember(link) { fr.lillite.partage.core.Links.parse(link) }
    val label = when (parsed) {
        is fr.lillite.partage.core.ParsedLink.Magnet -> appText(R.string.up_socle_lien_magnet) + (parsed.name ?: "torrent")
        is fr.lillite.partage.core.ParsedLink.Ed2kFile -> appText(R.string.up_socle_lien_emule, parsed.name, Format.size(parsed.size))
        is fr.lillite.partage.core.ParsedLink.Ed2kServer -> appText(R.string.up_socle_serveur, parsed.host, parsed.port)
        is fr.lillite.partage.core.ParsedLink.Ed2kFriend -> appText(R.string.up_socle_ami_emule, parsed.name)
        else -> link.take(120)
    }
    val ed2kFile = parsed is fr.lillite.partage.core.ParsedLink.Ed2kFile
    AlertDialog(
        onDismissRequest = vm::dismissClip,
        title = { Text(appText(R.string.up_socle_lien_copie)) },
        text = {
            Column {
                Text(label, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Text(appText(R.string.up_socle_copie_autre_appli), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
                if (ed2kFile && presets.isNotEmpty()) {
                    Text(appText(R.string.up_socle_prereglage), Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                    presets.forEach { p -> TextButton({ vm.acceptClip(p) }) { Text(p.name) } }
                }
                Text(appText(R.string.up_socle_desactivable_reglages_application), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = { TextButton({ vm.acceptClip(null) }) { Text(appText(R.string.up_socle_ajouter)) } },
        dismissButton = { TextButton(vm::dismissClip) { Text(appText(R.string.up_socle_non_merci)) } },
    )
}

/**
 * What changed since the sections already shown (CF-60): opens by itself after an update, with
 * the installed version. « Toutes les versions » opens the full history (Réglages › Nouveautés).
 */
@Composable
fun WhatsNewDialog(vm: MainViewModel, seen: List<String>) {
    val ctx = LocalContext.current
    val sections = remember(seen) { WhatsNew.read(ctx).filter { it.title !in seen } }
    if (sections.isEmpty()) return
    val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() }
    AlertDialog(
        onDismissRequest = { vm.newsShown(sections.map { it.title }) },
        title = { Text(if (version != null) appText(R.string.up_socle_nouveautes_version, version) else appText(R.string.up_socle_nouveautes)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                sections.forEachIndexed { n, s ->
                    Text(s.shownTitle, Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    s.shownLines.forEach { Text("• $it", Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall) }
                    // OA-75: « Y aller » opens the new function at its place (the window is then seen)
                    fr.lillite.partage.nav.NewsLinks.target(s.title)?.let { target ->
                        TextButton({
                            vm.newsShown(sections.map { it.title })
                            vm.goToTarget(target)
                        }, Modifier.testTag("nouveautes-y-aller-$n")) { Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_y_aller)) }
                    }
                }
            }
        },
        confirmButton = { TextButton({ vm.newsShown(sections.map { it.title }) }) { Text(appText(R.string.up_socle_compris)) } },
        dismissButton = {
            TextButton({ vm.newsShown(sections.map { it.title }); vm.openSettings("news") }) { Text(appText(R.string.up_socle_toutes_versions)) }
        },
    )
}

/** Réglages › Nouveautés: what every version brought, newest first, by day (CF-60). */
@Composable
fun NewsHistoryScreen(fresh: Set<String>) {
    val ctx = LocalContext.current
    val days = remember { WhatsNew.history(WhatsNew.read(ctx)) }
    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        item {
            Text(
                appText(R.string.up_socle_tout_chaque_version),
                Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        days.forEach { d ->
            item(key = "jour-" + (d.date?.toString() ?: "debut")) {
                Text(WhatsNew.label(d.date, fr.lillite.partage.core.i18n.Texts.numbers(), appText(R.string.up_socle_premieres_versions)), Modifier.padding(top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
            }
            d.sections.forEach { s ->
                item(key = "section-" + s.title) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(s.shownTitle, Modifier.weight(1f, fill = false), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                            if (s.title in fresh) Text(appText(R.string.up_socle_nouveau), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                        }
                        s.shownLines.forEach { Text("• $it", Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
    }
}

/**
 * A row that can be swiped sideways (CF-33): past a third of a finger's width it calls [onSwipe];
 * the row slides back in any case. The background says what the gesture does.
 */
@Composable
fun SwipeToToggle(paused: Boolean, onSwipe: () -> Unit, content: @Composable () -> Unit) {
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 96.dp.toPx() }
    Box(Modifier.fillMaxWidth()) {
        if (offset.value != 0f) Row(
            Modifier.matchParentSize().background(MaterialTheme.colorScheme.tertiaryContainer).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (offset.value > 0) androidx.compose.foundation.layout.Arrangement.Start else androidx.compose.foundation.layout.Arrangement.End,
        ) {
            Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, null)
            Text(if (paused) appText(R.string.up_socle_reprendre) else appText(R.string.up_socle_pause), fontWeight = FontWeight.SemiBold)
        }
        Box(
            Modifier.offset { IntOffset(offset.value.roundToInt(), 0) }
                .pointerInput(paused) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            val done = abs(offset.value) >= threshold
                            scope.launch { offset.animateTo(0f) }
                            if (done) onSwipe()
                        },
                        onDragCancel = { scope.launch { offset.animateTo(0f) } },
                    ) { change, amount ->
                        change.consume()
                        scope.launch { offset.snapTo((offset.value + amount).coerceIn(-threshold * 1.5f, threshold * 1.5f)) }
                    }
                },
        ) { content() }
    }
}
