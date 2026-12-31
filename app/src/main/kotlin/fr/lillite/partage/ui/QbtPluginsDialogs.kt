package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.qbt.PythonExtension
import fr.lillite.partage.qbt.QbtAddModel
import fr.lillite.partage.qbt.QbtPlugins
import fr.lillite.partage.qbt.QbtPluginsModel
import fr.lillite.partage.search.qbt.QbtCatalog
import fr.lillite.partage.search.qbt.QbtCode
import fr.lillite.partage.search.qbt.QbtPlugin

/** A catalogue (official or community): filter, warnings of the list, install or open. */
@Composable
internal fun QbtCatalogDialog(model: QbtAddModel, installed: List<QbtPlugin>) {
    val catalog by model.catalog.collectAsState()
    val c = catalog ?: return
    var filter by remember { mutableStateOf("") }
    val uri = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = model::closeCatalog,
        confirmButton = { TextButton(model::closeCatalog) { Text(stringResource(R.string.qbt_fermer)) } },
        text = {
            Column(Modifier.testTag("qbt-catalogue")) {
                when (c) {
                    QbtAddModel.Catalog.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.padding(8.dp))
                        Text(stringResource(R.string.qbt_chargement))
                    }

                    is QbtAddModel.Catalog.Failed -> Text(stringResource(R.string.qbt_catalogue_erreur, c.why))

                    is QbtAddModel.Catalog.Shown -> {
                        if (c.entries.any { it.origin == fr.lillite.partage.search.qbt.QbtOrigin.UNOFFICIAL }) {
                            Text(stringResource(R.string.qbt_catalogue_avertissement), style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(vertical = 6.dp), singleLine = true, label = { Text(stringResource(R.string.qbt_filtrer)) })
                        // a link given twice on the page is shown once (the list's keys must be unique)
                        val shown = c.entries.distinctBy { it.download }
                            .filter { filter.isBlank() || it.name.contains(filter.trim(), true) || it.comments.contains(filter.trim(), true) }
                        LazyColumn(Modifier.heightIn(max = 420.dp)) {
                            items(shown, key = { it.download }) { e ->
                                // installed from this very entry (another author's plugin may share the file name)
                                val mine = installed.any { it.file == e.file && it.origin == e.origin && (it.sourceUrl == null || it.sourceUrl == e.download) }
                                CatalogRow(e, mine, { model.fromCatalog(e) }) {
                                    runCatching { uri.openUri(e.site ?: e.download) }
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun CatalogRow(e: QbtCatalog.Entry, installed: Boolean, onInstall: () -> Unit, onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("qbt-entree-" + (e.file ?: e.name))) {
        Text(e.name, style = MaterialTheme.typography.titleSmall)
        Text(listOfNotNull(e.version, e.author, e.updated).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        if (e.comments.isNotBlank()) Text(e.comments, style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (e.privateSite) AssistChip({}, { Text(stringResource(R.string.qbt_badge_prive)) }, Modifier.padding(end = 4.dp))
            if (e.broken) AssistChip({}, { Text(stringResource(R.string.qbt_badge_cassee)) }, Modifier.padding(end = 4.dp))
            if (e.warning) AssistChip({}, { Text(stringResource(R.string.qbt_badge_limites)) }, Modifier.padding(end = 4.dp))
        }
        Row {
            when {
                installed -> Text(stringResource(R.string.qbt_installee), Modifier.padding(12.dp), style = MaterialTheme.typography.labelLarge)
                e.file != null -> TextButton(onInstall, Modifier.testTag("qbt-installer-" + e.file)) { Text(stringResource(R.string.qbt_installer)) }
                else -> Text(stringResource(R.string.qbt_pas_installable), Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onOpen) { Text(stringResource(R.string.qbt_ouvrir)) }
        }
    }
}

/** Checking a plugin, then the consent: everything about it before it is installed; or why it is refused. */
@Composable
internal fun QbtPendingDialog(model: QbtAddModel) {
    val pending by model.pending.collectAsState()
    val p = pending ?: return
    when (p) {
        QbtAddModel.Pending.Checking -> AlertDialog(
            onDismissRequest = model::dismiss,
            confirmButton = {},
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.padding(8.dp))
                    Text(stringResource(R.string.qbt_verification))
                }
            },
        )

        is QbtAddModel.Pending.Refused -> AlertDialog(
            onDismissRequest = model::dismiss,
            confirmButton = { TextButton(model::dismiss) { Text(stringResource(R.string.qbt_fermer)) } },
            text = { Text(refusal(p.error), Modifier.testTag("qbt-refus")) },
        )

        is QbtAddModel.Pending.Ask -> AlertDialog(
            onDismissRequest = model::dismiss,
            title = { Text(stringResource(R.string.qbt_consentement_titre, p.candidate.plugin.name)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).testTag("qbt-consentement")) {
                    Text(stringResource(R.string.qbt_consentement_texte))
                    p.candidate.replaces?.let { Text(stringResource(R.string.qbt_remplace, it.version ?: stringResource(R.string.qbt_inconnue)), Modifier.padding(top = 6.dp)) }
                    PluginFacts(p.candidate.plugin)
                }
            },
            confirmButton = { TextButton(model::confirm, Modifier.testTag("qbt-confirmer")) { Text(stringResource(R.string.qbt_installer)) } },
            dismissButton = { TextButton(model::dismiss) { Text(stringResource(R.string.qbt_annuler)) } },
        )
    }
}

@Composable
private fun refusal(e: Throwable): String = when (e) {
    is QbtPlugins.Refused -> stringResource(
        when (e.reason) {
            QbtCode.Reason.NAME -> R.string.qbt_refus_nom
            QbtCode.Reason.EMPTY -> R.string.qbt_refus_vide
            QbtCode.Reason.TOO_BIG -> R.string.qbt_refus_gros
            QbtCode.Reason.NOT_TEXT -> R.string.qbt_refus_texte
            QbtCode.Reason.NO_CLASS -> R.string.qbt_refus_classe
        },
    )

    is QbtPlugins.RefusedByPython -> stringResource(R.string.qbt_refus_extension, e.why)

    // the extension itself is missing or silent: not a verdict on this plugin
    is PythonExtension.Unavailable -> stringResource(R.string.qbt_refus_indisponible, e.message.orEmpty())

    else -> e.message ?: e.javaClass.simpleName
}

/** What a plugin is: file and size, version, authors, site, source, SHA-256, categories. */
@Composable
private fun PluginFacts(p: QbtPlugin) {
    val unknown = stringResource(R.string.qbt_inconnue)
    Column(Modifier.padding(top = 8.dp)) {
        Text(stringResource(R.string.qbt_champ_fichier, p.file, Format.size(p.size.toLong())), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.qbt_champ_version, p.version ?: unknown), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.qbt_champ_auteurs, p.authors ?: unknown), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.qbt_champ_site, p.site.ifBlank { unknown }), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.qbt_champ_source, p.sourceUrl ?: originText(p.origin)), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.qbt_champ_sha256, p.sha256), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.qbt_champ_categories, p.categories.ifEmpty { listOf("all") }.joinToString(", ")), style = MaterialTheme.typography.bodySmall)
        if (p.downloads) Text(stringResource(R.string.qbt_champ_telechargement), style = MaterialTheme.typography.bodySmall)
    }
}

/** An installed plugin: everything about it, and its local-network permission. */
@Composable
internal fun QbtDetailsDialog(p: QbtPlugin, model: QbtPluginsModel, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(p.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PluginFacts(p)
                Row(Modifier.switchRow(p.localNetwork) { model.setLocalNetwork(p, it) }.padding(top = 8.dp).testTag("qbt-reseau-local"), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.qbt_reseau_local), Modifier.weight(1f))
                    Switch(p.localNetwork, null, RowControl)
                }
                Text(stringResource(R.string.qbt_reseau_local_aide), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClose) { Text(stringResource(R.string.qbt_fermer)) } },
    )
}

@Composable
internal fun QbtAddressDialog(model: QbtAddModel, onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var refused by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.qbt_depuis_adresse)) },
        text = {
            Column {
                OutlinedTextField(text, {
                    text = it
                    refused = false
                }, Modifier.fillMaxWidth().testTag("qbt-adresse-champ"), singleLine = true, label = { Text(stringResource(R.string.qbt_adresse_aide)) })
                if (refused) Text(stringResource(R.string.qbt_adresse_refusee), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ if (model.fromAddress(text)) onClose() else refused = true }) { Text(stringResource(R.string.qbt_installer)) } },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.qbt_annuler)) } },
    )
}

@Composable
internal fun QbtRemoveDialog(p: QbtPlugin, onYes: () -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.qbt_supprimer_titre, p.name)) },
        confirmButton = { TextButton(onYes) { Text(stringResource(R.string.qbt_supprimer)) } },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.qbt_annuler)) } },
    )
}
