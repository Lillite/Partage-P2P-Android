package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.index.Ed2kStore
import fr.lillite.partage.ed2k.ServerYields
import fr.lillite.partage.i18n.appPlural
import fr.lillite.partage.i18n.appText

private const val REFRESH_MS = 10_000L
private const val PERCENT = 100
private const val HALF_DAY_MS = 12 * 3_600_000L

/**
 * RS-145: the eMule index (eMule › Outils): its files, what came by the hour and by origin, the room
 * it takes, the most productive words. RS-150: what each server brought the harvest, to choose the
 * servers of RS-149. Read again every 10 s while it is shown.
 */
@Composable
fun Ed2kIndexScreen(vm: MainViewModel, close: () -> Unit) {
    var view by remember { mutableStateOf<Ed2kIndexView?>(null) }
    val servers by vm.ed2kServers.collectAsState()
    val names = remember(servers) { servers.associate { it.id to it.name } }
    WhileVisible {
        while (true) {
            view = vm.ed2kIndexView()
            kotlinx.coroutines.delay(REFRESH_MS)
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().testTag("index-emule")) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.index_emule_page_titre), Modifier.weight(1f).padding(start = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    TextButton(close) { Text(appText(R.string.index_emule_page_fermer)) }
                }
                val v = view
                if (v == null) {
                    Text(appText(R.string.index_emule_page_lecture), Modifier.padding(16.dp))
                } else {
                    // a list of several hundred servers: only the rows on screen are drawn
                    LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                        item { IndexFigures(v) }
                        v.languages?.let { l -> item { IndexLanguages(l) } }
                        item { Section(appText(R.string.index_emule_page_serveurs)) }
                        if (v.servers.isEmpty()) item { Text(appText(R.string.index_emule_page_serveurs_aucun), style = MaterialTheme.typography.bodySmall) }
                        items(v.servers, key = { it.server }) { r -> ServerLine(r, names[r.server]) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun IndexFigures(v: Ed2kIndexView) {
    val s = v.stats
    if (s == null) {
        Text(appText(R.string.index_emule_page_pas_sur_disque), style = MaterialTheme.typography.bodyMedium)
        return
    }
    Text(appText(R.string.index_emule_page_fichiers, num(s.files), num(s.capacity)), style = MaterialTheme.typography.bodyMedium)
    Text(appText(R.string.index_emule_page_place, Format.size(s.bytes)), style = MaterialTheme.typography.bodySmall)
    Text(originLine(s.byOrigin), style = MaterialTheme.typography.bodySmall)
    Section(appText(R.string.index_emule_page_arrivees))
    Text(appText(R.string.index_emule_page_arrivees_resume, num(s.lastHour), num(s.lastDay)), style = MaterialTheme.typography.bodyMedium)
    s.hourTotals.take(INDEX_EMULE_HOURS_SHOWN).forEachIndexed { h, total ->
        val line = if (h == 0) appText(R.string.index_emule_page_heure_derniere, num(total), originLine(s.perHour[h])) else appText(R.string.index_emule_page_heure, h, h + 1, num(total), originLine(s.perHour[h]))
        Text(line, style = MaterialTheme.typography.bodySmall)
    }
    Section(appText(R.string.index_emule_page_mots))
    if (v.words.isEmpty()) Text(appText(R.string.index_emule_page_mots_aucun), style = MaterialTheme.typography.bodySmall)
    v.words.forEach { (w, y) -> Text(appText(R.string.index_emule_page_mot, w, "%.1f".format(y)), style = MaterialTheme.typography.bodySmall) }
}

/** RS-170: the part of each language in the index (the files first seen last) and in the last day. */
@Composable
private fun IndexLanguages(l: fr.lillite.partage.ed2k.Ed2kLanguages) {
    Section(appText(R.string.index_emule_page_langues))
    Text(appText(R.string.index_emule_page_langues_index, num(l.indexRead)), style = MaterialTheme.typography.bodyMedium)
    Text(languageLine(l.index, l.indexRead, appText(R.string.index_emule_page_langue_aucune), appText(R.string.index_emule_page_langues_autres)), style = MaterialTheme.typography.bodySmall)
    Text(appText(R.string.index_emule_page_langues_jour, num(l.dayRead)), style = MaterialTheme.typography.bodyMedium)
    Text(languageLine(l.day, l.dayRead, appText(R.string.index_emule_page_langue_aucune), appText(R.string.index_emule_page_langues_autres)), style = MaterialTheme.typography.bodySmall)
}

/** « français 41 % · anglais 30 % · … · autres 3 % » ; the language named in the phone's language. */
internal fun languageLine(counts: List<Pair<String, Int>>, total: Int, none: String, others: String): String {
    if (total <= 0) return "—"
    // rounded, not cut: the parts shown add up to about 100 %
    val pct = { n: Int -> "${(n * PERCENT + total / 2) / total} %" }
    val shown = counts.take(INDEX_EMULE_LANGUAGES).map { (code, n) ->
        val name = if (code.isEmpty()) none else java.util.Locale.forLanguageTag(code).getDisplayLanguage(java.util.Locale.getDefault()).ifBlank { code }
        "$name ${pct(n)}"
    }
    val rest = counts.drop(INDEX_EMULE_LANGUAGES).sumOf { it.second }
    return (if (rest > 0) shown + "$others ${pct(rest)}" else shown).joinToString(" · ")
}

/** « Kad 12 · serveurs 3 · publiés 0 · tes recherches 1 ». */
private fun originLine(by: Map<Int, Int>): String = listOf(
    Ed2kStore.Origin.KAD to R.string.index_emule_page_origine_kad,
    Ed2kStore.Origin.SERVER to R.string.index_emule_page_origine_serveurs,
    Ed2kStore.Origin.PUBLISHED to R.string.index_emule_page_origine_publies,
    Ed2kStore.Origin.EXCHANGE to R.string.index_emule_page_origine_echange,
    Ed2kStore.Origin.USER to R.string.index_emule_page_origine_recherches,
).joinToString(" · ") { (bit, label) -> appText(label, num(by[bit] ?: 0)) }

@Composable
private fun ServerLine(r: ServerYields.Row, name: String?) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(if (name.isNullOrBlank()) r.server else "$name (${r.server})", style = MaterialTheme.typography.bodyMedium)
        Text(
            appPlural(R.plurals.index_emule_page_serveur_rendement, r.lastHour, num(r.lastHour), num(r.total), (r.freshShare * PERCENT).toInt()),
            style = MaterialTheme.typography.bodySmall,
        )
        r.refusal?.let { why ->
            // the date too when it is not of today
            val format = remember(r.refusedAt) {
                if (System.currentTimeMillis() - r.refusedAt < HALF_DAY_MS) java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                else java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
            }
            val at = format.format(java.util.Date(r.refusedAt))
            val text = appText(refusalText(why), at) + (r.detail?.let { appText(R.string.index_emule_page_refus_detail, it) } ?: "")
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

/** RS-150: the words of each [ServerYields.Refusal]. */
internal fun refusalText(r: ServerYields.Refusal): Int = when (r) {
    ServerYields.Refusal.SILENT -> R.string.index_emule_page_refus_muet
    ServerYields.Refusal.MUTE -> R.string.index_emule_page_refus_sans_reponse
    ServerYields.Refusal.MESSAGE -> R.string.index_emule_page_refus_message
    ServerYields.Refusal.LOST -> R.string.index_emule_page_refus_perdu
}

private fun num(n: Int): String = Format.count(n.toLong())

private fun num(n: Long): String = Format.count(n)
