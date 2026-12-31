package fr.lillite.partage.core

/** PN-29: after a run cut short, what goes on by itself and what waits, with its reason. */
data class ResumeReport(
    val cause: Cause,
    /** When it stopped, 0 when Android does not say. */
    val at: Long,
    val resumed: Int,
    val waiting: Map<Reason, Int>,
) {
    enum class Cause { CRASH, STOPPED, PHONE_OFF }

    enum class Reason { NETWORKS_OFF, NO_INTERNET, HELD, CAREFUL, ERROR }

    /** What the last run left: [boot] and [version] tell a phone restarted and an app updated. */
    data class Mark(val running: Boolean, val boot: String, val version: Long)

    companion object {
        /** Why the networks stopped without being asked to; null when they were stopped on purpose, or by an update. */
        fun causeOf(last: Mark, boot: String, version: Long, crashed: Boolean): Cause? = when {
            !last.running || last.version != version -> null
            crashed -> Cause.CRASH
            last.boot != boot -> Cause.PHONE_OFF
            else -> Cause.STOPPED
        }

        /**
         * [careful]: torrents left paused after two crashes; [held]: transfers the app itself paused
         * (Wi-Fi only, charger, battery). A transfer paused by the user is neither resumed nor waiting.
         */
        fun of(cause: Cause, at: Long, states: List<TransferState>, started: Boolean, online: Boolean, careful: Int, held: Int): ResumeReport {
            val going = states.count { it != TransferState.PAUSED && it != TransferState.FINISHED && it != TransferState.ERROR }
            val waiting = linkedMapOf(
                (if (started) Reason.NO_INTERNET else Reason.NETWORKS_OFF) to (if (started && online) 0 else going),
                Reason.HELD to held, Reason.CAREFUL to careful, Reason.ERROR to states.count { it == TransferState.ERROR },
            )
            return ResumeReport(cause, at, if (started && online) going else 0, waiting.filterValues { it > 0 })
        }
    }
}
