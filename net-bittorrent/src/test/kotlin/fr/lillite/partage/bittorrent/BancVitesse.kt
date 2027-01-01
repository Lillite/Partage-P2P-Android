package fr.lillite.partage.bittorrent

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** VT-M1: a fake swarm of its own program (bancs/essaim.c), with its tracker; [options] as « name=value ». */
class Essaim(val pieces: Int, options: String) : AutoCloseable {
    private val heard = Files.createTempFile("essaim", ".txt").toFile()

    // to a file: what a process says after destroy() can no longer be read from its stream
    private val process = ProcessBuilder(
        listOf(program.path, "pieces=$pieces") + options.split(' ').filter { it.isNotEmpty() },
    ).redirectErrorStream(true).redirectOutput(heard).start()

    /** The file to ask for: only zeros, so the swarm reads nothing from a disk. */
    val torrent: ByteArray = torrentOfZeros(pieces, "http://127.0.0.1:${trackerPort()}/announce")
    val mebibytes: Double get() = pieces.toLong() * PIECE / MIB

    /** Told by the program once it listens. */
    private fun trackerPort(): Int {
        val end = System.nanoTime() + 10_000_000_000
        while (true) {
            Regex("PRET ([0-9]+)\n").find(heard.readText())?.let { return it.groupValues[1].toInt() }
            if (!process.isAlive || System.nanoTime() > end) {
                val said = heard.readText()
                close()
                error("L'essaim n'a pas démarré : $said")
            }
            Thread.sleep(20)
        }
    }

    /** Stops the swarm; MiB its seeders sent. */
    fun stop(): Double {
        process.destroy()
        check(process.waitFor(10, TimeUnit.SECONDS)) { "L'essaim ne s'arrête pas" }
        val kib = Regex("ENVOYE ([0-9]+)").find(heard.readText())
        return checkNotNull(kib) { "L'essaim s'est arrêté en route (code ${process.exitValue()})" }.groupValues[1].toLong() / 1024.0
    }

    override fun close() {
        process.destroyForcibly().waitFor()
        heard.delete()
    }

    companion object {
        const val PIECE = 4 shl 20
        const val MIB = 1048576.0

        private val program: File by lazy {
            val exe = File(Files.createTempDirectory("essaim").toFile(), "essaim")
            val gcc = ProcessBuilder("gcc", "-O2", "-Wall", "-Wextra", "-o", exe.path, File("bancs/essaim.c").path).inheritIO().start()
            check(gcc.waitFor() == 0) { "essaim.c ne se compile pas" }
            // the last asked is the first deleted: the folder is empty by then
            exe.parentFile.deleteOnExit()
            exe.deleteOnExit()
            exe
        }

        fun torrentOfZeros(pieces: Int, tracker: String): ByteArray {
            val hash = MessageDigest.getInstance("SHA-1").digest(ByteArray(PIECE))
            val out = java.io.ByteArrayOutputStream()
            out.write("d8:announce${tracker.length}:${tracker}4:infod6:lengthi${pieces.toLong() * PIECE}e4:name8:banc.bin12:piece lengthi${PIECE}e6:pieces${20 * pieces}:".toByteArray())
            repeat(pieces) { out.write(hash) }
            out.write("ee".toByteArray())
            return out.toByteArray()
        }
    }
}

/**
 * One measured download, in MiB/s: [steady] once going, [mean] = size over time; [rampSeconds] to 90 %
 * of the steady rate; [finished] within the time given.
 */
data class Vitesse(val steady: Double, val mean: Double, val rampSeconds: Double, val seconds: Double, val finished: Boolean) {
    override fun toString(): String = "tenu %.1f Mio/s, moyenne %.1f, 90 %% en %.1f s, %.1f s".format(java.util.Locale.ROOT, steady, mean, rampSeconds, seconds) + if (finished) "" else ", INCOMPLET"
}

/**
 * Follows a download by its rate: finished pieces alone would come by jumps. Looked at every [STEP_MS] for
 * the end to be seen at once; our engine itself renews the rate once a second.
 */
class Suivi(private val mebibytes: Double) {
    private val rates = mutableListOf<Double>()
    private val start = System.nanoTime()

    /** [sample] gives the rate in MiB/s and the part done, from 0 to 1. */
    fun follow(maxSeconds: Int, sample: () -> Pair<Double, Double>): Vitesse {
        var done = 0.0
        while (done < 1 && elapsed() < maxSeconds) {
            Thread.sleep(STEP_MS)
            val (rate, part) = sample()
            rates += rate
            done = part
        }
        val seconds = elapsed()
        // two seconds at a time, for the rate not to jump
        val smooth = rates.windowed(WINDOW, partialWindows = false) { it.average() }.ifEmpty { rates }
        val steady = smooth.sorted().let { it[(it.size - 1) * 9 / 10] }
        val ramp = (smooth.indexOfFirst { it >= steady * 0.9 } + WINDOW) * STEP_MS / 1000.0
        return Vitesse(steady, mebibytes * done / seconds, ramp, seconds, done >= 1)
    }

    private fun elapsed() = (System.nanoTime() - start) / 1e9

    private companion object {
        const val STEP_MS = 250L
        const val WINDOW = 8
    }
}
