package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Format
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.i18n.Texts

/**
 * OPT-18: what holds a download back right now, in one plain sentence. Settings first (the user can
 * change them at once), then the phone and the line, and the sources last: they are named only when
 * nothing on our side explains the speed.
 */
data class SpeedBrake(val cause: Cause, val args: List<String> = emptyList()) {
    enum class Cause {
        QUEUE, NO_STORAGE, TORRENT_LIMIT, GROUP_LIMIT, UTP_LIMIT, ALT_LIMIT, AUTOMATION_LIMIT, GENERAL_LIMIT, PROCESSOR, BOX, STORAGE, HEAT, LINE,
        STARTING, NO_PEER, NOBODY_HAS_IT, ALL_REFUSE, TUNNELS, SOURCES,
    }

    /** The sentence in the user's language. */
    val text: String get() = Texts.get("bt.brake.${cause.name}", *args.toTypedArray())

    /** For the report, always in French: the reason of an automatic limit comes in the user's language, it is left out. */
    val french: String get() = Texts.french("bt.brake.${cause.name}", *(if (cause == Cause.AUTOMATION_LIMIT) args.take(1) + "réglages d'automatisation" else args).toTypedArray())

    /** A download limit in force, 0 = none, and the rate it applies to. */
    data class Limit(val cause: Cause, val bytes: Long, val rate: Long, val why: String = "")

    data class Facts(
        val state: TransferState,
        val downRate: Long,
        /** Seconds since the torrent runs. */
        val activeSeconds: Long,
        /** Paused by the queue, not by the user. */
        val queued: Boolean = false,
        val limits: List<Limit> = emptyList(),
        /** An anonymous torrent: its data goes through the tunnels. */
        val tunnels: Boolean = false,
        val boxSaturated: Boolean = false,
        /** Peers whose data waits for the storage, among all that send to us (whole session). */
        val waitingForDisk: Int = 0,
        val senders: Int = 0,
        val hot: Boolean = false,
        /** The delay of the line climbs with what we receive ([AutoUpload.holding]). */
        val lineFull: Boolean = false,
        val connected: Int = 0,
        /** Connected peers that have something we want, and those of them that send. */
        val useful: Int = 0,
        val sending: Int = 0,
    )

    companion object {
        /** Share of a limit from which it is what decides the speed. */
        const val AT_LIMIT = 0.85

        /** Limits shared by every torrent: they hold back only one that receives something (1 byte/s: nothing comes in at all). */
        private val SESSION = setOf(Cause.UTP_LIMIT, Cause.ALT_LIMIT, Cause.AUTOMATION_LIMIT, Cause.GENERAL_LIMIT, Cause.PROCESSOR)

        /** Under this, a torrent is only starting: nothing can be said yet. */
        const val STARTING_SECONDS = 15

        /** null: complete, paused, being checked or in error, there is no speed to explain. */
        fun of(f: Facts): SpeedBrake? = when (f.state) {
            TransferState.QUEUED -> SpeedBrake(Cause.NO_STORAGE)

            TransferState.PAUSED -> if (f.queued) SpeedBrake(Cause.QUEUE) else null

            TransferState.DOWNLOADING, TransferState.STALLED, TransferState.METADATA ->
                limit(f) ?: ours(f) ?: sources(f)

            else -> null
        }

        private fun limit(f: Facts): SpeedBrake? =
            f.limits.filter { it.bytes > 0 && (it.cause !in SESSION || it.bytes == 1L || f.sending > 0) && it.rate >= it.bytes * AT_LIMIT }.minByOrNull { it.bytes }
                ?.let { SpeedBrake(it.cause, listOf(Format.rate(it.bytes), it.why)) }

        private fun ours(f: Facts): SpeedBrake? = when {
            f.boxSaturated -> SpeedBrake(Cause.BOX)

            // half of those that send wait for the storage: the network could give more
            f.useful > 0 && f.waitingForDisk > 0 && f.waitingForDisk * 2 >= f.senders -> SpeedBrake(Cause.STORAGE)

            f.lineFull && f.sending > 0 -> SpeedBrake(Cause.LINE)

            f.hot && f.sending > 0 -> SpeedBrake(Cause.HEAT)

            else -> null
        }

        private fun sources(f: Facts): SpeedBrake = when {
            f.sending > 0 && f.tunnels -> SpeedBrake(Cause.TUNNELS)
            f.sending > 0 -> SpeedBrake(Cause.SOURCES, listOf(f.sending.toString()))
            f.activeSeconds < STARTING_SECONDS -> SpeedBrake(Cause.STARTING)
            f.connected == 0 -> SpeedBrake(Cause.NO_PEER)
            f.useful == 0 -> SpeedBrake(Cause.NOBODY_HAS_IT, listOf(f.connected.toString()))
            else -> SpeedBrake(Cause.ALL_REFUSE, listOf(f.useful.toString()))
        }
    }
}
