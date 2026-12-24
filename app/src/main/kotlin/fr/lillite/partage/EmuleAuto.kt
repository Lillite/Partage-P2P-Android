package fr.lillite.partage

/** What the automatic profile looks at on this phone (EM-2). */
data class DeviceClass(
    /** Total memory of the phone, in MiB. */
    val memoryMb: Long,
    /** Processor cores. */
    val cores: Int,
)

/**
 * EM-1 to EM-5: the eMule profile chosen by the app, so that eMule works with nothing to set.
 *
 * Everything is at its maximum (maintainer's rule, 9 Dec. 2026), on Wi-Fi as on mobile data;
 * the only thing that lowers the load is a real limit of the phone (memory, cores), and the
 * screen says so. No profile ever limits searches or sources. The user's own choice always
 * wins: picking a profile, or changing a setting a profile sets, turns the automatic choice off.
 * Plain Kotlin (no Android), tested on the JVM.
 */
object EmuleAuto {
    /**
     * Below this, thousands of connections and big disk buffers put the phone at risk. A phone
     * sold with 3 GB reports about 2.7 to 2.9 GB to apps, so it is not « small ».
     */
    const val MIN_MEMORY_MB = 2_560L
    const val MIN_CORES = 4

    /** [reason] in French (journal, tests); [shownReason] in the app's language (lot L3), the same in French. */
    data class Choice(val profile: EmuleProfile, val reason: String, val shownReason: String = reason)

    /** The profile for [device] on the current network ([mobile]: mobile data). */
    fun choose(device: DeviceClass, mobile: Boolean): Choice {
        val small = device.memoryMb in 1 until MIN_MEMORY_MB || device.cores in 1 until MIN_CORES
        val where = if (mobile) "en données mobiles" else "en Wi-Fi"
        return if (small) {
            val reason = "Téléphone à ${memoryLabel(device.memoryMb)} de mémoire et ${device.cores} cœurs : " +
                "réglages d'eMule (300 connexions) pour ne pas le saturer ; recherches et sources restent illimitées"
            val shown = EmuleCatalogTexts.of("reason.small")?.replace("%1\$s", memoryLabelEn(device.memoryMb))?.replace("%2\$s", device.cores.toString())
            Choice(EmuleProfile.BALANCED, reason, shown ?: reason)
        } else {
            val reason = "Téléphone récent $where : tout au maximum"
            Choice(EmuleProfile.MAX_SPEED, reason, EmuleCatalogTexts.of(if (mobile) "reason.recent.mobile" else "reason.recent.wifi") ?: reason)
        }
    }

    /**
     * [profile] applied by the automatic choice: like [EmuleProfile.applyTo], except the user's own
     * privacy choices that some profiles also set (who sees the shared files, who may write, whether
     * the address is shown to other users of the app or used as a relay), which
     * the app never changes on its own, and Kad searches always at their maximum: a small phone
     * only gets fewer connections and smaller buffers, never fewer searches.
     */
    fun applyAuto(profile: EmuleProfile, e: EmuleSettings): EmuleSettings =
        profile.applyTo(e).copy(
            showShared = e.showShared, messagesFriendsOnly = e.messagesFriendsOnly, spamFilter = e.spamFilter,
            linkIpv6 = e.linkIpv6, linkNatTraversal = e.linkNatTraversal, kadServeBuddy = e.kadServeBuddy,
            kadParallel = MAX_KAD_PARALLEL,
        )

    /** Kad searches run at once in « Vitesse maximale ». */
    private val MAX_KAD_PARALLEL = EmuleProfile.MAX_SPEED.applyTo(EmuleSettings()).kadParallel

    /** True when [e] holds the values its profile sets (nothing changed by hand since). */
    fun matchesProfile(e: EmuleSettings): Boolean =
        EmuleProfile.entries.any { it.name == e.profile } && applyAuto(EmuleProfile.of(e.profile), e) == e

    /**
     * [e] after the automatic choice [choice]: unchanged when the user decided (profile picked
     * or a profile setting changed by hand); otherwise the chosen profile applied. [newInstall]:
     * the first-launch assistant is not done yet (nothing chosen by the user so far).
     */
    fun reconcile(e: EmuleSettings, choice: Choice, newInstall: Boolean = true): EmuleSettings {
        var s = e
        if (!s.profileAutoChecked) {
            // EM-4: a new install becomes automatic. An older install that kept the factory
            // profile untouched does too, but only when that changes nothing today: nobody's
            // eMule is lowered behind their back (a small phone that had « Vitesse maximale »
            // keeps it). Any other install keeps exactly what it has.
            val untouched = s.profile == FACTORY.name && matchesProfile(s) && (newInstall || applyAuto(choice.profile, s) == s)
            s = s.copy(profileAutoChecked = true, profileAuto = s.profileAuto && untouched)
        }
        if (!s.profileAuto) return s
        // EM-3: a setting changed by hand since the last automatic choice ends the automatic mode
        if (!matchesProfile(s)) return s.copy(profileAuto = false)
        return if (s.profile == choice.profile.name) s else applyAuto(choice.profile, s)
    }

    /** The profile of a new install, before the automatic choice runs. */
    val FACTORY = EmuleProfile.MAX_SPEED

    private fun memoryLabel(mb: Long): String = if (mb >= 1_024) "${(mb + 512) / 1_024} Go" else "$mb Mo"

    private fun memoryLabelEn(mb: Long): String = if (mb >= 1_024) "${(mb + 512) / 1_024} GB" else "$mb MB"
}
