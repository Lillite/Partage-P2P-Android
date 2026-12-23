package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.cpu.CpuLimitMode
import fr.lillite.partage.core.cpu.CpuLimitSettings
import fr.lillite.partage.core.cpu.CpuState
import fr.lillite.partage.core.cpu.CpuStep

/** PF-I1: the label of a choice of the processor limit. */
@Composable
fun cpuModeLabel(s: CpuLimitSettings): String = when (s.mode) {
    CpuLimitMode.OFF -> stringResource(R.string.cpu_mode_off)
    CpuLimitMode.AUTO -> stringResource(R.string.cpu_mode_auto)
    CpuLimitMode.ALWAYS -> stringResource(R.string.cpu_mode_always, s.target)
    CpuLimitMode.AUTO_CAPPED -> stringResource(R.string.cpu_mode_capped, s.target)
}

/** PF-I1: what a choice does, in one sentence. */
@Composable
fun cpuModeHelp(mode: CpuLimitMode): String = stringResource(
    when (mode) {
        CpuLimitMode.OFF -> R.string.cpu_aide_off
        CpuLimitMode.AUTO -> R.string.cpu_aide_auto
        CpuLimitMode.ALWAYS -> R.string.cpu_aide_always
        CpuLimitMode.AUTO_CAPPED -> R.string.cpu_aide_capped
    },
)

/** PF-I8: « Processeur limité (téléphone chaud) · palier 2 sur 5 », or null when nothing is limited. */
@Composable
fun cpuLimitedText(c: CpuState): String? = if (!c.limited) {
    null
} else {
    stringResource(if (c.becauseHot) R.string.cpu_limite_chaud else R.string.cpu_limite_taux, c.step.level, CpuStep.MAX.level)
}

/**
 * PF-I1: Réglages › Limite du processeur. Four choices with a simple explanation each, the share of
 * the processor for the two that use it, and what the limit does right now.
 */
@Composable
fun CpuLimitDialog(current: CpuLimitSettings, now: CpuState, save: (CpuLimitSettings) -> Unit, close: () -> Unit) {
    var mode by remember { mutableStateOf(current.mode) }
    var target by remember { mutableIntStateOf(current.target) }
    AlertDialog(
        onDismissRequest = close,
        modifier = Modifier.testTag("cpu-limite"),
        title = { Text(stringResource(R.string.cpu_titre)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.cpu_aide), style = MaterialTheme.typography.bodySmall)
                Column(Modifier.selectableGroup().padding(top = 8.dp)) {
                    for (m in CpuLimitMode.entries) {
                        Row(
                            Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { mode = m }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = mode == m, onClick = null)
                            Text(cpuModeLabel(CpuLimitSettings(m, target)), Modifier.padding(start = 8.dp))
                        }
                    }
                }
                Text(cpuModeHelp(mode), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (mode == CpuLimitMode.ALWAYS || mode == CpuLimitMode.AUTO_CAPPED) {
                    Text(stringResource(R.string.cpu_taux, target), Modifier.padding(top = 8.dp))
                    Slider(
                        value = target.toFloat(),
                        onValueChange = { target = (it / STEP).toInt() * STEP },
                        valueRange = CpuLimitSettings.MIN_TARGET.toFloat()..CpuLimitSettings.MAX_TARGET.toFloat(),
                        steps = (CpuLimitSettings.MAX_TARGET - CpuLimitSettings.MIN_TARGET) / STEP - 1,
                        modifier = Modifier.testTag("cpu-taux"),
                    )
                }
                Text(
                    stringResource(R.string.cpu_etat, cpuLimitedText(now) ?: stringResource(R.string.cpu_etat_libre)),
                    Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton({
                save(CpuLimitSettings(mode, target))
                close()
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton(close) { Text(stringResource(android.R.string.cancel)) } },
    )
}

private const val STEP = 5
