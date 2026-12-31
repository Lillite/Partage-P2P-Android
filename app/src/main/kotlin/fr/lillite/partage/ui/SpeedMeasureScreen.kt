package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.SpeedMeasureModel
import fr.lillite.partage.SpeedMeasureModel.Step
import fr.lillite.partage.StorageMeasures
import fr.lillite.partage.bittorrent.SpeedBrake
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.files.StorageBench
import fr.lillite.partage.i18n.appText
import java.text.DateFormat
import java.util.Date

/** « Mesurer la vitesse » (OPT-19, OPT-20): the storage of a folder, then BitTorrent against the connection. */
@Composable
fun SpeedMeasureScreen(vm: MainViewModel, m: SpeedMeasureModel = viewModel()) {
    val step by m.step.collectAsState()
    val folder by m.folder.collectAsState()
    val storage by m.storage.collectAsState()
    val trial by m.trial.collectAsState()
    val message by m.message.collectAsState()
    val others by m.othersRunning.collectAsState(false)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        message?.let { Text(it, Modifier.padding(bottom = 8.dp).testTag("mesure-message"), color = MaterialTheme.colorScheme.error) }
        if (others) Note(appText(R.string.mesure_autres))
        if (step == Step.Stopping) Running(step, m::stop)
        Part(appText(R.string.mesure_stockage)) {
            Note(appText(R.string.mesure_stockage_note, Format.size(StorageBench.WANTED)))
            if (step == null) {
                FolderField(vm, appText(R.string.mesure_dossier), folder, m::choose)
                Button({ m.measureStorage() }, Modifier.padding(top = 8.dp)) { Text(appText(R.string.mesure_lancer_stockage)) }
            } else if (step is Step.Writing || step is Step.Checking) {
                Running(step, m::stop)
            }
            storage?.let { StorageResult(it, trial?.line) }
        }
        Part(appText(R.string.mesure_essai)) {
            TrialPart(m, step, trial)
        }
    }
}

@Composable
private fun TrialPart(m: SpeedMeasureModel, step: Step?, trial: SpeedMeasureModel.Trial?) {
    var asking by remember { mutableStateOf(false) }
    // read again when a measure ends: the link may have changed meanwhile
    val metered = remember(step == null) { m.metered }
    Note(appText(R.string.mesure_essai_note, Format.size(m.volume(metered))))
    if (step == null) {
        Button({ if (m.metered) asking = true else m.tryTorrent() }, Modifier.padding(top = 8.dp)) { Text(appText(R.string.mesure_lancer_essai)) }
    } else if (step !is Step.Writing && step !is Step.Checking && step !is Step.Stopping) {
        Running(step, m::stop)
    }
    trial?.let { TrialResult(it) }
    if (asking) {
        val start = {
            asking = false
            m.tryTorrent()
        }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(appText(R.string.mesure_mobile_titre)) },
            text = { Text(appText(R.string.mesure_mobile_texte, Format.size(m.volume(true)))) },
            confirmButton = { TextButton(start) { Text(appText(R.string.mesure_mobile_oui)) } },
            dismissButton = { TextButton({ asking = false }) { Text(appText(R.string.mesure_annuler)) } },
        )
    }
}

@Composable
private fun Part(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Note(text: String) =
    Text(text, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** What is being done, how far, and « Arrêter ». */
@Composable
private fun Running(step: Step?, stop: () -> Unit) {
    Text(
        when (step) {
            is Step.Writing -> appText(R.string.mesure_ecriture, step.percent)
            is Step.Checking -> appText(R.string.mesure_verification, step.percent)
            is Step.Line -> appText(R.string.mesure_connexion, Format.rate(step.rate))
            is Step.Torrent -> appText(R.string.mesure_telecharge, Format.rate(step.rate))
            Step.Removing -> appText(R.string.mesure_range)
            Step.Stopping -> appText(R.string.mesure_arret_en_cours)
            else -> appText(R.string.mesure_cherche)
        },
        Modifier.padding(top = 8.dp),
    )
    val share = when (step) {
        is Step.Writing -> step.percent / 100f
        is Step.Checking -> step.percent / 100f
        is Step.Torrent -> step.share
        else -> null
    }
    val bar = Modifier.fillMaxWidth().padding(vertical = 8.dp)
    if (share == null) LinearProgressIndicator(bar) else LinearProgressIndicator({ share }, bar)
    OutlinedButton(stop, enabled = step != Step.Stopping && step != Step.Removing) { Text(appText(R.string.mesure_arreter)) }
}

/** [line]: the connection of the last trial, in bytes per second, null when it was not measured. */
@Composable
internal fun StorageResult(r: StorageBench.Result, line: Long?) {
    Column(Modifier.padding(top = 8.dp).testTag("mesure-stockage")) {
        Text(appText(R.string.mesure_ecrit, Format.rate(r.writeRate), Format.rate(r.slowestRate)))
        Text(appText(if (r.checkedFromStorage) R.string.mesure_verifie else R.string.mesure_verifie_memoire, Format.rate(r.checkRate)))
        if (line != null && line > 0) {
            val slow = r.slowestRate < line
            Text(
                appText(if (slow) R.string.mesure_stockage_freine else R.string.mesure_stockage_suit, Format.rate(line)),
                color = if (slow) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
        Note(appText(R.string.mesure_date, DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(r.at))))
    }
}

/** From this share of the connection on, BitTorrent is said to fill it (its own messages take a few percent). */
private const val ALMOST_ALL = 85

@Composable
internal fun TrialResult(t: SpeedMeasureModel.Trial) {
    Column(Modifier.padding(top = 8.dp).testTag("mesure-essai")) {
        Text(appText(R.string.mesure_res_connexion, Format.rate(t.line)))
        Text(appText(R.string.mesure_res_torrent, Format.rate(t.best), Format.rate(t.average)))
        Text(t.rampUpSeconds?.let { appText(R.string.mesure_res_depart, it, t.peers) } ?: appText(R.string.mesure_res_pairs, t.peers))
        Text(
            when {
                t.percent >= ALMOST_ALL -> appText(R.string.mesure_verdict_bon)
                t.brake != null -> appText(R.string.mesure_verdict_part, t.percent, t.brake)
                else -> appText(R.string.mesure_verdict_part_seul, t.percent)
            },
            Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** On the page of a torrent held back by its storage: what this storage was measured at, and the way to measure it. */
@Composable
internal fun StorageBrakeNote(brake: SpeedBrake?, folder: String, measure: () -> Unit) {
    if (brake?.cause != SpeedBrake.Cause.STORAGE) return
    val c = LocalContext.current
    val known = remember(folder) { StorageMeasures.of(c, folder) }
    known?.let { Note(appText(R.string.mesure_fiche_mesuree, Format.rate(it.slowestRate))) }
    TextButton(measure) { Text(appText(R.string.mesure_lancer_stockage)) }
}
