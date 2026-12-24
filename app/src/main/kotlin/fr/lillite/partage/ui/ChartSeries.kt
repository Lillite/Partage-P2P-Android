package fr.lillite.partage.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText

/** One series of a chart: its name, colour and values over time. */
internal data class ChartSeries(val name: String, val color: Color, val points: List<Pair<Long, Long>>)

/**
 * A line chart over real time (LA-8): one or two series on one axis, 2 px lines, a recessive
 * grid, the legend above with the last value, the maximum on the axis and the time span below.
 * A stop of the app leaves a gap, never a line drawn across it. TalkBack reads a summary.
 */
@Composable
internal fun TimeChart(series: List<ChartSeries>, spanMs: Long, now: Long, format: (Long) -> String, description: String) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    val max = series.flatMap { s -> s.points.map { it.second } }.maxOrNull()?.coerceAtLeast(1) ?: 1
    val summary = series.joinToString(" ; ") { s ->
        appText(R.string.ux_chartseries_dernier_maximum, s.name, format(s.points.lastOrNull()?.second ?: 0), format(s.points.maxOfOrNull { it.second } ?: 0))
    }
    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        series.forEach { s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.padding(end = 4.dp).size(10.dp)) { drawCircle(s.color) }
                Text(appText(R.string.em_libelle_valeur, s.name, format(s.points.lastOrNull()?.second ?: 0)), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    if (series.all { it.points.size < 2 }) {
        Text(appText(R.string.ux_chartseries_encore_assez_mesures), style = MaterialTheme.typography.bodySmall)
        return
    }
    Text(appText(R.string.ux_chartseries_max) + format(max), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val start = now - spanMs
    val gapMs = maxOf(spanMs / 360 * 3, 30_000L)
    Canvas(Modifier.fillMaxWidth().height(140.dp).padding(vertical = 4.dp).semantics { contentDescription = "$description. $summary" }) {
        for (k in 0..4) {
            val y = size.height * k / 4
            drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        }
        series.forEach { s ->
            val path = Path()
            var prev: Long? = null
            s.points.forEach { (t, v) ->
                val x = size.width * ((t - start).toFloat() / spanMs).coerceIn(0f, 1f)
                val y = size.height * (1f - v.toFloat() / max)
                if (prev == null || t - prev!! > gapMs) path.moveTo(x, y) else path.lineTo(x, y)
                prev = t
            }
            drawPath(path, s.color, style = Stroke(width = 2.dp.toPx()))
        }
    }
    Row(Modifier.fillMaxWidth()) {
        Text(appText(R.string.ux_chartseries_il_y_a, spanLabel(spanMs)), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(appText(R.string.ux_chartseries_maintenant), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun spanLabel(ms: Long): String = when {
    ms >= 86_400_000L * 2 -> appText(R.string.ux_chartseries_jours, ms / 86_400_000L)
    ms >= 3_600_000L * 2 -> "${ms / 3_600_000L} h"
    else -> appText(R.string.ux_chartseries_min, ms / 60_000L)
}

/**
 * Bars of received and sent bytes per period (LA-10), newest on the right; mobile data is the
 * lighter part of each bar. TalkBack reads the totals.
 */
@Composable
internal fun VolumeBars(rows: List<Pair<String, fr.lillite.partage.core.VolumeBook.Volume>>, description: String) {
    if (rows.isEmpty()) { Text(appText(R.string.ux_chartseries_rien_encore_volumes), style = MaterialTheme.typography.bodySmall); return }
    val down = MaterialTheme.colorScheme.primary
    val downMobile = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    val up = MaterialTheme.colorScheme.tertiary
    val upMobile = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val shown = rows.take(31).reversed()
    val max = shown.maxOf { maxOf(it.second.totalDown, it.second.totalUp) }.coerceAtLeast(1)
    val total = rows.fold(fr.lillite.partage.core.VolumeBook.Volume()) { a, b -> a + b.second }
    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Canvas(Modifier.padding(end = 4.dp).size(10.dp)) { drawCircle(down) }; Text(appText(R.string.ux_chartseries_recu), style = MaterialTheme.typography.labelSmall) }
        Row(verticalAlignment = Alignment.CenterVertically) { Canvas(Modifier.padding(end = 4.dp).size(10.dp)) { drawCircle(up) }; Text(appText(R.string.ux_chartseries_envoye), style = MaterialTheme.typography.labelSmall) }
        Text(appText(R.string.ux_chartseries_partie_claire_donnees), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text(appText(R.string.ux_chartseries_max) + Format.size(max), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Canvas(
        Modifier.fillMaxWidth().height(120.dp).padding(vertical = 4.dp).semantics {
            contentDescription = appText(R.string.ux_chartseries_recu_dont_donnees, description, Format.size(total.totalDown), Format.size(total.downMobile), Format.size(total.totalUp), Format.size(total.upMobile))
        },
    ) {
        drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1f)
        val slot = size.width / shown.size
        val w = (slot / 2 - 1f).coerceAtLeast(1f)
        shown.forEachIndexed { i, (_, v) ->
            val x = i * slot
            fun bar(x0: Float, wifi: Long, mobile: Long, c: Color, cm: Color) {
                val hw = size.height * wifi / max
                val hm = size.height * mobile / max
                drawRect(c, Offset(x0, size.height - hw - hm), Size(w, hw))
                drawRect(cm, Offset(x0, size.height - hm), Size(w, hm))
            }
            bar(x, v.down, v.downMobile, down, downMobile)
            bar(x + w + 1f, v.up, v.upMobile, up, upMobile)
        }
    }
    Row(Modifier.fillMaxWidth()) {
        Text(shown.first().first, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(shown.last().first, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
