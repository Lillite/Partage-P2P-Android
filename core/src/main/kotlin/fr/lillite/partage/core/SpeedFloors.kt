package fr.lillite.partage.core

import java.io.File

/**
 * Reference values of the speed benches (VT-M4), read from config/vitesse.txt: a value worse than its
 * reference by more than its margin is refused. For the benches only (tests); the app never reads it.
 */
class SpeedFloors(text: String) {
    /** [higherIsBetter]: a speed; otherwise a time or a waste. */
    data class Floor(val reference: Double, val higherIsBetter: Boolean, val marginPercent: Double) {
        /** The worst value accepted. */
        val limit: Double get() = reference * (1 + (if (higherIsBetter) -marginPercent else marginPercent) / 100)

        fun accepts(value: Double): Boolean = value.isFinite() && (if (higherIsBetter) value >= limit else value <= limit)
    }

    val floors: Map<String, Floor> = text.lineSequence().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.associate { line ->
        val f = line.split('|').map { it.trim() }
        require(f.size == 4 && f[2] in SIGNS) { "Ligne de référence illisible : $line" }
        f[0] to Floor(f[1].toDouble(), f[2] == "+", f[3].toDouble())
    }

    /** What is refused in [values], one sentence each; a value nobody gave a reference is refused too. */
    fun refused(values: Map<String, Double>): List<String> = values.mapNotNull { (name, v) ->
        val f = floors[name] ?: return@mapNotNull "$name : aucune référence dans $FILE"
        if (f.accepts(v)) null else "$name : ${round(v)}, limite ${round(f.limit)} (référence ${round(f.reference)})"
    }

    private fun round(v: Double) = "%.2f".format(java.util.Locale.ROOT, v)

    companion object {
        const val FILE = "config/vitesse.txt"
        private val SIGNS = setOf("+", "-")

        /** The references of the repository, looked for from the folder of the module being tested upwards. */
        fun ofTheRepository(): SpeedFloors {
            val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, FILE) }.firstOrNull { it.isFile }
            return SpeedFloors(checkNotNull(file) { "$FILE introuvable" }.readText())
        }
    }
}
