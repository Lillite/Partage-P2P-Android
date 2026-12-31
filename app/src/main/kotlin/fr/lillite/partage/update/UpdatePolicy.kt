package fr.lillite.partage.update

/**
 * The decisions of the update window, kept apart from Android so that each one is tested
 * (UpdatePolicyTest): when the window shows, when opening the app checks again, and when
 * « Télécharger et installer » goes on to the installation.
 */
object UpdatePolicy {
    /**
     * Whether the window shows [state]. [closed]: « Plus tard » or « Ignorer » pressed since the
     * app opened. [hidden]: « Masquer » pressed during a download or an installation; the window
     * comes back if it fails, or if the download is ready but Android does not let the app install,
     * or its SHA-256 was not published.
     * [fromWindow]: the download was started from the window. [offered]: the user did not ignore
     * that version. [lastOffer]: the version the window offered (the installation carries none).
     */
    fun windowShown(
        state: Updater.State, closed: Boolean, hidden: Boolean, fromWindow: Boolean,
        offered: (String) -> Boolean, lastOffer: String?, canInstall: Boolean,
    ): Boolean {
        if (closed) return false
        return when (state) {
            is Updater.State.Available -> offered(state.release.tag)
            is Updater.State.Downloading -> !hidden && (fromWindow || offered(state.release.tag))
            is Updater.State.Ready -> (fromWindow || offered(state.release.tag)) && (!hidden || !canInstall || !state.checked)
            Updater.State.Installing -> !hidden && (fromWindow || lastOffer?.let(offered) == true)
            is Updater.State.Failed -> fromWindow
            else -> false
        }
    }

    /**
     * Whether opening the app asks GitHub: only with the built-in update and the daily check on,
     * when nothing is known yet in this run, and when the daily check is due or a version was
     * already announced (the window needs the release again after the app was closed).
     */
    fun checkOnOpen(enabled: Boolean, dailyCheck: Boolean, idle: Boolean, due: Boolean, announced: Boolean): Boolean =
        enabled && dailyCheck && idle && (due || announced)

    /** versionCode of the APKs of a release tag: 1000 + the CI build number (see app/build.gradle.kts). */
    fun versionCode(tag: String): Long? = Regex("build\\.(\\d+)").find(tag)?.groupValues?.get(1)?.toLongOrNull()?.let { 1000 + it }

    /**
     * The release to offer: the newest one the user accepts. [latest] is the one GitHub marks as the
     * latest stable: with several test versions a day, it soon leaves the page of recent releases,
     * and a user of stable versions only would never hear of it (RL-35).
     */
    fun newest(recent: List<Updater.Release>, latest: Updater.Release?, testVersions: Boolean): Updater.Release? =
        (recent + listOfNotNull(latest)).filter { !it.draft && (testVersions || !it.prerelease) && it.versionCode != null }
            .maxByOrNull { it.versionCode!! }

    /**
     * RL-36: whether a new installation of a final version still waits for a stable release: none that
     * the app can install is published yet, so the version installed is itself a candidate. The first one
     * ends the wait for good, even when a newer test version was installed meanwhile.
     */
    fun waitsForStable(latest: Updater.Release?): Boolean = latest?.versionCode == null

    /** The releases an update to [best] brings, from the version [installed]: their notes say what it fixes. */
    fun brought(recent: List<Updater.Release>, best: Updater.Release, installed: Long): List<Updater.Release> =
        (recent + best).distinctBy { it.tag }.filter { !it.draft && (it.versionCode ?: 0) in (installed + 1)..(best.versionCode ?: 0) }

    /**
     * Where to look for an extension: the versions the user accepts first, the newest first in each group.
     * Never one older than the extension already [installed] (0: none): Android refuses to go back.
     */
    fun forExtension(recent: List<Updater.Release>, latest: Updater.Release?, testVersions: Boolean, installed: Long = 0): List<Updater.Release> =
        (recent + listOfNotNull(latest)).filter { !it.draft && (it.versionCode ?: 0) >= installed }.distinctBy { it.tag }
            .sortedWith(compareBy<Updater.Release> { !testVersions && it.prerelease }.thenByDescending { it.versionCode ?: 0 })

    /** Whether the version announced earlier ([tag]) is still newer than the installed one: once installed, no more check on opening. */
    fun announcedNewer(tag: String?, installed: Long): Boolean = tag?.let(::versionCode)?.let { it > installed } == true

    /**
     * After the download: install now only when it is ready, its published SHA-256 was the same, and
     * Android lets the app install. Without a published SHA-256, the user is warned and decides.
     */
    fun installNow(afterDownload: Updater.State, canInstall: Boolean): Boolean =
        afterDownload is Updater.State.Ready && afterDownload.checked && canInstall

    /**
     * The SHA-256 GitHub publishes for a file (« sha256:… »), null when it publishes none. An unreadable one
     * is given back as it is: no file can match it, so the download is refused.
     */
    fun sha256(digest: String?): String? = digest?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.removePrefix("sha256:")
}
