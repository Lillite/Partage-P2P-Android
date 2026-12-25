package fr.lillite.partage.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.R
import fr.lillite.partage.core.origins.Counts
import fr.lillite.partage.core.origins.Feature
import fr.lillite.partage.core.origins.OriginKind
import fr.lillite.partage.core.origins.Origins
import fr.lillite.partage.core.origins.Project
import fr.lillite.partage.core.origins.Projects
import fr.lillite.partage.core.origins.StatusKind
import fr.lillite.partage.core.origins.links
import fr.lillite.partage.core.origins.plain
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where the repository keeps the documents this page reads (DOC-16.13). */
private const val REPO = "https://github.com/Lillite/Partage-P2P-Android"
const val ORIGINS_ON_GITHUB = "$REPO/blob/main/docs/ORIGINES.md"
const val PROJECTS_ON_GITHUB = "$REPO/blob/main/docs/PROJETS.md"
const val REPORT_MISSING_ORIGIN = "$REPO/issues/new?template=4-origine-manquante.yml"

/** The three documents, read once from the APK (DOC-16.1), off the main thread (DOC-16.15). */
class OriginsDocs(val origins: Origins, val projects: Projects, val licence: String) {
    companion object {
        fun load(ctx: Context): OriginsDocs {
            fun read(name: String) = ctx.assets.open("documentation/$name").bufferedReader().use { it.readText() }
            // Each family of ORIGINES.md has its own file (docs/origines/), put back in place here.
            val origins = Origins.assemble(read("ORIGINES.md")) { code -> runCatching { read("origines/$code.md") }.getOrNull() }
            return OriginsDocs(Origins.parse(origins).prepare(), Projects.parse(read("PROJETS.md")), read("LICENSE"))
        }
    }
}

/**
 * « Origines, projets et licences » (DOC-16): every function of the app with where it comes from,
 * every project used with its link, version and licence, and the licences of what the APK ships.
 * Everything comes from docs/ORIGINES.md (with its families, docs/origines/) and docs/PROJETS.md, copied at build time: no network.
 */
@Composable
fun OriginsScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var docs by remember { mutableStateOf<OriginsDocs?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val result = runCatching { withContext(Dispatchers.Default) { OriginsDocs.load(ctx.applicationContext) } }
        // The screen's state is written on the main thread only: under a test dispatcher the
        // coroutine could otherwise resume on the reading thread and lay out from there.
        withContext(Dispatchers.Main.immediate) {
            result
                .onSuccess { docs = it }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    failed = e.message ?: e.javaClass.simpleName
                }
        }
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // Each tab keeps its search, filters and scroll when another tab is shown or the screen turns.
    val saved = rememberSaveableStateHolder()
    Column(modifier.fillMaxSize().testTag("origines")) {
        PrimaryTabRow(selectedTabIndex = tab) {
            listOf(appText(R.string.ui_originsscreen_fonctions), appText(R.string.ui_originsscreen_projets2), appText(R.string.ui_originsscreen_licences)).forEachIndexed { i, t ->
                Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
            }
        }
        val d = docs
        when {
            failed != null -> Text(appText(R.string.ui_originsscreen_documents_ont_etre, failed), Modifier.padding(16.dp))

            d == null -> Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) { CircularProgressIndicator() }

            else -> saved.SaveableStateProvider(tab) {
                when (tab) {
                    0 -> FeaturesTab(d.origins)
                    1 -> ProjectsTab(d.projects)
                    else -> LicencesTab(d.projects, d.licence)
                }
            }
        }
    }
}

private fun open(ctx: Context, url: String) {
    // Only https addresses of the documents are ever opened (DOC-16.14).
    if (!url.startsWith("https://")) return
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, hint: String) {
    OutlinedTextField(
        query, onQuery, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("recherche-origines"), singleLine = true,
        placeholder = { Text(hint) },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = { if (query.isNotEmpty()) IconButton({ onQuery("") }) { Icon(Icons.Default.Close, appText(R.string.ui_originsscreen_effacer)) } },
    )
}

/** DOC-16.10: the totals are computed from the rows, never typed. */
@Composable
private fun CountsLine(c: Counts, shown: Int?) {
    val parts = listOf(
        appText(R.string.ui_originsscreen_fonctions_total, c.total), appText(R.string.ui_originsscreen_faites, c.done), appText(R.string.ui_originsscreen_cours, c.inProgress), appText(R.string.ui_originsscreen_prevues, c.planned),
    ) + if (c.other > 0) listOf(appText(R.string.ui_originsscreen_ecartees_autres, c.other)) else emptyList()
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("comptes-origines"))
        if (shown != null && shown != c.total) Text(appText(R.string.ui_originsscreen_affichees_ces_filtres, shown), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun FeaturesTab(o: Origins) {
    val ctx = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    // Saved as names, so that they survive a rotation (rememberSaveable keeps lists of strings).
    var kindNames by rememberSaveable { mutableStateOf(listOf<String>()) }
    var originNames by rememberSaveable { mutableStateOf(listOf<String>()) }
    val kinds = kindNames.map { StatusKind.valueOf(it) }.toSet()
    val origins = originNames.map { OriginKind.valueOf(it) }.toSet()
    var family by rememberSaveable { mutableStateOf<String?>(null) }
    var familyMenu by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<Feature?>(null) }
    var extra by remember { mutableStateOf(false) }
    val filtered = query.isNotEmpty() || kinds.isNotEmpty() || origins.isNotEmpty() || family != null
    val shown = remember(o, query, kinds, origins, family) {
        o.filter(query, family?.let { setOf(it) } ?: emptySet(), kinds, origins)
    }
    LazyColumn(Modifier.fillMaxSize().testTag("liste-fonctions")) {
        item {
            CountsLine(o.counts, shown.size)
            SearchField(query, { query = it }, appText(R.string.ui_originsscreen_fonction_reseau_projet))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusKind.entries.filter { it != StatusKind.OTHER }.forEach { k ->
                    FilterChip(k in kinds, { kindNames = if (k in kinds) kindNames - k.name else kindNames + k.name }, label = { Text(k.label) })
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OriginKind.entries.forEach { k ->
                    FilterChip(k in origins, { originNames = if (k in origins) originNames - k.name else originNames + k.name }, label = { Text(k.label) })
                }
            }
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ familyMenu = true }) {
                    Text(family?.let { f -> appText(R.string.ui_originsscreen_famille, f) } ?: appText(R.string.ui_originsscreen_toutes_familles))
                }
                DropdownMenu(familyMenu, { familyMenu = false }) {
                    DropdownMenuItem({ Text(appText(R.string.ui_originsscreen_toutes_familles)) }, { family = null; familyMenu = false })
                    o.families.forEach { f ->
                        DropdownMenuItem({ Text("${f.code} · ${plain(f.source)} (${f.count})") }, { family = f.code; familyMenu = false })
                    }
                }
                if (filtered) {
                    TextButton({ query = ""; kindNames = emptyList(); originNames = emptyList(); family = null }) { Text(appText(R.string.ui_originsscreen_tout_afficher)) }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton({ open(ctx, REPORT_MISSING_ORIGIN) }) { Text(appText(R.string.ui_originsscreen_signaler_manque)) }
                OutlinedButton({ open(ctx, ORIGINS_ON_GITHUB) }) { Text(appText(R.string.ui_originsscreen_voir_github)) }
                OutlinedButton({ extra = true }) { Text(appText(R.string.ui_originsscreen_ecartees_non_retrouvees)) }
            }
            HorizontalDivider(Modifier.padding(top = 6.dp))
            if (shown.isEmpty()) Text(appText(R.string.ui_originsscreen_aucune_fonction_correspond), Modifier.padding(16.dp))
        }
        items(shown, key = { it.id }) { f ->
            Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = appText(R.string.ui_originsscreen_voir_fiche)) { detail = f }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("${f.id} · ${plain(f.function)}", style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                Text(
                    f.origins.joinToString(", ") { it.label } + " · " + plain(f.status),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
        }
    }
    detail?.let { f -> FeatureDetail(f) { detail = null } }
    if (extra) ExtraDialog(o) { extra = false }
}

/** DOC-16.7: every column of the row, links opened in the browser, text selectable. */
@Composable
private fun FeatureDetail(f: Feature, close: () -> Unit) {
    val ctx = LocalContext.current
    val all = f.columns.flatMap { links(it.second) }.distinctBy { it.second }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(f.id) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                SelectionContainer {
                    Column {
                        f.columns.filter { plain(it.second).let { v -> v.isNotBlank() && v != "—" } }.forEach { (head, value) ->
                            Text(head, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
                            Text(plain(value), style = MaterialTheme.typography.bodyMedium)
                        }
                        Text(appText(R.string.ui_originsscreen_categorie, f.kind.label), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                all.forEach { (text, url) -> TextButton({ open(ctx, url) }) { Text(text.ifBlank { url }) } }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.ui_searchextras_fermer)) } },
    )
}

/** DOC-16.5: functions deliberately dropped, and identifiers whose origin no source gives. */
@Composable
private fun ExtraDialog(o: Origins, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.ui_originsscreen_ecartees_non_retrouvees)) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                Text(appText(R.string.ui_originsscreen_fonctions_ecartees, o.dropped.size), fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                o.dropped.forEach { x ->
                    Text(plain(x.function), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                    Text(plain(x.reason), style = MaterialTheme.typography.bodySmall)
                }
                Text(appText(R.string.ui_originsscreen_origine_non_retrouvee), fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp).semantics { heading() })
                if (o.notFound.isEmpty()) Text(appText(R.string.ui_originsscreen_aucune))
                o.notFound.forEach { (fam, ids) -> Text(appText(R.string.em_libelle_valeur, fam, ids.joinToString(", ")), style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.ui_searchextras_fermer)) } },
    )
}

@Composable
private fun ProjectsTab(p: Projects) {
    val ctx = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var section by rememberSaveable { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<Project?>(null) }
    val shown = remember(p, query, section) { p.filter(query, section) }
    LazyColumn(Modifier.fillMaxSize().testTag("liste-projets")) {
        item {
            Text(appText(R.string.ui_originsscreen_projets_cites_dont, p.projects.size, p.projects.count { it.shipped }), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            SearchField(query, { query = it }, appText(R.string.ui_originsscreen_projet_licence_usage))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(section == null, { section = null }, label = { Text(appText(R.string.ui_originsscreen_tous)) })
                p.sections.forEach { s -> FilterChip(section == s, { section = if (section == s) null else s }, label = { Text(plain(s)) }) }
            }
            OutlinedButton({ open(ctx, PROJECTS_ON_GITHUB) }, Modifier.padding(horizontal = 12.dp)) { Text(appText(R.string.ui_originsscreen_voir_github)) }
            HorizontalDivider(Modifier.padding(top = 6.dp))
            if (shown.isEmpty()) Text(appText(R.string.ui_originsscreen_aucun_projet_correspond), Modifier.padding(16.dp))
        }
        items(shown, key = { it.section + "/" + it.subsection + "/" + it.name }) { x ->
            Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = appText(R.string.ui_originsscreen_voir_fiche)) { detail = x }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(plain(x.name), style = MaterialTheme.typography.bodyLarge)
                Text(
                    listOf(plain(x.version), plain(x.licence)).filter { it.isNotBlank() && it != "—" }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    detail?.let { x -> ProjectDetail(x) { detail = null } }
}

@Composable
private fun ProjectDetail(x: Project, close: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = close,
        title = { Text(plain(x.name)) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                SelectionContainer {
                    Column {
                        listOf(
                            appText(R.string.ui_originsscreen_partie) to x.section, appText(R.string.ui_originsscreen_groupe) to x.subsection, appText(R.string.ui_originsscreen_version) to x.version,
                            appText(R.string.ui_originsscreen_licence) to x.licence,
                            appText(R.string.ui_originsscreen_role) to x.role, appText(R.string.ui_originsscreen_usage) to x.usage, appText(R.string.ui_originsscreen_coordonnees) to x.coordinates,
                        ).filter { plain(it.second).let { v -> v.isNotBlank() && v != "—" } }.forEach { (h, v) ->
                            Text(h, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
                            Text(plain(v), style = MaterialTheme.typography.bodyMedium)
                        }
                        val use = if (x.shipped) appText(R.string.ui_originsscreen_present_appli_installee) else appText(R.string.ui_originsscreen_sert_construire_tester)
                        Text(use, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                x.link?.let { url -> TextButton({ open(ctx, url) }) { Text(x.linkText.ifBlank { url }) } }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.ui_searchextras_fermer)) } },
    )
}

/** DOC-16.12: the GPL-3.0 text of the app, then what the APK ships, grouped by licence. */
@Composable
private fun LicencesTab(p: Projects, licence: String) {
    var full by remember { mutableStateOf(false) }
    val groups = remember(p) { p.shippedByLicence() }
    LazyColumn(Modifier.fillMaxSize().testTag("liste-licences")) {
        item {
            Text("Partage P2P", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp).semantics { heading() })
            Text(
                appText(R.string.ui_originsscreen_appli_logiciel_libre),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium,
            )
            TextButton({ full = !full }, Modifier.padding(horizontal = 8.dp)) { Text(if (full) appText(R.string.ui_originsscreen_masquer_texte_licence) else appText(R.string.ui_originsscreen_lire_texte_complet)) }
            if (full) SelectionContainer {
                Text(licence, Modifier.padding(horizontal = 16.dp).testTag("texte-licence"), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider(Modifier.padding(top = 6.dp))
            Text(
                appText(R.string.ui_originsscreen_composants_presents_appli),
                Modifier.padding(16.dp, 8.dp), style = MaterialTheme.typography.bodySmall,
            )
        }
        groups.forEach { (lic, list) ->
            item(key = "lic:$lic") {
                Text("$lic (${list.size})", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(16.dp, 10.dp, 16.dp, 2.dp).semantics { heading() })
            }
            items(list, key = { "lic:$lic/" + it.section + "/" + it.name }) { x ->
                val ctx = LocalContext.current
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(enabled = x.link != null, onClickLabel = appText(R.string.ui_originsscreen_ouvrir_site_projet), role = Role.Button) { x.link?.let { open(ctx, it) } }
                        .padding(horizontal = 24.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        plain(x.name) + if (plain(x.version).let { it.isNotBlank() && it != "—" }) " " + plain(x.version) else "",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
