package fr.lillite.partage.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText

/**
 * ED-99: the small mark before an eMule client, as eMule and its mods show one: the letters of its
 * software, or of its mod when it says one ("eMule v0.50a [ScarAngel v3.0]").
 */
internal data class SoftwareMark(val letters: String, val kind: Kind) {
    enum class Kind { EMULE, MOD, OTHER }

    companion object {
        /** Null while the software is not known: nothing is guessed. */
        fun of(software: String?): SoftwareMark? {
            val s = software?.trim().orEmpty()
            if (s.isEmpty()) return null
            val mod = s.substringAfter('[', "").substringBeforeLast(']').trim()
            if (mod.any { it.isLetter() }) return SoftwareMark(initials(mod), Kind.MOD)
            val name = s.substringBefore('[').lowercase()
            val known = NAMES.firstOrNull { name.startsWith(it.first) } ?: return SoftwareMark("?", Kind.OTHER)
            return SoftwareMark(known.second, if (known.second == "e") Kind.EMULE else Kind.OTHER)
        }

        /** "ScarAngel v3.0" → SA, "Xtreme 8.1" → X, "Partage P2P" → PP: capitals of the words before the version, two at most. */
        private fun initials(mod: String): String {
            val words = mod.split(' ', '-', '_').filter { w -> w.any { it.isLetter() } && !VERSION.matches(w) }.ifEmpty { listOf(mod) }
            val capitals = words.joinToString("") { w -> w.filter { it.isUpperCase() }.ifEmpty { w.first { it.isLetter() }.uppercase() } }
            return capitals.take(2)
        }

        private val VERSION = Regex("[vV]?\\d.*")

        /** The longer names first: « eMule Plus » starts like eMule. */
        private val NAMES = listOf(
            "emule plus" to "e+", "emule" to "e", "amule" to "a", "xmule" to "x", "qmule" to "q", "mldonkey" to "ML",
            "shareaza" to "S", "edonkey" to "eD", "lphant" to "lp", "hydranode" to "H", "libed2k" to "li", "cdonkey" to "cD",
        )
    }
}

/** The mark of [software]; TalkBack skips it, the line beside it says the software in full. */
@Composable
internal fun SoftwareBadge(software: String?, modifier: Modifier = Modifier) {
    val mark = SoftwareMark.of(software) ?: return
    val c = MaterialTheme.colorScheme
    val (back, front) = when (mark.kind) {
        SoftwareMark.Kind.EMULE -> c.primaryContainer to c.onPrimaryContainer
        SoftwareMark.Kind.MOD -> c.tertiaryContainer to c.onTertiaryContainer
        SoftwareMark.Kind.OTHER -> c.secondaryContainer to c.onSecondaryContainer
    }
    // sized with the text, so that large fonts still fit
    val side = with(LocalDensity.current) { MaterialTheme.typography.labelSmall.fontSize.toDp() * 2 }
    Box(modifier.padding(end = 6.dp).size(side).background(back, RoundedCornerShape(4.dp)).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        Text(mark.letters, color = front, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** ED-99: a client we send to or that waits: the mark of its software, a star and the accent colour for a friend. */
@Composable
internal fun ClientLine(software: String, friend: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SoftwareBadge(software)
        Text(
            if (friend) appText(R.string.em_client_ami, text) else text, Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = if (friend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
